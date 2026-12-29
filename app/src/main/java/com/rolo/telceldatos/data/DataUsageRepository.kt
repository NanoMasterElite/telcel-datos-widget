package com.rolo.telceldatos.data

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.TrafficStats
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.rolo.telceldatos.model.AppUsageItem
import com.rolo.telceldatos.model.BYTES_PER_GB
import com.rolo.telceldatos.model.BYTES_PER_KB
import com.rolo.telceldatos.model.BYTES_PER_MB
import com.rolo.telceldatos.model.RechargePlan
import com.rolo.telceldatos.model.UnlimitedTimeWindow
import com.rolo.telceldatos.model.UsageSnapshot
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

class DataUsageRepository(private val context: Context) {

    private val prefs = TelcelPrefs(context)

    fun hasUsageStatsPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun getUsageSnapshot(): UsageSnapshot {
        val plan = prefs.getActivePlan()
        val now = System.currentTimeMillis()
        val elapsedRt = SystemClock.elapsedRealtime()
        val hasUsage = hasUsageStatsPermission()
        val excludeSocialEnabled = prefs.isExcludeUnlimitedSocialEnabled()
        val excludedPackages = prefs.getExcludedPackages()
        val hasExcludedSocial = excludedPackages.isNotEmpty()
        val calibrationFactor = prefs.getCalibrationFactor()

        val unlimitedWindows = prefs.getUnlimitedWindows()
            .filter { it.endMs > plan.startTimeMs && it.startMs < now }
        val isUnlimitedActiveNow = unlimitedWindows.any { now in it.startMs..it.endMs }

        val startOfTodayMs = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val todayQueryStart = maxOf(startOfTodayMs, plan.startTimeMs)

        val hasAnchorInCycle = plan.anchorRemainingBytes != null &&
            plan.anchorTimestampMs != null &&
            plan.anchorTimestampMs >= plan.startTimeMs
        val needsFallbackAnchorRange = hasAnchorInCycle && plan.anchorBaselineCountableBytes == null

        val pass = if (hasUsage) {
            queryMobileUsageSinglePass(
                cycleStartMs = plan.startTimeMs,
                todayStartMs = todayQueryStart,
                fallbackAnchorStartMs = if (needsFallbackAnchorRange) plan.anchorTimestampMs else null,
                endMs = now,
                excludedPackages = excludedPackages,
                unlimitedWindows = unlimitedWindows,
                isUnlimitedActiveNow = isUnlimitedActiveNow
            )
        } else {
            SinglePassResult.EMPTY
        }

        val (currentTsMobile, currentTsExcluded) = if (hasUsage && hasAnchorInCycle) {
            captureTrafficStatsSnapshot(excludedPackages)
        } else {
            null to null
        }

        val hasUnlimitedAfterAnchor = hasAnchorInCycle &&
            unlimitedWindows.any { it.endMs > (plan.anchorTimestampMs ?: Long.MAX_VALUE) }

        val rawSinceAnchor = if (hasAnchorInCycle) {
            UsageMath.computeSinceAnchorRawBytes(
                currentCycleCountable = pass.cycleCountableReconciled,
                anchorBaselineCountable = plan.anchorBaselineCountableBytes,
                fallbackRangeCountable = pass.fallbackAnchorCountableBytes,
                anchorTsMobile = plan.anchorTrafficStatsMobileBytes,
                anchorTsExcluded = plan.anchorTrafficStatsExcludedBytes,
                anchorElapsedRt = plan.anchorElapsedRealtimeMs,
                currentTsMobile = currentTsMobile,
                currentTsExcluded = currentTsExcluded,
                currentElapsedRt = elapsedRt,
                hasUnlimitedWindowAfterAnchor = hasUnlimitedAfterAnchor,
                hasExcludedPackages = hasExcludedSocial
            )
        } else {
            0L
        }

        val remainingBytes: Long
        val effectiveUsedBytes: Long
        if (hasAnchorInCycle) {
            val calibratedSinceAnchor = UsageMath.applyCalibrationFactor(rawSinceAnchor, calibrationFactor)
            remainingBytes = (plan.anchorRemainingBytes!! - calibratedSinceAnchor).coerceAtLeast(0L)
            effectiveUsedBytes = (plan.totalBytes - remainingBytes).coerceAtLeast(0L)
        } else {
            effectiveUsedBytes = UsageMath.applyCalibrationFactor(pass.cycleCountableReconciled, calibrationFactor)
            remainingBytes = (plan.totalBytes - effectiveUsedBytes).coerceAtLeast(0L)
        }

        val todayNsmCountable = UsageMath.applyCalibrationFactor(pass.todayCountableReconciled, calibrationFactor)
        val todayCountableBytes = if (
            hasAnchorInCycle &&
            plan.anchorTimestampMs!! >= todayQueryStart &&
            !hasUnlimitedAfterAnchor
        ) {
            val tsTodayDelta = UsageMath.computeTrafficStatsCountableDelta(
                anchorTsMobile = plan.anchorTrafficStatsMobileBytes,
                anchorTsExcluded = plan.anchorTrafficStatsExcludedBytes,
                anchorElapsedRt = plan.anchorElapsedRealtimeMs,
                currentTsMobile = currentTsMobile,
                currentTsExcluded = currentTsExcluded,
                currentElapsedRt = elapsedRt,
                hasExcludedPackages = hasExcludedSocial
            ) ?: 0L
            maxOf(todayNsmCountable, UsageMath.applyCalibrationFactor(tsTodayDelta, calibrationFactor))
        } else {
            todayNsmCountable
        }

        val totalBytes = plan.totalBytes.coerceAtLeast(1L)
        val remainingPercent = ((remainingBytes.toDouble() / totalBytes.toDouble()) * 100.0)
            .toInt()
            .coerceIn(0, 100)

        val msLeft = (plan.endTimeMs - now).coerceAtLeast(0L)
        val isExpired = msLeft == 0L
        val hoursRemaining = TimeUnit.MILLISECONDS.toHours(msLeft)
        // Match Mi Telcel's whole-days-remaining convention (e.g. Dec 15 -> Dec 27 23:59 = 12 days)
        val daysRemaining = if (isExpired) 0 else TimeUnit.MILLISECONDS.toDays(msLeft).toInt()
        val effectiveDaysForBudget = if (isExpired) 0 else maxOf(daysRemaining, 1)
        val dailyAllowanceBytes = if (effectiveDaysForBudget > 0) remainingBytes / effectiveDaysForBudget else 0L

        return UsageSnapshot(
            plan = plan,
            hasUsagePermission = hasUsage,
            countableUsedBytes = effectiveUsedBytes,
            todayCountableBytes = todayCountableBytes,
            unlimitedSocialBytes = pass.cycleExcludedSocialBytes,
            unlimitedTimeBytes = pass.cycleExcludedTimeBytes,
            unlimitedWindowCount = unlimitedWindows.size,
            isUnlimitedTimeActiveNow = isUnlimitedActiveNow,
            remainingBytes = remainingBytes,
            totalBytes = plan.totalBytes,
            remainingPercent = remainingPercent,
            daysRemaining = daysRemaining,
            hoursRemaining = hoursRemaining,
            dailyAllowanceBytes = dailyAllowanceBytes,
            isExpired = isExpired,
            excludeUnlimitedEnabled = excludeSocialEnabled,
            topApps = pass.topApps.take(6),
            updatedAtMs = now,
            calibrationFactor = calibrationFactor,
            isAnchorApproximate = hasAnchorInCycle && !plan.anchorIsDetailed
        )
    }

    fun recordMiTelcelSync(
        totalBytes: Long,
        remainingBytes: Long,
        daysRemaining: Int?,
        isDetailed: Boolean
    ) {
        val current = prefs.getActivePlan()
        val now = System.currentTimeMillis()
        val baseline = captureCurrentBaseline(current, now)
        maybeUpdateCalibrationFactor(
            current = current,
            newRemainingBytes = remainingBytes,
            newBaselineCountable = baseline?.countableBytes,
            newIsDetailed = isDetailed
        )
        prefs.applyMiTelcelSync(
            totalBytes = totalBytes,
            remainingBytes = remainingBytes,
            daysRemaining = daysRemaining,
            syncTimeMs = now,
            baseline = baseline,
            isDetailed = isDetailed
        )
    }

    fun recordManualCalibration(
        remainingBytes: Long,
        newExpiryMs: Long?
    ) {
        val current = prefs.getActivePlan()
        val now = System.currentTimeMillis()
        val baseline = captureCurrentBaseline(current, now)
        maybeUpdateCalibrationFactor(
            current = current,
            newRemainingBytes = remainingBytes,
            newBaselineCountable = baseline?.countableBytes,
            newIsDetailed = true
        )
        prefs.applyManualCalibration(
            remainingBytes = remainingBytes,
            newExpiryMs = newExpiryMs,
            baseline = baseline,
            isDetailed = true
        )
    }

    fun attachLiveBaselineToCurrentAnchor() {
        if (!hasUsageStatsPermission()) return
        val current = prefs.getActivePlan()
        if (current.anchorRemainingBytes == null || current.anchorTimestampMs == null) return
        val baseline = captureCurrentBaseline(current, System.currentTimeMillis()) ?: return
        prefs.attachBaselineToCurrentAnchor(baseline)
    }

    private fun maybeUpdateCalibrationFactor(
        current: RechargePlan,
        newRemainingBytes: Long,
        newBaselineCountable: Long?,
        newIsDetailed: Boolean
    ) {
        val prevBaseline = current.anchorBaselineCountableBytes ?: return
        val prevTs = current.anchorTimestampMs ?: return
        if (prevTs < current.startTimeMs || newBaselineCountable == null) return

        val localRawDelta = (newBaselineCountable - prevBaseline).coerceAtLeast(0L)
        val oldFactor = prefs.getCalibrationFactor()
        val updated = UsageMath.updateCalibrationFactor(
            oldFactor = oldFactor,
            previousAnchorRemaining = current.anchorRemainingBytes,
            newRemainingBytes = newRemainingBytes,
            localRawDeltaSincePrevAnchor = localRawDelta,
            bothDetailed = current.anchorIsDetailed && newIsDetailed
        )
        if (updated != oldFactor) {
            prefs.setCalibrationFactor(updated)
        }
    }

    private fun captureCurrentBaseline(plan: RechargePlan, nowMs: Long): TelcelPrefs.AnchorBaselineSnapshot? {
        if (!hasUsageStatsPermission()) return null
        val excludedPackages = prefs.getExcludedPackages()
        val unlimitedWindows = prefs.getUnlimitedWindows()
            .filter { it.endMs > plan.startTimeMs && it.startMs < nowMs }
        val isUnlimitedNow = unlimitedWindows.any { nowMs in it.startMs..it.endMs }
        val pass = queryMobileUsageSinglePass(
            cycleStartMs = plan.startTimeMs,
            todayStartMs = nowMs,
            fallbackAnchorStartMs = null,
            endMs = nowMs,
            excludedPackages = excludedPackages,
            unlimitedWindows = unlimitedWindows,
            isUnlimitedActiveNow = isUnlimitedNow
        )
        val (tsMobile, tsExcluded) = captureTrafficStatsSnapshot(excludedPackages)
        return TelcelPrefs.AnchorBaselineSnapshot(
            countableBytes = pass.cycleCountableReconciled,
            trafficMobileBytes = tsMobile,
            trafficExcludedBytes = tsExcluded,
            elapsedRealtimeMs = SystemClock.elapsedRealtime()
        )
    }

    private fun captureTrafficStatsSnapshot(excludedPackages: Set<String>): Pair<Long?, Long?> {
        val mobileRx = TrafficStats.getMobileRxBytes()
        val mobileTx = TrafficStats.getMobileTxBytes()
        if (mobileRx < 0L || mobileTx < 0L) {
            return null to null
        }
        val mobileTotal = mobileRx + mobileTx

        if (excludedPackages.isEmpty()) {
            return mobileTotal to 0L
        }

        val pm = context.packageManager
        val seenUids = HashSet<Int>()
        var excludedSum = 0L
        var anyUnsupported = false
        for (pkg in excludedPackages) {
            val uid = try {
                pm.getApplicationInfo(pkg, 0).uid
            } catch (_: PackageManager.NameNotFoundException) {
                continue
            }
            if (!seenUids.add(uid)) continue
            val uRx = TrafficStats.getUidRxBytes(uid)
            val uTx = TrafficStats.getUidTxBytes(uid)
            if (uRx < 0L || uTx < 0L) {
                anyUnsupported = true
                continue
            }
            excludedSum += (uRx + uTx)
        }
        return mobileTotal to (if (anyUnsupported && excludedSum == 0L) null else excludedSum)
    }

    private data class SinglePassResult(
        val cycleCountableReconciled: Long,
        val cycleExcludedSocialBytes: Long,
        val cycleExcludedTimeBytes: Long,
        val todayCountableReconciled: Long,
        val fallbackAnchorCountableBytes: Long,
        val topApps: List<AppUsageItem>
    ) {
        companion object {
            val EMPTY = SinglePassResult(0L, 0L, 0L, 0L, 0L, emptyList())
        }
    }

    @Suppress("DEPRECATION")
    private fun queryMobileUsageSinglePass(
        cycleStartMs: Long,
        todayStartMs: Long,
        fallbackAnchorStartMs: Long?,
        endMs: Long,
        excludedPackages: Set<String>,
        unlimitedWindows: List<UnlimitedTimeWindow>,
        isUnlimitedActiveNow: Boolean
    ): SinglePassResult {
        if (endMs <= cycleStartMs) return SinglePassResult.EMPTY
        val statsManager = context.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        val pm = context.packageManager

        val countableByUid = HashMap<Int, Long>()
        val socialByUid = HashMap<Int, Long>()
        val uidExcludedCache = HashMap<Int, Boolean>()

        var cycleExcludedTime = 0L
        var todayCountableRaw = 0L
        var todaySocialRaw = 0L
        var todayExcludedTime = 0L
        var fallbackAnchorCountable = 0L

        val safeTodayStart = maxOf(todayStartMs, cycleStartMs)
        val safeAnchorStart = fallbackAnchorStartMs?.let { maxOf(it, cycleStartMs) }

        try {
            val networkStats = statsManager.queryDetails(
                ConnectivityManager.TYPE_MOBILE,
                null,
                cycleStartMs,
                endMs
            )
            val bucket = NetworkStats.Bucket()
            while (networkStats.hasNextBucket()) {
                networkStats.getNextBucket(bucket)
                val rawTotal = bucket.rxBytes + bucket.txBytes
                if (rawTotal <= 0L) continue

                val bStart = bucket.startTimeStamp
                val bEnd = bucket.endTimeStamp
                val bDuration = (bEnd - bStart).coerceAtLeast(1L)

                val uid = bucket.uid
                val isSocial = uidExcludedCache.getOrPut(uid) {
                    isUidExcludedSocial(pm, uid, excludedPackages)
                }

                // 1) Cycle slice
                val cStart = maxOf(bStart, cycleStartMs)
                val cEnd = minOf(bEnd, endMs)
                if (cEnd > cStart) {
                    val (netBytes, exclTime) = sliceBucketBytes(rawTotal, bDuration, cStart, cEnd, unlimitedWindows)
                    cycleExcludedTime += exclTime
                    if (netBytes > 0L) {
                        if (isSocial) {
                            socialByUid[uid] = (socialByUid[uid] ?: 0L) + netBytes
                        } else {
                            countableByUid[uid] = (countableByUid[uid] ?: 0L) + netBytes
                        }
                    }
                }

                // 2) Today slice
                if (endMs > safeTodayStart && bEnd > safeTodayStart) {
                    val tStart = maxOf(bStart, safeTodayStart)
                    val tEnd = minOf(bEnd, endMs)
                    if (tEnd > tStart) {
                        val (tNet, tExclTime) = sliceBucketBytes(rawTotal, bDuration, tStart, tEnd, unlimitedWindows)
                        todayExcludedTime += tExclTime
                        if (tNet > 0L) {
                            if (isSocial) todaySocialRaw += tNet else todayCountableRaw += tNet
                        }
                    }
                }

                // 3) Fallback range since anchor (only when no baseline was saved)
                if (safeAnchorStart != null && !isSocial && endMs > safeAnchorStart && bEnd > safeAnchorStart) {
                    val aStart = maxOf(bStart, safeAnchorStart)
                    val aEnd = minOf(bEnd, endMs)
                    if (aEnd > aStart) {
                        val (aNet, _) = sliceBucketBytes(rawTotal, bDuration, aStart, aEnd, unlimitedWindows)
                        fallbackAnchorCountable += aNet
                    }
                }
            }
            networkStats.close()
        } catch (_: SecurityException) {
            return SinglePassResult.EMPTY
        } catch (_: Exception) {
            return SinglePassResult.EMPTY
        }

        if (unlimitedWindows.isEmpty()) {
            // Supplement queryDetails with querySummary so fresh per-UID countable traffic updates faster
            val summaryCycle = querySummaryTotalsBySocial(
                statsManager = statsManager,
                pm = pm,
                startMs = cycleStartMs,
                endMs = endMs,
                excludedPackages = excludedPackages,
                uidExcludedCache = uidExcludedCache
            )
            for ((uid, bytes) in summaryCycle.countableByUid) {
                countableByUid[uid] = maxOf(countableByUid[uid] ?: 0L, bytes)
            }
            for ((uid, bytes) in summaryCycle.socialByUid) {
                socialByUid[uid] = maxOf(socialByUid[uid] ?: 0L, bytes)
            }

            if (endMs > safeTodayStart) {
                val summaryToday = querySummaryTotalsBySocial(
                    statsManager = statsManager,
                    pm = pm,
                    startMs = safeTodayStart,
                    endMs = endMs,
                    excludedPackages = excludedPackages,
                    uidExcludedCache = uidExcludedCache
                )
                todayCountableRaw = maxOf(todayCountableRaw, summaryToday.countableByUid.values.sum())
                todaySocialRaw = maxOf(todaySocialRaw, summaryToday.socialByUid.values.sum())
            }

            if (safeAnchorStart != null && endMs > safeAnchorStart) {
                val summaryAnchor = querySummaryTotalsBySocial(
                    statsManager = statsManager,
                    pm = pm,
                    startMs = safeAnchorStart,
                    endMs = endMs,
                    excludedPackages = excludedPackages,
                    uidExcludedCache = uidExcludedCache
                )
                fallbackAnchorCountable = maxOf(
                    fallbackAnchorCountable,
                    summaryAnchor.countableByUid.values.sum()
                )
            }
        }

        val hasExcludedSocial = excludedPackages.isNotEmpty()
        val cycleCountableRaw = countableByUid.values.sum()
        val cycleSocialRaw = socialByUid.values.sum()

        val deviceCycleTotal = queryDeviceTotalBytes(statsManager, cycleStartMs, endMs)
        val deviceTodayTotal = if (endMs > safeTodayStart) {
            queryDeviceTotalBytes(statsManager, safeTodayStart, endMs)
        } else {
            0L
        }

        val cycleCountableReconciled = UsageMath.reconcileUnattributedBytes(
            deviceTotalBytes = deviceCycleTotal,
            countableBytes = cycleCountableRaw,
            excludedSocialBytes = cycleSocialRaw,
            excludedTimeBytes = cycleExcludedTime,
            isUnlimitedNow = isUnlimitedActiveNow,
            hasExcludedSocial = hasExcludedSocial
        )

        val todayCountableReconciled = UsageMath.reconcileUnattributedBytes(
            deviceTotalBytes = deviceTodayTotal,
            countableBytes = todayCountableRaw,
            excludedSocialBytes = todaySocialRaw,
            excludedTimeBytes = todayExcludedTime,
            isUnlimitedNow = isUnlimitedActiveNow,
            hasExcludedSocial = hasExcludedSocial
        )

        val allUids = (countableByUid.keys + socialByUid.keys)
        val appItems = allUids.map { uid ->
            val isSocial = socialByUid.containsKey(uid) && !countableByUid.containsKey(uid)
            val bytes = (countableByUid[uid] ?: 0L) + (socialByUid[uid] ?: 0L)
            val (pkg, label) = resolveUidIdentity(pm, uid)
            AppUsageItem(uid, pkg, label, bytes, isSocial)
        }.sortedByDescending { it.bytes }

        return SinglePassResult(
            cycleCountableReconciled = cycleCountableReconciled,
            cycleExcludedSocialBytes = cycleSocialRaw,
            cycleExcludedTimeBytes = cycleExcludedTime,
            todayCountableReconciled = todayCountableReconciled,
            fallbackAnchorCountableBytes = fallbackAnchorCountable,
            topApps = appItems
        )
    }

    private fun sliceBucketBytes(
        rawTotal: Long,
        bucketDurationMs: Long,
        clampedStartMs: Long,
        clampedEndMs: Long,
        unlimitedWindows: List<UnlimitedTimeWindow>
    ): Pair<Long, Long> {
        val inRangeMs = clampedEndMs - clampedStartMs
        if (inRangeMs <= 0L) return 0L to 0L
        val inRangeBytes = if (inRangeMs >= bucketDurationMs) {
            rawTotal
        } else {
            (rawTotal.toDouble() * inRangeMs.toDouble() / bucketDurationMs.toDouble()).roundToLong()
        }
        if (inRangeBytes <= 0L) return 0L to 0L

        val unlimOverlapMs = computeUnionOverlapMs(clampedStartMs, clampedEndMs, unlimitedWindows)
        val timeExcludedBytes = when {
            unlimOverlapMs <= 0L -> 0L
            unlimOverlapMs >= inRangeMs -> inRangeBytes
            else -> (inRangeBytes.toDouble() * unlimOverlapMs.toDouble() / inRangeMs.toDouble()).roundToLong()
        }
        val netBytes = (inRangeBytes - timeExcludedBytes).coerceAtLeast(0L)
        return netBytes to timeExcludedBytes
    }

    @Suppress("DEPRECATION")
    private fun queryDeviceTotalBytes(
        statsManager: NetworkStatsManager,
        startMs: Long,
        endMs: Long
    ): Long {
        if (endMs <= startMs) return 0L
        return try {
            val bucket = statsManager.querySummaryForDevice(
                ConnectivityManager.TYPE_MOBILE,
                null,
                startMs,
                endMs
            )
            (bucket?.rxBytes ?: 0L) + (bucket?.txBytes ?: 0L)
        } catch (_: Exception) {
            0L
        }
    }

    private fun computeUnionOverlapMs(
        rangeStart: Long,
        rangeEnd: Long,
        windows: List<UnlimitedTimeWindow>
    ): Long {
        if (windows.isEmpty()) return 0L
        val clipped = windows.mapNotNull { w ->
            val s = maxOf(rangeStart, w.startMs)
            val e = minOf(rangeEnd, w.endMs)
            if (e > s) s to e else null
        }.sortedBy { it.first }
        if (clipped.isEmpty()) return 0L

        var total = 0L
        var curStart = clipped[0].first
        var curEnd = clipped[0].second
        for (i in 1 until clipped.size) {
            val (s, e) = clipped[i]
            if (s <= curEnd) {
                curEnd = maxOf(curEnd, e)
            } else {
                total += (curEnd - curStart)
                curStart = s
                curEnd = e
            }
        }
        total += (curEnd - curStart)
        return total
    }

    private data class SummaryTotals(
        val countableByUid: Map<Int, Long>,
        val socialByUid: Map<Int, Long>
    )

    @Suppress("DEPRECATION")
    private fun querySummaryTotalsBySocial(
        statsManager: NetworkStatsManager,
        pm: PackageManager,
        startMs: Long,
        endMs: Long,
        excludedPackages: Set<String>,
        uidExcludedCache: HashMap<Int, Boolean>
    ): SummaryTotals {
        if (endMs <= startMs) return SummaryTotals(emptyMap(), emptyMap())
        val countable = HashMap<Int, Long>()
        val social = HashMap<Int, Long>()
        var stats: NetworkStats? = null
        try {
            stats = statsManager.querySummary(
                ConnectivityManager.TYPE_MOBILE,
                null,
                startMs,
                endMs
            )
            val bucket = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                stats.getNextBucket(bucket)
                val total = bucket.rxBytes + bucket.txBytes
                if (total <= 0L) continue
                val uid = bucket.uid
                val isSocial = uidExcludedCache.getOrPut(uid) {
                    isUidExcludedSocial(pm, uid, excludedPackages)
                }
                val target = if (isSocial) social else countable
                target[uid] = (target[uid] ?: 0L) + total
            }
        } catch (_: Exception) {
            return SummaryTotals(emptyMap(), emptyMap())
        } finally {
            stats?.close()
        }
        return SummaryTotals(countable, social)
    }

    private fun getPackagesForUidCompat(pm: PackageManager, uid: Int): Array<String>? {
        val direct = pm.getPackagesForUid(uid)
        if (!direct.isNullOrEmpty()) return direct
        // Handle multi-user / Samsung Dual Messenger UIDs (e.g. 9510xxx)
        return if (uid >= MULTI_USER_UID_RANGE) {
            pm.getPackagesForUid(uid % MULTI_USER_UID_RANGE)
        } else {
            null
        }
    }

    private fun isUidExcludedSocial(
        pm: PackageManager,
        uid: Int,
        excludedPackages: Set<String>
    ): Boolean {
        if (excludedPackages.isEmpty()) return false
        if (uid <= 0 || uid == Process.SYSTEM_UID) return false
        val pkgs = getPackagesForUidCompat(pm, uid) ?: return false
        return pkgs.any { it in excludedPackages }
    }

    private fun resolveUidIdentity(pm: PackageManager, uid: Int): Pair<String, String> {
        return when (uid) {
            NetworkStats.Bucket.UID_TETHERING -> "android.tethering" to "Zona Wi-Fi / Hotspot"
            NetworkStats.Bucket.UID_REMOVED -> "android.removed" to "Apps desinstaladas"
            Process.SYSTEM_UID -> "android.system" to "Sistema Android"
            else -> {
                val primaryPkg = getPackagesForUidCompat(pm, uid)?.firstOrNull() ?: "uid.$uid"
                val label = try {
                    val info = pm.getApplicationInfo(primaryPkg, 0)
                    pm.getApplicationLabel(info).toString()
                } catch (_: Exception) {
                    if (primaryPkg.startsWith("uid.")) "Sistema ($uid)" else primaryPkg
                }
                primaryPkg to label
            }
        }
    }

    companion object {
        private const val MULTI_USER_UID_RANGE = 100_000
        fun formatBytes(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe >= BYTES_PER_GB -> String.format(Locale.US, "%.2f GB", safe.toDouble() / BYTES_PER_GB)
                safe >= 10 * BYTES_PER_MB -> String.format(Locale.US, "%.0f MB", safe.toDouble() / BYTES_PER_MB)
                safe >= BYTES_PER_MB -> String.format(Locale.US, "%.1f MB", safe.toDouble() / BYTES_PER_MB)
                safe >= BYTES_PER_KB -> String.format(Locale.US, "%.0f KB", safe.toDouble() / BYTES_PER_KB)
                else -> "0 MB"
            }
        }

        fun formatCompact(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe >= BYTES_PER_GB -> String.format(Locale.US, "%.2f", safe.toDouble() / BYTES_PER_GB)
                else -> String.format(Locale.US, "%.0f", safe.toDouble() / BYTES_PER_MB)
            }
        }

        fun formatUnit(bytes: Long): String = if (bytes >= BYTES_PER_GB) "GB" else "MB"
    }
}

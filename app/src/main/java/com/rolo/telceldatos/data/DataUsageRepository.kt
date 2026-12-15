package com.rolo.telceldatos.data

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import androidx.core.content.ContextCompat
import com.rolo.telceldatos.model.AppUsageItem
import com.rolo.telceldatos.model.BYTES_PER_GB
import com.rolo.telceldatos.model.BYTES_PER_MB
import com.rolo.telceldatos.model.UnlimitedTimeWindow
import com.rolo.telceldatos.model.UsageSnapshot
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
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

    fun hasSmsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun getUsageSnapshot(): UsageSnapshot {
        val plan = prefs.getActivePlan()
        val now = System.currentTimeMillis()
        val hasUsage = hasUsageStatsPermission()
        val hasSms = hasSmsPermission()
        val excludeSocialEnabled = prefs.isExcludeUnlimitedSocialEnabled()
        val excludedPackages = prefs.getExcludedPackages()
        val unlimitedWindows = prefs.getUnlimitedWindows()
            .filter { it.endMs > plan.startTimeMs && it.startMs < now }
        val isUnlimitedActiveNow = unlimitedWindows.any { now in it.startMs..it.endMs }

        val cycleStats = if (hasUsage) {
            queryMobileUsage(plan.startTimeMs, now, excludedPackages, unlimitedWindows)
        } else {
            MobileStatsResult(0L, 0L, 0L, emptyList())
        }

        val startOfTodayMs = java.util.Calendar.getInstance().apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val todayQueryStart = maxOf(startOfTodayMs, plan.startTimeMs)
        val todayStats = if (hasUsage) {
            queryMobileUsage(todayQueryStart, now, excludedPackages, unlimitedWindows)
        } else {
            MobileStatsResult(0L, 0L, 0L, emptyList())
        }

        val remainingBytes: Long
        val effectiveUsedBytes: Long
        if (plan.anchorRemainingBytes != null && plan.anchorTimestampMs != null && plan.anchorTimestampMs >= plan.startTimeMs) {
            val sinceAnchorStats = if (hasUsage) {
                queryMobileUsage(plan.anchorTimestampMs, now, excludedPackages, unlimitedWindows)
            } else {
                MobileStatsResult(0L, 0L, 0L, emptyList())
            }
            remainingBytes = (plan.anchorRemainingBytes - sinceAnchorStats.countableBytes).coerceAtLeast(0L)
            effectiveUsedBytes = (plan.totalBytes - remainingBytes).coerceAtLeast(0L)
        } else {
            effectiveUsedBytes = cycleStats.countableBytes
            remainingBytes = (plan.totalBytes - effectiveUsedBytes).coerceAtLeast(0L)
        }

        val totalBytes = plan.totalBytes.coerceAtLeast(1L)
        val remainingPercent = ((remainingBytes.toDouble() / totalBytes.toDouble()) * 100.0)
            .toInt()
            .coerceIn(0, 100)
        val usedPercent = (100 - remainingPercent).coerceIn(0, 100)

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
            hasSmsPermission = hasSms,
            countableUsedBytes = effectiveUsedBytes,
            todayCountableBytes = todayStats.countableBytes,
            unlimitedSocialBytes = cycleStats.excludedSocialBytes,
            unlimitedTimeBytes = cycleStats.excludedTimeBytes,
            unlimitedWindowCount = unlimitedWindows.size,
            isUnlimitedTimeActiveNow = isUnlimitedActiveNow,
            remainingBytes = remainingBytes,
            totalBytes = plan.totalBytes,
            usedPercent = usedPercent,
            remainingPercent = remainingPercent,
            daysRemaining = daysRemaining,
            hoursRemaining = hoursRemaining,
            dailyAllowanceBytes = dailyAllowanceBytes,
            isExpired = isExpired,
            excludeUnlimitedEnabled = excludeSocialEnabled,
            topApps = cycleStats.topApps.take(6),
            topCountableApp = cycleStats.topApps.firstOrNull { !it.isExcludedSocial },
            updatedAtMs = now
        )
    }

    private data class MobileStatsResult(
        val countableBytes: Long,
        val excludedSocialBytes: Long,
        val excludedTimeBytes: Long,
        val topApps: List<AppUsageItem>
    )

    @Suppress("DEPRECATION")
    private fun queryMobileUsage(
        startMs: Long,
        endMs: Long,
        excludedPackages: Set<String>,
        unlimitedWindows: List<UnlimitedTimeWindow>
    ): MobileStatsResult {
        if (endMs <= startMs) return MobileStatsResult(0L, 0L, 0L, emptyList())
        val statsManager = context.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        val pm = context.packageManager
        val countableByUid = HashMap<Int, Long>()
        val socialByUid = HashMap<Int, Long>()
        var totalExcludedTime = 0L

        try {
            val networkStats = statsManager.queryDetails(
                ConnectivityManager.TYPE_MOBILE,
                null,
                startMs,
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

                // Clamp bucket proportionally to [startMs, endMs]
                val clampedStart = maxOf(bStart, startMs)
                val clampedEnd = minOf(bEnd, endMs)
                if (clampedEnd <= clampedStart) continue

                val inRangeMs = clampedEnd - clampedStart
                val inRangeBytes = if (inRangeMs >= bDuration) {
                    rawTotal
                } else {
                    (rawTotal.toDouble() * inRangeMs.toDouble() / bDuration.toDouble()).roundToLong()
                }
                if (inRangeBytes <= 0L) continue

                // Subtract overlap with Telcel "Internet por tiempo" unlimited windows
                val unlimOverlapMs = computeUnionOverlapMs(clampedStart, clampedEnd, unlimitedWindows)
                val timeExcludedBytes = if (unlimOverlapMs <= 0L) {
                    0L
                } else if (unlimOverlapMs >= inRangeMs) {
                    inRangeBytes
                } else {
                    (inRangeBytes.toDouble() * unlimOverlapMs.toDouble() / inRangeMs.toDouble()).roundToLong()
                }
                totalExcludedTime += timeExcludedBytes

                val netBytes = (inRangeBytes - timeExcludedBytes).coerceAtLeast(0L)
                if (netBytes <= 0L) continue

                val uid = bucket.uid
                if (isUidExcludedSocial(pm, uid, excludedPackages)) {
                    socialByUid[uid] = (socialByUid[uid] ?: 0L) + netBytes
                } else {
                    countableByUid[uid] = (countableByUid[uid] ?: 0L) + netBytes
                }
            }
            networkStats.close()
        } catch (_: SecurityException) {
            return MobileStatsResult(0L, 0L, 0L, emptyList())
        } catch (_: Exception) {
            return MobileStatsResult(0L, 0L, 0L, emptyList())
        }

        val countableTotal = countableByUid.values.sum()
        val socialTotal = socialByUid.values.sum()

        val allUids = (countableByUid.keys + socialByUid.keys)
        val appItems = allUids.map { uid ->
            val isSocial = socialByUid.containsKey(uid) && !countableByUid.containsKey(uid)
            val bytes = (countableByUid[uid] ?: 0L) + (socialByUid[uid] ?: 0L)
            val (pkg, label) = resolveUidIdentity(pm, uid)
            AppUsageItem(uid, pkg, label, bytes, isSocial)
        }.sortedByDescending { it.bytes }

        return MobileStatsResult(countableTotal, socialTotal, totalExcludedTime, appItems)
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

    private fun isUidExcludedSocial(
        pm: PackageManager,
        uid: Int,
        excludedPackages: Set<String>
    ): Boolean {
        if (excludedPackages.isEmpty()) return false
        if (uid <= 0 || uid == Process.SYSTEM_UID) return false
        val pkgs = pm.getPackagesForUid(uid) ?: return false
        return pkgs.any { it in excludedPackages }
    }

    private fun resolveUidIdentity(pm: PackageManager, uid: Int): Pair<String, String> {
        return when (uid) {
            NetworkStats.Bucket.UID_TETHERING -> "android.tethering" to "Zona Wi-Fi / Hotspot"
            NetworkStats.Bucket.UID_REMOVED -> "android.removed" to "Apps desinstaladas"
            Process.SYSTEM_UID -> "android.system" to "Sistema Android"
            else -> {
                val primaryPkg = pm.getPackagesForUid(uid)?.firstOrNull() ?: "uid.$uid"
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
        fun formatBytes(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe >= BYTES_PER_GB -> String.format(Locale.US, "%.2f GB", safe.toDouble() / BYTES_PER_GB)
                safe >= 10 * BYTES_PER_MB -> String.format(Locale.US, "%.0f MB", safe.toDouble() / BYTES_PER_MB)
                safe >= BYTES_PER_MB -> String.format(Locale.US, "%.1f MB", safe.toDouble() / BYTES_PER_MB)
                safe >= 1_000L -> String.format(Locale.US, "%.0f KB", safe.toDouble() / 1_000.0)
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

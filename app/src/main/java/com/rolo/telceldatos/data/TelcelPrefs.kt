package com.rolo.telceldatos.data

import android.content.Context
import android.content.SharedPreferences
import com.rolo.telceldatos.model.BYTES_PER_GB
import com.rolo.telceldatos.model.RechargePlan
import com.rolo.telceldatos.model.SyncSource
import com.rolo.telceldatos.model.TelcelCatalog
import com.rolo.telceldatos.model.TelcelPreset
import com.rolo.telceldatos.model.UnlimitedTimeWindow
import java.util.concurrent.TimeUnit

class TelcelPrefs(context: Context) {

    data class AnchorBaselineSnapshot(
        val countableBytes: Long,
        val trafficMobileBytes: Long?,
        val trafficExcludedBytes: Long?,
        val elapsedRealtimeMs: Long
    )

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getActivePlan(): RechargePlan {
        val now = System.currentTimeMillis()
        val hasSaved = prefs.contains(KEY_START_TIME)
        if (!hasSaved) {
            val defaultPreset = TelcelCatalog.presets.first() // ASL $200
            return RechargePlan(
                name = "Amigo Sin Límite $${defaultPreset.amountMxn}",
                amountMxn = defaultPreset.amountMxn,
                totalBytes = (defaultPreset.totalGb * BYTES_PER_GB).toLong(),
                startTimeMs = now,
                endTimeMs = now + TimeUnit.DAYS.toMillis(defaultPreset.validityDays.toLong()),
                anchorRemainingBytes = null,
                anchorTimestampMs = null,
                syncSource = SyncSource.MANUAL_PLAN
            )
        }

        val anchorRem = if (prefs.contains(KEY_ANCHOR_REMAINING)) {
            prefs.getLong(KEY_ANCHOR_REMAINING, -1L).takeIf { it >= 0L }
        } else null
        val anchorTs = if (prefs.contains(KEY_ANCHOR_TIME)) {
            prefs.getLong(KEY_ANCHOR_TIME, -1L).takeIf { it > 0L }
        } else null
        val baselineMatchesAnchor = anchorTs != null &&
            prefs.getLong(KEY_ANCHOR_BASELINE_TIME, -1L) == anchorTs
        val anchorBaseline = if (baselineMatchesAnchor && prefs.contains(KEY_ANCHOR_BASELINE)) {
            prefs.getLong(KEY_ANCHOR_BASELINE, -1L).takeIf { it >= 0L }
        } else null
        val anchorTsMobile = if (baselineMatchesAnchor && prefs.contains(KEY_ANCHOR_TS_MOBILE)) {
            prefs.getLong(KEY_ANCHOR_TS_MOBILE, -1L).takeIf { it >= 0L }
        } else null
        val anchorTsExcluded = if (baselineMatchesAnchor && prefs.contains(KEY_ANCHOR_TS_EXCLUDED)) {
            prefs.getLong(KEY_ANCHOR_TS_EXCLUDED, -1L).takeIf { it >= 0L }
        } else null
        val anchorElapsedRt = if (baselineMatchesAnchor && prefs.contains(KEY_ANCHOR_ELAPSED_RT)) {
            prefs.getLong(KEY_ANCHOR_ELAPSED_RT, -1L).takeIf { it >= 0L }
        } else null
        val anchorDetailed = if (anchorTs != null) {
            prefs.getBoolean(KEY_ANCHOR_DETAILED, true)
        } else true
        val sourceName = prefs.getString(KEY_SYNC_SOURCE, SyncSource.MANUAL_PLAN.name)
        val syncSource = runCatching { SyncSource.valueOf(sourceName ?: "") }
            .getOrDefault(SyncSource.MANUAL_PLAN)

        return RechargePlan(
            name = prefs.getString(KEY_PLAN_NAME, "Amigo Sin Límite $200") ?: "Amigo Sin Límite $200",
            amountMxn = prefs.getInt(KEY_AMOUNT_MXN, 200),
            totalBytes = prefs.getLong(KEY_TOTAL_BYTES, (3.5 * BYTES_PER_GB).toLong()),
            startTimeMs = prefs.getLong(KEY_START_TIME, now),
            endTimeMs = prefs.getLong(KEY_END_TIME, now + TimeUnit.DAYS.toMillis(30)),
            anchorRemainingBytes = anchorRem,
            anchorTimestampMs = anchorTs,
            syncSource = syncSource,
            lastSmsSnippet = prefs.getString(KEY_LAST_SMS_SNIPPET, null),
            lastSmsSender = prefs.getString(KEY_LAST_SMS_SENDER, null),
            lastSmsTimeMs = prefs.getLong(KEY_LAST_SMS_TIME, 0L).takeIf { it > 0L },
            anchorBaselineCountableBytes = anchorBaseline,
            anchorTrafficStatsMobileBytes = anchorTsMobile,
            anchorTrafficStatsExcludedBytes = anchorTsExcluded,
            anchorElapsedRealtimeMs = anchorElapsedRt,
            anchorIsDetailed = anchorDetailed
        )
    }

    fun savePlan(plan: RechargePlan) {
        val prevBaselineTime = prefs.getLong(KEY_ANCHOR_BASELINE_TIME, -1L)
        val hasValidBaseline = plan.anchorRemainingBytes != null &&
            plan.anchorTimestampMs != null &&
            plan.anchorBaselineCountableBytes != null &&
            (prevBaselineTime == -1L || prevBaselineTime == plan.anchorTimestampMs)

        prefs.edit().apply {
            putString(KEY_PLAN_NAME, plan.name)
            putInt(KEY_AMOUNT_MXN, plan.amountMxn)
            putLong(KEY_TOTAL_BYTES, plan.totalBytes)
            putLong(KEY_START_TIME, plan.startTimeMs)
            putLong(KEY_END_TIME, plan.endTimeMs)
            if (plan.anchorRemainingBytes != null && plan.anchorTimestampMs != null) {
                putLong(KEY_ANCHOR_REMAINING, plan.anchorRemainingBytes)
                putLong(KEY_ANCHOR_TIME, plan.anchorTimestampMs)
                putBoolean(KEY_ANCHOR_DETAILED, plan.anchorIsDetailed)
            } else {
                remove(KEY_ANCHOR_REMAINING)
                remove(KEY_ANCHOR_TIME)
                remove(KEY_ANCHOR_DETAILED)
            }
            if (hasValidBaseline) {
                putLong(KEY_ANCHOR_BASELINE, plan.anchorBaselineCountableBytes!!)
                putLong(KEY_ANCHOR_BASELINE_TIME, plan.anchorTimestampMs!!)
                if (plan.anchorTrafficStatsMobileBytes != null) {
                    putLong(KEY_ANCHOR_TS_MOBILE, plan.anchorTrafficStatsMobileBytes)
                } else {
                    remove(KEY_ANCHOR_TS_MOBILE)
                }
                if (plan.anchorTrafficStatsExcludedBytes != null) {
                    putLong(KEY_ANCHOR_TS_EXCLUDED, plan.anchorTrafficStatsExcludedBytes)
                } else {
                    remove(KEY_ANCHOR_TS_EXCLUDED)
                }
                if (plan.anchorElapsedRealtimeMs != null) {
                    putLong(KEY_ANCHOR_ELAPSED_RT, plan.anchorElapsedRealtimeMs)
                } else {
                    remove(KEY_ANCHOR_ELAPSED_RT)
                }
            } else {
                remove(KEY_ANCHOR_BASELINE)
                remove(KEY_ANCHOR_BASELINE_TIME)
                remove(KEY_ANCHOR_TS_MOBILE)
                remove(KEY_ANCHOR_TS_EXCLUDED)
                remove(KEY_ANCHOR_ELAPSED_RT)
            }
            putString(KEY_SYNC_SOURCE, plan.syncSource.name)
            if (plan.lastSmsSnippet != null) putString(KEY_LAST_SMS_SNIPPET, plan.lastSmsSnippet)
            if (plan.lastSmsSender != null) putString(KEY_LAST_SMS_SENDER, plan.lastSmsSender)
            if (plan.lastSmsTimeMs != null) putLong(KEY_LAST_SMS_TIME, plan.lastSmsTimeMs)
            apply()
        }
    }

    fun attachBaselineToCurrentAnchor(baseline: AnchorBaselineSnapshot) {
        val current = getActivePlan()
        val anchorTs = current.anchorTimestampMs ?: return
        prefs.edit().apply {
            putLong(KEY_ANCHOR_BASELINE, baseline.countableBytes)
            putLong(KEY_ANCHOR_BASELINE_TIME, anchorTs)
            if (baseline.trafficMobileBytes != null) {
                putLong(KEY_ANCHOR_TS_MOBILE, baseline.trafficMobileBytes)
            } else {
                remove(KEY_ANCHOR_TS_MOBILE)
            }
            if (baseline.trafficExcludedBytes != null) {
                putLong(KEY_ANCHOR_TS_EXCLUDED, baseline.trafficExcludedBytes)
            } else {
                remove(KEY_ANCHOR_TS_EXCLUDED)
            }
            putLong(KEY_ANCHOR_ELAPSED_RT, baseline.elapsedRealtimeMs)
            apply()
        }
    }

    fun getCalibrationFactor(): Float =
        prefs.getFloat(KEY_CALIBRATION_FACTOR, 1.0f).coerceIn(0.90f, 1.25f)

    fun setCalibrationFactor(factor: Float) {
        prefs.edit().putFloat(KEY_CALIBRATION_FACTOR, factor.coerceIn(0.90f, 1.25f)).apply()
    }

    fun resetCalibrationFactor() {
        prefs.edit().remove(KEY_CALIBRATION_FACTOR).apply()
    }

    fun getUnlimitedWindows(): List<UnlimitedTimeWindow> {
        val raw = prefs.getString(KEY_UNLIMITED_WINDOWS, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return raw.split(";").mapNotNull { entry ->
            val parts = entry.split(":")
            if (parts.size != 2) return@mapNotNull null
            val start = parts[0].toLongOrNull() ?: return@mapNotNull null
            val end = parts[1].toLongOrNull() ?: return@mapNotNull null
            if (end > start) UnlimitedTimeWindow(start, end) else null
        }.sortedBy { it.startMs }
    }

    fun saveUnlimitedWindows(windows: List<UnlimitedTimeWindow>) {
        val encoded = windows
            .filter { it.endMs > it.startMs }
            .sortedBy { it.startMs }
            .joinToString(";") { "${it.startMs}:${it.endMs}" }
        prefs.edit().putString(KEY_UNLIMITED_WINDOWS, encoded).apply()
    }

    fun addOrUpdateUnlimitedWindow(window: UnlimitedTimeWindow) {
        val existing = getUnlimitedWindows().toMutableList()
        val idx = existing.indexOfFirst { kotlin.math.abs(it.startMs - window.startMs) < 60_000L }
        if (idx >= 0) {
            existing[idx] = window
        } else {
            existing.add(window)
        }
        saveUnlimitedWindows(existing)
    }

    fun closeLatestUnlimitedWindow(endMs: Long) {
        val existing = getUnlimitedWindows().toMutableList()
        val idx = existing.indexOfLast { it.startMs <= endMs && endMs - it.startMs <= TimeUnit.HOURS.toMillis(24) }
        if (idx >= 0) {
            existing[idx] = existing[idx].copy(endMs = endMs)
            saveUnlimitedWindows(existing)
        }
    }

    fun getPreferredBytesForAmount(amountMxn: Int): Long? {
        val v = prefs.getLong("${KEY_PREFERRED_BYTES_PREFIX}$amountMxn", -1L)
        return v.takeIf { it > 0L }
    }

    fun setPreferredBytesForAmount(amountMxn: Int, bytes: Long) {
        if (amountMxn > 0 && bytes > 0L) {
            prefs.edit().putLong("${KEY_PREFERRED_BYTES_PREFIX}$amountMxn", bytes).apply()
        }
    }

    fun applyMiTelcelSync(
        totalBytes: Long,
        remainingBytes: Long,
        daysRemaining: Int? = null,
        syncTimeMs: Long = System.currentTimeMillis(),
        baseline: AnchorBaselineSnapshot? = null,
        isDetailed: Boolean = true
    ) {
        val current = getActivePlan()
        val safeTotal = maxOf(totalBytes, remainingBytes)
        val newEndMs = if (daysRemaining != null && daysRemaining >= 0) {
            val cal = java.util.Calendar.getInstance().apply {
                timeInMillis = syncTimeMs
                add(java.util.Calendar.DAY_OF_YEAR, daysRemaining)
                set(java.util.Calendar.HOUR_OF_DAY, 23)
                set(java.util.Calendar.MINUTE, 59)
                set(java.util.Calendar.SECOND, 59)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            cal.timeInMillis
        } else {
            current.endTimeMs
        }
        setPreferredBytesForAmount(current.amountMxn, safeTotal)
        prefs.edit().remove(KEY_ANCHOR_BASELINE_TIME).apply()
        savePlan(
            current.copy(
                totalBytes = safeTotal,
                endTimeMs = newEndMs,
                anchorRemainingBytes = remainingBytes,
                anchorTimestampMs = syncTimeMs,
                syncSource = SyncSource.MI_TELCEL,
                anchorBaselineCountableBytes = baseline?.countableBytes,
                anchorTrafficStatsMobileBytes = baseline?.trafficMobileBytes,
                anchorTrafficStatsExcludedBytes = baseline?.trafficExcludedBytes,
                anchorElapsedRealtimeMs = baseline?.elapsedRealtimeMs,
                anchorIsDetailed = isDetailed
            )
        )
    }

    fun applyPreset(preset: TelcelPreset, startMs: Long = System.currentTimeMillis()) {
        val current = getActivePlan()
        val total = (preset.totalGb * BYTES_PER_GB).toLong()
        setPreferredBytesForAmount(preset.amountMxn, total)
        val plan = RechargePlan(
            name = "Amigo Sin Límite $${preset.amountMxn}",
            amountMxn = preset.amountMxn,
            totalBytes = total,
            startTimeMs = startMs,
            endTimeMs = startMs + TimeUnit.DAYS.toMillis(preset.validityDays.toLong()),
            anchorRemainingBytes = null,
            anchorTimestampMs = null,
            syncSource = SyncSource.MANUAL_PLAN,
            lastSmsSnippet = current.lastSmsSnippet,
            lastSmsSender = current.lastSmsSender,
            lastSmsTimeMs = current.lastSmsTimeMs,
            anchorBaselineCountableBytes = null,
            anchorTrafficStatsMobileBytes = null,
            anchorTrafficStatsExcludedBytes = null,
            anchorElapsedRealtimeMs = null,
            anchorIsDetailed = true
        )
        savePlan(plan)
        saveUnlimitedWindows(emptyList())
    }

    fun applyManualCalibration(
        remainingBytes: Long,
        newExpiryMs: Long? = null,
        baseline: AnchorBaselineSnapshot? = null,
        isDetailed: Boolean = true
    ) {
        val current = getActivePlan()
        val now = System.currentTimeMillis()
        val adjustedTotal = maxOf(current.totalBytes, remainingBytes)
        prefs.edit().remove(KEY_ANCHOR_BASELINE_TIME).apply()
        savePlan(
            current.copy(
                totalBytes = adjustedTotal,
                endTimeMs = newExpiryMs ?: current.endTimeMs,
                anchorRemainingBytes = remainingBytes,
                anchorTimestampMs = now,
                syncSource = SyncSource.MANUAL_CALIBRATION,
                anchorBaselineCountableBytes = baseline?.countableBytes,
                anchorTrafficStatsMobileBytes = baseline?.trafficMobileBytes,
                anchorTrafficStatsExcludedBytes = baseline?.trafficExcludedBytes,
                anchorElapsedRealtimeMs = baseline?.elapsedRealtimeMs,
                anchorIsDetailed = isDetailed
            )
        )
    }

    fun isExcludeUnlimitedSocialEnabled(): Boolean =
        prefs.getBoolean(KEY_EXCLUDE_SOCIAL, true)

    fun setExcludeUnlimitedSocialEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_EXCLUDE_SOCIAL, enabled).apply()
    }

    fun getEnabledSocialIds(): Set<String> {
        val saved = prefs.getStringSet(KEY_SOCIAL_IDS, null)
        return saved?.toSet() ?: TelcelCatalog.defaultSocialApps.map { it.id }.toSet()
    }

    fun setEnabledSocialIds(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_SOCIAL_IDS, ids).apply()
    }

    fun getExcludedPackages(): Set<String> {
        if (!isExcludeUnlimitedSocialEnabled()) return emptySet()
        val enabledIds = getEnabledSocialIds()
        return TelcelCatalog.defaultSocialApps
            .filter { it.id in enabledIds }
            .flatMap { it.packages }
            .toSet()
    }

    fun isDoubleDataEnabled(): Boolean = prefs.getBoolean(KEY_DOUBLE_DATA, false)

    fun setDoubleDataEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DOUBLE_DATA, enabled).apply()
    }

    fun getLastLowDataAlertCycle(): Long = prefs.getLong(KEY_ALERT_LOW_DATA_CYCLE, 0L)

    fun setLastLowDataAlertCycle(cycleStartMs: Long) {
        prefs.edit().putLong(KEY_ALERT_LOW_DATA_CYCLE, cycleStartMs).apply()
    }

    fun getLastExpiryAlertCycle(): Long = prefs.getLong(KEY_ALERT_EXPIRY_CYCLE, 0L)

    fun setLastExpiryAlertCycle(cycleStartMs: Long) {
        prefs.edit().putLong(KEY_ALERT_EXPIRY_CYCLE, cycleStartMs).apply()
    }

    fun getLastProcessedSmsTimestamp(): Long = prefs.getLong(KEY_LAST_SMS_PROCESSED_TS, 0L)

    fun setLastProcessedSmsTimestamp(ts: Long) {
        prefs.edit().putLong(KEY_LAST_SMS_PROCESSED_TS, ts).apply()
    }

    companion object {
        private const val PREFS_NAME = "telcel_datos_prefs"
        private const val KEY_PLAN_NAME = "plan_name"
        private const val KEY_AMOUNT_MXN = "amount_mxn"
        private const val KEY_TOTAL_BYTES = "total_bytes"
        private const val KEY_START_TIME = "start_time"
        private const val KEY_END_TIME = "end_time"
        private const val KEY_ANCHOR_REMAINING = "anchor_remaining"
        private const val KEY_ANCHOR_TIME = "anchor_time"
        private const val KEY_ANCHOR_BASELINE = "anchor_baseline"
        private const val KEY_ANCHOR_BASELINE_TIME = "anchor_baseline_time"
        private const val KEY_ANCHOR_TS_MOBILE = "anchor_ts_mobile"
        private const val KEY_ANCHOR_TS_EXCLUDED = "anchor_ts_excluded"
        private const val KEY_ANCHOR_ELAPSED_RT = "anchor_elapsed_rt"
        private const val KEY_ANCHOR_DETAILED = "anchor_detailed"
        private const val KEY_CALIBRATION_FACTOR = "calibration_factor"
        private const val KEY_SYNC_SOURCE = "sync_source"
        private const val KEY_LAST_SMS_SNIPPET = "last_sms_snippet"
        private const val KEY_LAST_SMS_SENDER = "last_sms_sender"
        private const val KEY_LAST_SMS_TIME = "last_sms_time"
        private const val KEY_EXCLUDE_SOCIAL = "exclude_social"
        private const val KEY_SOCIAL_IDS = "social_ids"
        private const val KEY_LAST_SMS_PROCESSED_TS = "last_sms_processed_ts"
        private const val KEY_UNLIMITED_WINDOWS = "unlimited_windows"
        private const val KEY_PREFERRED_BYTES_PREFIX = "preferred_bytes_"
        private const val KEY_DOUBLE_DATA = "double_data_promo"
        private const val KEY_ALERT_LOW_DATA_CYCLE = "alert_low_data_cycle"
        private const val KEY_ALERT_EXPIRY_CYCLE = "alert_expiry_cycle"
    }
}

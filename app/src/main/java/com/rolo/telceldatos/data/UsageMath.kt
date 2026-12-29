package com.rolo.telceldatos.data

import com.rolo.telceldatos.model.BYTES_PER_MB
import kotlin.math.roundToLong

object UsageMath {

    const val MIN_CALIBRATION_FACTOR = 0.90f
    const val MAX_CALIBRATION_FACTOR = 1.25f

    fun reconcileUnattributedBytes(
        deviceTotalBytes: Long,
        countableBytes: Long,
        excludedSocialBytes: Long,
        excludedTimeBytes: Long,
        isUnlimitedNow: Boolean,
        hasExcludedSocial: Boolean = false
    ): Long {
        val safeCountable = countableBytes.coerceAtLeast(0L)
        val safeSocial = excludedSocialBytes.coerceAtLeast(0L)
        val safeTime = excludedTimeBytes.coerceAtLeast(0L)
        val detailTotal = safeCountable + safeSocial + safeTime
        val unattributed = (deviceTotalBytes - detailTotal).coerceAtLeast(0L)
        if (unattributed == 0L) return safeCountable

        return if (detailTotal > 0L) {
            val share = (unattributed.toDouble() * safeCountable.toDouble() / detailTotal.toDouble()).roundToLong()
            safeCountable + share
        } else if (!isUnlimitedNow && !hasExcludedSocial) {
            safeCountable + unattributed
        } else {
            safeCountable
        }
    }

    fun computeTrafficStatsCountableDelta(
        anchorTsMobile: Long?,
        anchorTsExcluded: Long?,
        anchorElapsedRt: Long?,
        currentTsMobile: Long?,
        currentTsExcluded: Long?,
        currentElapsedRt: Long,
        hasExcludedPackages: Boolean = false
    ): Long? {
        val rebooted = anchorElapsedRt == null ||
            currentElapsedRt < anchorElapsedRt ||
            currentTsMobile == null ||
            anchorTsMobile == null ||
            currentTsMobile < anchorTsMobile
        if (rebooted) return null

        // Per-UID TrafficStats returns UNSUPPORTED (-1) on Android 7+; never treat missing excluded counters as 0
        if (hasExcludedPackages && (anchorTsExcluded == null || currentTsExcluded == null)) {
            return null
        }

        val tsMobileDelta = (currentTsMobile!! - anchorTsMobile!!).coerceAtLeast(0L)
        val tsExclDelta = if (
            currentTsExcluded != null &&
            anchorTsExcluded != null &&
            currentTsExcluded >= anchorTsExcluded
        ) {
            currentTsExcluded - anchorTsExcluded
        } else {
            0L
        }
        return (tsMobileDelta - tsExclDelta).coerceAtLeast(0L)
    }

    fun computeSinceAnchorRawBytes(
        currentCycleCountable: Long,
        anchorBaselineCountable: Long?,
        fallbackRangeCountable: Long,
        anchorTsMobile: Long?,
        anchorTsExcluded: Long?,
        anchorElapsedRt: Long?,
        currentTsMobile: Long?,
        currentTsExcluded: Long?,
        currentElapsedRt: Long,
        hasUnlimitedWindowAfterAnchor: Boolean,
        hasExcludedPackages: Boolean = false
    ): Long {
        if (anchorBaselineCountable == null) {
            return fallbackRangeCountable.coerceAtLeast(0L)
        }

        val nsmDelta = (currentCycleCountable - anchorBaselineCountable).coerceAtLeast(0L)
        if (hasUnlimitedWindowAfterAnchor) {
            return nsmDelta
        }

        val tsCountableDelta = computeTrafficStatsCountableDelta(
            anchorTsMobile = anchorTsMobile,
            anchorTsExcluded = anchorTsExcluded,
            anchorElapsedRt = anchorElapsedRt,
            currentTsMobile = currentTsMobile,
            currentTsExcluded = currentTsExcluded,
            currentElapsedRt = currentElapsedRt,
            hasExcludedPackages = hasExcludedPackages
        ) ?: return nsmDelta

        return maxOf(nsmDelta, tsCountableDelta)
    }

    fun applyCalibrationFactor(rawBytes: Long, factor: Float): Long {
        val safeRaw = rawBytes.coerceAtLeast(0L)
        val clamped = factor.coerceIn(MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR)
        return (safeRaw.toDouble() * clamped.toDouble()).roundToLong().coerceAtLeast(0L)
    }

    fun updateCalibrationFactor(
        oldFactor: Float,
        previousAnchorRemaining: Long?,
        newRemainingBytes: Long,
        localRawDeltaSincePrevAnchor: Long,
        bothDetailed: Boolean
    ): Float {
        val safeOld = oldFactor.coerceIn(MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR)
        if (previousAnchorRemaining == null) return safeOld

        val telcelDelta = previousAnchorRemaining - newRemainingBytes
        val minTelcelDelta = if (bothDetailed) 50L * BYTES_PER_MB else 500L * BYTES_PER_MB
        if (telcelDelta < minTelcelDelta || localRawDeltaSincePrevAnchor < 30L * BYTES_PER_MB) {
            return safeOld
        }

        val observed = (telcelDelta.toDouble() / localRawDeltaSincePrevAnchor.toDouble())
            .toFloat()
            .coerceIn(MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR)
        return (safeOld * 0.4f + observed * 0.6f)
            .coerceIn(MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR)
    }
}

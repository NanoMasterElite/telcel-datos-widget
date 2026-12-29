package com.rolo.telceldatos.data

import com.rolo.telceldatos.model.BYTES_PER_GB
import com.rolo.telceldatos.model.BYTES_PER_KB
import com.rolo.telceldatos.model.BYTES_PER_MB
import org.junit.Assert.assertEquals
import org.junit.Test

class UsageMathTest {

    @Test
    fun binaryConstantsMatchTelcelStandard() {
        assertEquals(1_024L, BYTES_PER_KB)
        assertEquals(1_024L * BYTES_PER_KB, BYTES_PER_MB)
        assertEquals(1_024L * BYTES_PER_MB, BYTES_PER_GB)
    }

    @Test
    fun reconcileUnattributedBytesSplitsProportionally() {
        // 300 MB countable + 700 MB social = 1000 MB detail, 1100 MB device -> 100 MB unattributed
        // Countable gets 30% -> 30 MB -> 330 MB
        val result = UsageMath.reconcileUnattributedBytes(
            deviceTotalBytes = 1_100L * BYTES_PER_MB,
            countableBytes = 300L * BYTES_PER_MB,
            excludedSocialBytes = 700L * BYTES_PER_MB,
            excludedTimeBytes = 0L,
            isUnlimitedNow = false
        )
        assertEquals(330L * BYTES_PER_MB, result)
    }

    @Test
    fun reconcileUnattributedBytesHandlesZeroDetailAndNegativeDiff() {
        // No detail rows and not unlimited -> attribute device total
        val fromDevice = UsageMath.reconcileUnattributedBytes(
            deviceTotalBytes = 40L * BYTES_PER_MB,
            countableBytes = 0L,
            excludedSocialBytes = 0L,
            excludedTimeBytes = 0L,
            isUnlimitedNow = false
        )
        assertEquals(40L * BYTES_PER_MB, fromDevice)

        // No detail rows while unlimited active -> do not charge
        val whileUnlimited = UsageMath.reconcileUnattributedBytes(
            deviceTotalBytes = 40L * BYTES_PER_MB,
            countableBytes = 0L,
            excludedSocialBytes = 0L,
            excludedTimeBytes = 0L,
            isUnlimitedNow = true
        )
        assertEquals(0L, whileUnlimited)

        // deviceTotal < detailTotal -> never negative or reduced
        val clamped = UsageMath.reconcileUnattributedBytes(
            deviceTotalBytes = 200L * BYTES_PER_MB,
            countableBytes = 250L * BYTES_PER_MB,
            excludedSocialBytes = 0L,
            excludedTimeBytes = 0L,
            isUnlimitedNow = false
        )
        assertEquals(250L * BYTES_PER_MB, clamped)
    }

    @Test
    fun computeSinceAnchorUsesBaselineAndTrafficStatsHybrid() {
        // Baseline prevents double counting pre-anchor traffic
        val nsmOnly = UsageMath.computeSinceAnchorRawBytes(
            currentCycleCountable = 1_200L * BYTES_PER_MB,
            anchorBaselineCountable = 1_000L * BYTES_PER_MB,
            fallbackRangeCountable = 999L * BYTES_PER_MB,
            anchorTsMobile = 500L * BYTES_PER_MB,
            anchorTsExcluded = 100L * BYTES_PER_MB,
            anchorElapsedRt = 10_000L,
            currentTsMobile = 600L * BYTES_PER_MB,
            currentTsExcluded = 150L * BYTES_PER_MB,
            currentElapsedRt = 20_000L,
            hasUnlimitedWindowAfterAnchor = false
        )
        // nsmDelta = 200 MB, tsCountableDelta = (100 - 50) = 50 MB -> max = 200 MB
        assertEquals(200L * BYTES_PER_MB, nsmOnly)

        // TrafficStats catches fresh traffic before NetworkStatsManager flushes buckets
        val tsAhead = UsageMath.computeSinceAnchorRawBytes(
            currentCycleCountable = 1_000L * BYTES_PER_MB,
            anchorBaselineCountable = 1_000L * BYTES_PER_MB,
            fallbackRangeCountable = 0L,
            anchorTsMobile = 500L * BYTES_PER_MB,
            anchorTsExcluded = 100L * BYTES_PER_MB,
            anchorElapsedRt = 10_000L,
            currentTsMobile = 620L * BYTES_PER_MB,
            currentTsExcluded = 140L * BYTES_PER_MB,
            currentElapsedRt = 20_000L,
            hasUnlimitedWindowAfterAnchor = false
        )
        // nsmDelta = 0 MB, tsCountableDelta = (120 - 40) = 80 MB -> 80 MB
        assertEquals(80L * BYTES_PER_MB, tsAhead)
    }

    @Test
    fun computeSinceAnchorHandlesRebootUnlimitedAndFallback() {
        // Reboot detected (currentElapsedRt < anchorElapsedRt) -> ignores TrafficStats
        val afterReboot = UsageMath.computeSinceAnchorRawBytes(
            currentCycleCountable = 1_150L * BYTES_PER_MB,
            anchorBaselineCountable = 1_000L * BYTES_PER_MB,
            fallbackRangeCountable = 0L,
            anchorTsMobile = 500L * BYTES_PER_MB,
            anchorTsExcluded = 0L,
            anchorElapsedRt = 50_000L,
            currentTsMobile = 900L * BYTES_PER_MB,
            currentTsExcluded = 0L,
            currentElapsedRt = 10_000L,
            hasUnlimitedWindowAfterAnchor = false
        )
        assertEquals(150L * BYTES_PER_MB, afterReboot)

        // Unlimited window active after anchor -> ignores TrafficStats
        val duringUnlimited = UsageMath.computeSinceAnchorRawBytes(
            currentCycleCountable = 1_020L * BYTES_PER_MB,
            anchorBaselineCountable = 1_000L * BYTES_PER_MB,
            fallbackRangeCountable = 0L,
            anchorTsMobile = 500L * BYTES_PER_MB,
            anchorTsExcluded = 0L,
            anchorElapsedRt = 10_000L,
            currentTsMobile = 900L * BYTES_PER_MB,
            currentTsExcluded = 0L,
            currentElapsedRt = 20_000L,
            hasUnlimitedWindowAfterAnchor = true
        )
        assertEquals(20L * BYTES_PER_MB, duringUnlimited)

        // No baseline -> uses fallback range
        val fallback = UsageMath.computeSinceAnchorRawBytes(
            currentCycleCountable = 1_500L * BYTES_PER_MB,
            anchorBaselineCountable = null,
            fallbackRangeCountable = 320L * BYTES_PER_MB,
            anchorTsMobile = null,
            anchorTsExcluded = null,
            anchorElapsedRt = null,
            currentTsMobile = null,
            currentTsExcluded = null,
            currentElapsedRt = 20_000L,
            hasUnlimitedWindowAfterAnchor = false
        )
        assertEquals(320L * BYTES_PER_MB, fallback)
    }

    @Test
    fun updateCalibrationFactorAppliesEmaClampingAndThresholds() {
        // Too small delta for rounded readings -> unchanged
        val ignored = UsageMath.updateCalibrationFactor(
            oldFactor = 1.0f,
            previousAnchorRemaining = 4_000L * BYTES_PER_MB,
            newRemainingBytes = 3_700L * BYTES_PER_MB,
            localRawDeltaSincePrevAnchor = 280L * BYTES_PER_MB,
            bothDetailed = false
        )
        assertEquals(1.0f, ignored, 0.0001f)

        // Detailed readings: Telcel deducted 110 MB, local measured 100 MB -> observed = 1.10
        // EMA = 1.0 * 0.4 + 1.10 * 0.6 = 1.06
        val updated = UsageMath.updateCalibrationFactor(
            oldFactor = 1.0f,
            previousAnchorRemaining = 4_000L * BYTES_PER_MB,
            newRemainingBytes = 3_890L * BYTES_PER_MB,
            localRawDeltaSincePrevAnchor = 100L * BYTES_PER_MB,
            bothDetailed = true
        )
        assertEquals(1.06f, updated, 0.001f)

        // Extreme observed ratio gets clamped to 1.25 -> EMA = 1.0 * 0.4 + 1.25 * 0.6 = 1.15
        val clampedHigh = UsageMath.updateCalibrationFactor(
            oldFactor = 1.0f,
            previousAnchorRemaining = 4_000L * BYTES_PER_MB,
            newRemainingBytes = 3_500L * BYTES_PER_MB,
            localRawDeltaSincePrevAnchor = 100L * BYTES_PER_MB,
            bothDetailed = true
        )
        assertEquals(1.15f, clampedHigh, 0.001f)
    }

    @Test
    fun trafficStatsIgnoredWhenExcludedPackagesActiveAndPerUidCountersUnavailable() {
        val deltaAnchorMissing = UsageMath.computeTrafficStatsCountableDelta(
            anchorTsMobile = 500L * BYTES_PER_MB,
            anchorTsExcluded = null,
            anchorElapsedRt = 10_000L,
            currentTsMobile = 900L * BYTES_PER_MB,
            currentTsExcluded = null,
            currentElapsedRt = 20_000L,
            hasExcludedPackages = true
        )
        assertEquals(null, deltaAnchorMissing)

        val deltaCurrentMissing = UsageMath.computeTrafficStatsCountableDelta(
            anchorTsMobile = 500L * BYTES_PER_MB,
            anchorTsExcluded = 100L * BYTES_PER_MB,
            anchorElapsedRt = 10_000L,
            currentTsMobile = 900L * BYTES_PER_MB,
            currentTsExcluded = null,
            currentElapsedRt = 20_000L,
            hasExcludedPackages = true
        )
        assertEquals(null, deltaCurrentMissing)

        // Huge TrafficStats mobile delta from social apps must NOT override NetworkStatsManager
        val withSocialExclusions = UsageMath.computeSinceAnchorRawBytes(
            currentCycleCountable = 1_020L * BYTES_PER_MB,
            anchorBaselineCountable = 1_000L * BYTES_PER_MB,
            fallbackRangeCountable = 0L,
            anchorTsMobile = 500L * BYTES_PER_MB,
            anchorTsExcluded = null,
            anchorElapsedRt = 10_000L,
            currentTsMobile = 1_500L * BYTES_PER_MB,
            currentTsExcluded = null,
            currentElapsedRt = 20_000L,
            hasUnlimitedWindowAfterAnchor = false,
            hasExcludedPackages = true
        )
        assertEquals(20L * BYTES_PER_MB, withSocialExclusions)

        // When no packages are excluded, TrafficStats still accelerates countable tracking
        val withoutSocialExclusions = UsageMath.computeSinceAnchorRawBytes(
            currentCycleCountable = 1_000L * BYTES_PER_MB,
            anchorBaselineCountable = 1_000L * BYTES_PER_MB,
            fallbackRangeCountable = 0L,
            anchorTsMobile = 500L * BYTES_PER_MB,
            anchorTsExcluded = null,
            anchorElapsedRt = 10_000L,
            currentTsMobile = 580L * BYTES_PER_MB,
            currentTsExcluded = null,
            currentElapsedRt = 20_000L,
            hasUnlimitedWindowAfterAnchor = false,
            hasExcludedPackages = false
        )
        assertEquals(80L * BYTES_PER_MB, withoutSocialExclusions)
    }

    @Test
    fun reconcileUnattributedBytesDoesNotChargeZeroDetailWhenSocialExcluded() {
        val result = UsageMath.reconcileUnattributedBytes(
            deviceTotalBytes = 120L * BYTES_PER_MB,
            countableBytes = 0L,
            excludedSocialBytes = 0L,
            excludedTimeBytes = 0L,
            isUnlimitedNow = false,
            hasExcludedSocial = true
        )
        assertEquals(0L, result)
    }
}

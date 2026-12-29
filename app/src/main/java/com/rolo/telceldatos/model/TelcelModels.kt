package com.rolo.telceldatos.model

const val BYTES_PER_KB = 1_024L
const val BYTES_PER_MB = 1_048_576L
const val BYTES_PER_GB = 1_073_741_824L

enum class SyncSource(val label: String) {
    MI_TELCEL("Mi Telcel"),
    SMS_RECHARGE("SMS recarga"),
    SMS_BALANCE("SMS saldo"),
    MANUAL_PLAN("Manual"),
    MANUAL_CALIBRATION("Calibrado")
}

data class UnlimitedTimeWindow(
    val startMs: Long,
    val endMs: Long
)

data class RechargePlan(
    val name: String,
    val amountMxn: Int,
    val totalBytes: Long,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val anchorRemainingBytes: Long?,
    val anchorTimestampMs: Long?,
    val syncSource: SyncSource,
    val lastSmsSnippet: String? = null,
    val lastSmsSender: String? = null,
    val lastSmsTimeMs: Long? = null,
    val anchorBaselineCountableBytes: Long? = null,
    val anchorTrafficStatsMobileBytes: Long? = null,
    val anchorTrafficStatsExcludedBytes: Long? = null,
    val anchorElapsedRealtimeMs: Long? = null,
    val anchorIsDetailed: Boolean = true
)

data class TelcelPreset(
    val id: String,
    val title: String,
    val subtitle: String,
    val amountMxn: Int,
    val totalGb: Double,
    val validityDays: Int
)

data class AppUsageItem(
    val uid: Int,
    val packageName: String,
    val label: String,
    val bytes: Long,
    val isExcludedSocial: Boolean
)

data class UsageSnapshot(
    val plan: RechargePlan,
    val hasUsagePermission: Boolean,
    val countableUsedBytes: Long,
    val todayCountableBytes: Long,
    val unlimitedSocialBytes: Long,
    val unlimitedTimeBytes: Long,
    val unlimitedWindowCount: Int,
    val isUnlimitedTimeActiveNow: Boolean,
    val remainingBytes: Long,
    val totalBytes: Long,
    val remainingPercent: Int,
    val daysRemaining: Int,
    val hoursRemaining: Long,
    val dailyAllowanceBytes: Long,
    val isExpired: Boolean,
    val excludeUnlimitedEnabled: Boolean,
    val topApps: List<AppUsageItem>,
    val updatedAtMs: Long,
    val calibrationFactor: Float = 1.0f,
    val isAnchorApproximate: Boolean = false
)

data class SocialAppOption(
    val id: String,
    val displayName: String,
    val packages: List<String>
)

sealed class SmsParseResult {
    data class RechargeDetected(
        val planName: String,
        val amountMxn: Int,
        val totalBytes: Long,
        val validityDays: Int,
        val explicitExpiryMs: Long?,
        val smsTimeMs: Long,
        val sender: String,
        val body: String
    ) : SmsParseResult()

    data class BalanceDetected(
        val remainingBytes: Long,
        val explicitExpiryMs: Long?,
        val smsTimeMs: Long,
        val sender: String,
        val body: String
    ) : SmsParseResult()

    data class PercentAlertDetected(
        val consumedPercent: Int,
        val smsTimeMs: Long,
        val sender: String,
        val body: String
    ) : SmsParseResult()

    data class UnlimitedTimeActivated(
        val startMs: Long,
        val durationHours: Int,
        val sender: String,
        val body: String
    ) : SmsParseResult()

    data class UnlimitedTimeExpired(
        val endMs: Long,
        val sender: String,
        val body: String
    ) : SmsParseResult()
}

object TelcelCatalog {
    val presets: List<TelcelPreset> = listOf(
        TelcelPreset("asl_200", "ASL $200", "3.5 GB · 30 días", 200, 3.5, 30),
        TelcelPreset("asl_200_doble", "ASL $200 Doble", "7.0 GB · 30 días", 200, 7.0, 30),
        TelcelPreset("asl_150", "ASL $150", "2.5 GB · 26 días", 150, 2.5, 26),
        TelcelPreset("asl_100", "ASL $100", "1.5 GB · 15 días", 100, 1.5, 15),
        TelcelPreset("asl_300", "ASL $300", "5.0 GB · 30 días", 300, 5.0, 30),
        TelcelPreset("asl_500", "ASL $500", "8.0 GB · 30 días", 500, 8.0, 30)
    )

    val defaultSocialApps: List<SocialAppOption> = listOf(
        SocialAppOption("whatsapp", "WhatsApp", listOf("com.whatsapp", "com.whatsapp.w4b")),
        SocialAppOption("facebook", "Facebook", listOf("com.facebook.katana", "com.facebook.lite")),
        SocialAppOption("messenger", "Messenger", listOf("com.facebook.orca", "com.facebook.mlite")),
        SocialAppOption("instagram", "Instagram", listOf("com.instagram.android", "com.instagram.lite")),
        SocialAppOption("x", "X (Twitter)", listOf("com.twitter.android", "com.twitter.android.lite")),
        SocialAppOption("snapchat", "Snapchat", listOf("com.snapchat.android"))
    )

    fun presetForAmount(amount: Int, doubleData: Boolean = false): TelcelPreset? {
        val base = when (amount) {
            100 -> presets.first { it.id == "asl_100" }
            150 -> presets.first { it.id == "asl_150" }
            200 -> presets.first { it.id == "asl_200" }
            300 -> presets.first { it.id == "asl_300" }
            500 -> presets.first { it.id == "asl_500" }
            else -> null
        } ?: return null
        return if (doubleData) {
            val doubled = base.totalGb * 2.0
            base.copy(
                totalGb = doubled,
                subtitle = "%.1f GB · %d días".format(java.util.Locale.US, doubled, base.validityDays)
            )
        } else {
            base
        }
    }
}

package com.rolo.telceldatos.data

import android.content.Context
import android.provider.Telephony
import com.rolo.telceldatos.model.BYTES_PER_GB
import com.rolo.telceldatos.model.BYTES_PER_MB
import com.rolo.telceldatos.model.RechargePlan
import com.rolo.telceldatos.model.SmsParseResult
import com.rolo.telceldatos.model.SyncSource
import com.rolo.telceldatos.model.TelcelCatalog
import com.rolo.telceldatos.model.UnlimitedTimeWindow
import java.text.Normalizer
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

object TelcelSmsParser {

    private val knownSenders = setOf(
        "333", "5050", "50500", "264", "2644", "7373", "777",
        "TELCEL", "AMIGO", "MITELCEL", "MI TELCEL"
    )

    private val blockedPromoSenders = setOf("2890", "28900")

    private val dataSizeRegex = Regex(
        """(\d{1,3}(?:,\d{3})+|\d+(?:[.,]\d{1,2})?)\s*(gb|mb|gigas?|megas?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val daysRegex = Regex("""(\d{1,3})\s*dias?\b""", RegexOption.IGNORE_CASE)
    private val dateRegex = Regex("""(\d{1,2})[/-](\d{1,2})[/-](\d{2,4})""")

    // Prioritized activated package amount: "activo el paquete SIN LIMITE 200", "Amigo Sin Limite 150", "SL150"
    private val activatedPackageRegex = Regex(
        """(?:activo\s+el\s+paquete\s+(?:amigo\s+)?sin\s+limite\s+|paquete\s+(?:amigo\s+)?sin\s+limite\s+|sin\s+limite\s+|asl\s*|sl)(\d{2,4})\b""",
        RegexOption.IGNORE_CASE
    )

    // Recharge amount: "Tu recarga de 200.00 de Saldo Amigo" or "recarga de $200"
    private val rechargeAmountRegex = Regex(
        """recarga\s+de\s+\$?(\d{2,4})(?:\.\d{2})?\b""",
        RegexOption.IGNORE_CASE
    )

    private val percentRegex = Regex(
        """(?:consumido|usado|utilizado|alcanzado|llevas)[^0-9]{0,20}(\d{1,3})\s*%""",
        RegexOption.IGNORE_CASE
    )
    private val remainingContextRegex = Regex(
        """(?:te\s+quedan|disponibles?|restantes?|saldo\s+de\s+datos|tienes\s+disponibles?)[^0-9]{0,28}(\d{1,3}(?:,\d{3})+|\d+(?:[.,]\d{1,2})?)\s*(gb|mb|gigas?|megas?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val reverseRemainingRegex = Regex(
        """(\d{1,3}(?:,\d{3})+|\d+(?:[.,]\d{1,2})?)\s*(gb|mb|gigas?|megas?)\s*(?:disponibles?|restantes?|para\s+navegar)\b""",
        RegexOption.IGNORE_CASE
    )
    private val unlimitedTimeHoursRegex = Regex(
        """internet\s+por\s+tiempo\s+con\s+(\d{1,2})\s*(?:hrs?|horas?)\s*ilimitad""",
        RegexOption.IGNORE_CASE
    )

    fun isTelcelSms(sender: String, body: String): Boolean {
        val cleanSender = sender.trim().uppercase(Locale.US)
        if (cleanSender in blockedPromoSenders) return false
        if (knownSenders.any { cleanSender == it || cleanSender.contains("TELCEL") }) {
            return true
        }
        val normBody = normalize(body)
        val hasStrongTelcelMarker = normBody.contains("saldo amigo") ||
            normBody.contains("amigo sin limite") ||
            normBody.contains("paquete sin limite") ||
            normBody.contains("mitelcel")
        return hasStrongTelcelMarker
    }

    private fun isPromoOrNonActionable(norm: String): Boolean {
        return norm.contains("telcel te adelanta") ||
            norm.contains("responde si") ||
            norm.contains("paga en tu sig") ||
            norm.contains("sin datos para navegar?") ||
            norm.contains("por promocion disfruta de") ||
            norm.contains("claro musica") ||
            norm.contains("amazon prime") ||
            norm.contains("hoy expira tu paquete") ||
            norm.contains("al terminar los beneficios") ||
            norm.contains("tu saldo amigo acumulado es") ||
            norm.contains("tus saldos se han agotado: amigo") ||
            norm.contains("sigue navegando") ||
            norm.contains("compra un paquete nuevo") ||
            norm.contains("envia activar al 5050") ||
            norm.contains("compra de su paquete esta en proceso") ||
            norm.contains("con tu compra pagaste un adelanta")
    }

    fun parse(sender: String, body: String, smsTimeMs: Long): SmsParseResult? {
        if (!isTelcelSms(sender, body)) return null
        val norm = normalize(body)
        if (isPromoOrNonActionable(norm)) return null

        // 1. Internet por tiempo activation (e.g. "Se activo tu Paquete Internet por tiempo con 4 hrs ilimitadas")
        if (norm.contains("se activo") && norm.contains("internet por tiempo")) {
            val hours = unlimitedTimeHoursRegex.find(norm)?.groupValues?.get(1)?.toIntOrNull() ?: 1
            return SmsParseResult.UnlimitedTimeActivated(
                startMs = smsTimeMs,
                durationHours = hours.coerceIn(1, 24),
                sender = sender,
                body = body.trim()
            )
        }

        // 2. Internet por tiempo expiration ("Tu Paquete Internet por tiempo ha expirado")
        if (norm.contains("internet por tiempo") && norm.contains("expirado")) {
            return SmsParseResult.UnlimitedTimeExpired(
                endMs = smsTimeMs,
                sender = sender,
                body = body.trim()
            )
        }

        // 3. Data exhausted alert ("Agotaste los datos de tu Paquete Amigo Sin Limite...")
        if (norm.contains("agotaste los datos") || norm.contains("agotaste tus datos")) {
            return SmsParseResult.BalanceDetected(
                remainingBytes = 0L,
                explicitExpiryMs = parseExpiryDate(norm, smsTimeMs),
                smsTimeMs = smsTimeMs,
                sender = sender,
                body = body.trim()
            )
        }

        // 4. Consumption percentage alert (e.g. "has consumido el 80% de los MB...")
        val pctMatch = percentRegex.find(norm)
        if (pctMatch != null && !norm.contains("activaste") && !norm.contains("tu recarga de")) {
            val pct = pctMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100)
            if (pct != null) {
                return SmsParseResult.PercentAlertDetected(
                    consumedPercent = pct,
                    smsTimeMs = smsTimeMs,
                    sender = sender,
                    body = body.trim()
                )
            }
        }

        val explicitExpiry = parseExpiryDate(norm, smsTimeMs)
        val validityDays = daysRegex.find(norm)?.groupValues?.get(1)?.toIntOrNull()

        // 5. Real recharge / package activation SMS
        // Examples:
        // "Tu recarga de 200.00 de Saldo Amigo Folio 914051 activo el paquete SIN LIMITE 200 vig 27/12/2026 a las 23:59 hrs."
        // "Activaste tu Paquete Amigo Sin Limite 200 con 3,500 MB... Vigencia 30 dias."
        if (looksLikeRecharge(norm)) {
            val packageAmount = activatedPackageRegex.find(norm)?.groupValues?.get(1)?.toIntOrNull()
            val rechargeAmount = rechargeAmountRegex.find(norm)?.groupValues?.get(1)?.toIntOrNull()
            val effectiveAmount = packageAmount ?: rechargeAmount
            val preset = effectiveAmount?.let { TelcelCatalog.presetForAmount(it) }

            val allSizes = dataSizeRegex.findAll(norm)
                .mapNotNull { parseBytes(it.groupValues[1], it.groupValues[2]) }
                .filter { it >= 50 * BYTES_PER_MB }
                .toList()
            val detectedBytes = allSizes.maxOrNull()
                ?: preset?.let { (it.totalGb * BYTES_PER_GB).toLong() }

            if (detectedBytes != null && effectiveAmount != null) {
                val finalDays = validityDays ?: preset?.validityDays ?: 30
                val planName = if (norm.contains("sin limite") || preset != null) {
                    "Amigo Sin Límite $$effectiveAmount"
                } else {
                    "Recarga Telcel $$effectiveAmount"
                }
                return SmsParseResult.RechargeDetected(
                    planName = planName,
                    amountMxn = effectiveAmount,
                    totalBytes = detectedBytes,
                    validityDays = finalDays,
                    explicitExpiryMs = explicitExpiry,
                    smsTimeMs = smsTimeMs,
                    sender = sender,
                    body = body.trim()
                )
            }
        }

        // 6. Balance reply SMS with MB/GB remaining
        val remMatch = remainingContextRegex.find(norm) ?: reverseRemainingRegex.find(norm)
        if (remMatch != null) {
            val bytes = parseBytes(remMatch.groupValues[1], remMatch.groupValues[2])
            if (bytes != null) {
                return SmsParseResult.BalanceDetected(
                    remainingBytes = bytes,
                    explicitExpiryMs = explicitExpiry,
                    smsTimeMs = smsTimeMs,
                    sender = sender,
                    body = body.trim()
                )
            }
        }

        if ((sender.trim() == "333" || norm.contains("navegacion libre")) && dataSizeRegex.containsMatchIn(norm)) {
            val bytes = dataSizeRegex.findAll(norm)
                .mapNotNull { parseBytes(it.groupValues[1], it.groupValues[2]) }
                .maxOrNull()
            if (bytes != null) {
                return SmsParseResult.BalanceDetected(
                    remainingBytes = bytes,
                    explicitExpiryMs = explicitExpiry,
                    smsTimeMs = smsTimeMs,
                    sender = sender,
                    body = body.trim()
                )
            }
        }

        return null
    }

    fun applyParseResult(prefs: TelcelPrefs, result: SmsParseResult): Boolean {
        val current = prefs.getActivePlan()
        when (result) {
            is SmsParseResult.RechargeDetected -> {
                val endMs = result.explicitExpiryMs
                    ?: (result.smsTimeMs + TimeUnit.DAYS.toMillis(result.validityDays.toLong()))

                // If SMS had no explicit MB/GB size, respect learned quota or Doble de Gigas promo
                val smsHasExplicitSize = dataSizeRegex.containsMatchIn(normalize(result.body))
                val resolvedTotal = if (smsHasExplicitSize) {
                    result.totalBytes
                } else {
                    prefs.getPreferredBytesForAmount(result.amountMxn)
                        ?: TelcelCatalog.presetForAmount(result.amountMxn, prefs.isDoubleDataEnabled())
                            ?.let { (it.totalGb * BYTES_PER_GB).toLong() }
                        ?: result.totalBytes
                }

                // Preserve active Mi Telcel / manual calibration if re-scanning the SAME recharge cycle
                val isSameCycle = current.startTimeMs == result.smsTimeMs
                val keepAnchor = isSameCycle &&
                    current.anchorRemainingBytes != null &&
                    current.anchorTimestampMs != null &&
                    current.anchorTimestampMs >= result.smsTimeMs &&
                    (current.syncSource == SyncSource.MI_TELCEL || current.syncSource == SyncSource.MANUAL_CALIBRATION)

                val newPlan = RechargePlan(
                    name = result.planName,
                    amountMxn = result.amountMxn,
                    totalBytes = if (keepAnchor) maxOf(current.totalBytes, resolvedTotal) else resolvedTotal,
                    startTimeMs = result.smsTimeMs,
                    endTimeMs = if (keepAnchor) current.endTimeMs else endMs,
                    anchorRemainingBytes = if (keepAnchor) current.anchorRemainingBytes else null,
                    anchorTimestampMs = if (keepAnchor) current.anchorTimestampMs else null,
                    syncSource = if (keepAnchor) current.syncSource else SyncSource.SMS_RECHARGE,
                    lastSmsSnippet = result.body.take(220),
                    lastSmsSender = result.sender,
                    lastSmsTimeMs = result.smsTimeMs
                )
                prefs.savePlan(newPlan)
                val keptWindows = prefs.getUnlimitedWindows().filter { it.endMs > result.smsTimeMs }
                prefs.saveUnlimitedWindows(keptWindows)
                prefs.setLastProcessedSmsTimestamp(maxOf(prefs.getLastProcessedSmsTimestamp(), result.smsTimeMs))
                return true
            }

            is SmsParseResult.BalanceDetected -> {
                val updatedTotal = maxOf(current.totalBytes, result.remainingBytes)
                val updatedPlan = current.copy(
                    totalBytes = updatedTotal,
                    endTimeMs = result.explicitExpiryMs ?: current.endTimeMs,
                    anchorRemainingBytes = result.remainingBytes,
                    anchorTimestampMs = result.smsTimeMs,
                    syncSource = SyncSource.SMS_BALANCE,
                    lastSmsSnippet = result.body.take(220),
                    lastSmsSender = result.sender,
                    lastSmsTimeMs = result.smsTimeMs
                )
                prefs.savePlan(updatedPlan)
                prefs.setLastProcessedSmsTimestamp(maxOf(prefs.getLastProcessedSmsTimestamp(), result.smsTimeMs))
                return true
            }

            is SmsParseResult.PercentAlertDetected -> {
                val remRatio = ((100 - result.consumedPercent).coerceIn(0, 100)) / 100.0
                val estimatedRemaining = (current.totalBytes * remRatio).toLong()
                val updatedPlan = current.copy(
                    anchorRemainingBytes = estimatedRemaining,
                    anchorTimestampMs = result.smsTimeMs,
                    syncSource = SyncSource.SMS_BALANCE,
                    lastSmsSnippet = result.body.take(220),
                    lastSmsSender = result.sender,
                    lastSmsTimeMs = result.smsTimeMs
                )
                prefs.savePlan(updatedPlan)
                prefs.setLastProcessedSmsTimestamp(maxOf(prefs.getLastProcessedSmsTimestamp(), result.smsTimeMs))
                return true
            }

            is SmsParseResult.UnlimitedTimeActivated -> {
                val expectedEnd = result.startMs + TimeUnit.HOURS.toMillis(result.durationHours.toLong())
                prefs.addOrUpdateUnlimitedWindow(UnlimitedTimeWindow(result.startMs, expectedEnd))
                prefs.setLastProcessedSmsTimestamp(maxOf(prefs.getLastProcessedSmsTimestamp(), result.startMs))
                return true
            }

            is SmsParseResult.UnlimitedTimeExpired -> {
                prefs.closeLatestUnlimitedWindow(result.endMs)
                prefs.setLastProcessedSmsTimestamp(maxOf(prefs.getLastProcessedSmsTimestamp(), result.endMs))
                return true
            }
        }
    }

    fun scanInbox(context: Context, prefs: TelcelPrefs, lookbackDays: Long = 45L): SmsParseResult? {
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(lookbackDays)
        val found = mutableListOf<SmsParseResult>()
        val projection = arrayOf(
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE
        )
        try {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(cutoff.toString()),
                "${Telephony.Sms.DATE} ASC"
            )?.use { cursor ->
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                while (cursor.moveToNext()) {
                    val sender = cursor.getString(addrIdx) ?: continue
                    val body = cursor.getString(bodyIdx) ?: continue
                    val date = cursor.getLong(dateIdx)
                    val parsed = parse(sender, body, date)
                    if (parsed != null) {
                        found.add(parsed)
                    }
                }
            }
        } catch (_: SecurityException) {
            return null
        } catch (_: Exception) {
            return null
        }

        if (found.isEmpty()) return null

        val lastRechargeIndex = found.indexOfLast { it is SmsParseResult.RechargeDetected }
        val toApply = if (lastRechargeIndex >= 0) {
            found.subList(lastRechargeIndex, found.size)
        } else {
            found
        }

        // Clear stale windows before replaying current cycle
        if (lastRechargeIndex >= 0) {
            prefs.saveUnlimitedWindows(emptyList())
        }

        var lastPrimary: SmsParseResult? = null
        for (item in toApply) {
            applyParseResult(prefs, item)
            if (item is SmsParseResult.RechargeDetected ||
                item is SmsParseResult.BalanceDetected ||
                item is SmsParseResult.PercentAlertDetected
            ) {
                lastPrimary = item
            }
        }
        return lastPrimary ?: toApply.lastOrNull()
    }

    private fun looksLikeRecharge(norm: String): Boolean {
        return norm.contains("tu recarga de") ||
            norm.contains("gracias por tu recarga") ||
            norm.contains("activo el paquete") ||
            norm.contains("activaste tu paquete") ||
            norm.contains("se activo tu paquete amigo") ||
            norm.contains("se renovo tu paquete")
    }

    private fun parseBytes(rawNum: String, rawUnit: String): Long? {
        val normalizedNum = when {
            Regex("""^\d{1,3}(?:,\d{3})+$""").matches(rawNum) -> rawNum.replace(",", "")
            else -> rawNum.replace(",", ".")
        }
        val value = normalizedNum.toDoubleOrNull() ?: return null
        val unit = rawUnit.lowercase(Locale.US)
        return when {
            unit.startsWith("g") -> (value * BYTES_PER_GB).toLong()
            unit.startsWith("m") -> (value * BYTES_PER_MB).toLong()
            else -> null
        }
    }

    private fun parseExpiryDate(norm: String, refTimeMs: Long): Long? {
        val match = dateRegex.find(norm) ?: return null
        val day = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        var year = match.groupValues[3].toIntOrNull() ?: return null
        if (year < 100) year += 2000
        if (month !in 1..12 || day !in 1..31) return null

        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 0)
        }
        val ts = cal.timeInMillis
        return if (ts > refTimeMs - TimeUnit.DAYS.toMillis(2)) ts else null
    }

    private fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        return decomposed.replace(Regex("""\p{InCombiningDiacriticalMarks}+"""), "")
            .lowercase(Locale.US)
    }
}

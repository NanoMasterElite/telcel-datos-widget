package com.rolo.telceldatos.data

import com.rolo.telceldatos.model.BYTES_PER_GB
import com.rolo.telceldatos.model.BYTES_PER_MB
import java.text.Normalizer
import java.util.Locale

data class MiTelcelReading(
    val totalBytes: Long,
    val remainingBytes: Long,
    val usedBytes: Long?,
    val daysRemaining: Int?,
    val isDetailedPrecision: Boolean
)

object MiTelcelDomParser {

    private val incluidosRegex = Regex(
        """incluidos\s*[:\n\r\t ]+(\d{1,3}(?:,\d{3})+|\d+(?:[.,]\d{1,2})?)\s*(gb|mb)\b""",
        RegexOption.IGNORE_CASE
    )
    private val usadosRegex = Regex(
        """usados\s*[:\n\r\t ]+(\d{1,3}(?:,\d{3})+|\d+(?:[.,]\d{1,2})?)\s*(gb|mb)\b""",
        RegexOption.IGNORE_CASE
    )
    private val teQuedanRegex = Regex(
        """(?:te\s+quedan|disponibles?|restantes?)\s*[:\n\r\t ]+(\d{1,3}(?:,\d{3})+|\d+(?:[.,]\d{1,2})?)\s*(gb|mb)\b""",
        RegexOption.IGNORE_CASE
    )
    private val faltanDiasRegex = Regex(
        """faltan\s+(\d{1,3})\s*dias?""",
        RegexOption.IGNORE_CASE
    )

    fun parse(rawPageText: String): MiTelcelReading? {
        if (rawPageText.isBlank()) return null
        val norm = normalize(rawPageText)

        // Collect all matches; prefer MB or decimal GB over whole-integer GB when details are expanded
        val totalCandidates = incluidosRegex.findAll(norm)
            .mapNotNull { parseCandidate(it.groupValues[1], it.groupValues[2]) }
            .filter { it.bytes >= 100 * BYTES_PER_MB }
            .toList()

        val remainingCandidates = teQuedanRegex.findAll(norm)
            .mapNotNull { parseCandidate(it.groupValues[1], it.groupValues[2]) }
            .toList()

        val usedCandidates = usadosRegex.findAll(norm)
            .mapNotNull { parseCandidate(it.groupValues[1], it.groupValues[2]) }
            .toList()

        val bestTotal = pickBest(totalCandidates)
        val bestRemaining = pickBest(remainingCandidates)
        val bestUsed = pickBest(usedCandidates)
        val days = faltanDiasRegex.find(norm)?.groupValues?.get(1)?.toIntOrNull()

        val finalTotal: Long
        val finalRemaining: Long
        val detailed: Boolean

        when {
            bestTotal != null && bestRemaining != null -> {
                finalTotal = maxOf(bestTotal.bytes, bestRemaining.bytes)
                finalRemaining = bestRemaining.bytes
                detailed = bestRemaining.isDetailed || bestTotal.isDetailed
            }
            bestTotal != null && bestUsed != null -> {
                finalTotal = bestTotal.bytes
                finalRemaining = (bestTotal.bytes - bestUsed.bytes).coerceAtLeast(0L)
                detailed = bestUsed.isDetailed || bestTotal.isDetailed
            }
            else -> return null
        }

        return MiTelcelReading(
            totalBytes = finalTotal,
            remainingBytes = finalRemaining,
            usedBytes = bestUsed?.bytes,
            daysRemaining = days,
            isDetailedPrecision = detailed
        )
    }

    private data class Candidate(val bytes: Long, val isDetailed: Boolean)

    private fun pickBest(list: List<Candidate>): Candidate? {
        if (list.isEmpty()) return null
        // Prefer detailed readings (MB or decimal GB) over rounded integer GB
        return list.firstOrNull { it.isDetailed } ?: list.first()
    }

    private fun parseCandidate(rawNum: String, rawUnit: String): Candidate? {
        val isThousands = Regex("""^\d{1,3}(?:,\d{3})+$""").matches(rawNum)
        val normalizedNum = if (isThousands) rawNum.replace(",", "") else rawNum.replace(",", ".")
        val value = normalizedNum.toDoubleOrNull() ?: return null
        val unit = rawUnit.lowercase(Locale.US)
        val bytes = when (unit) {
            "gb" -> (value * BYTES_PER_GB).toLong()
            "mb" -> (value * BYTES_PER_MB).toLong()
            else -> return null
        }
        val isDetailed = unit == "mb" || normalizedNum.contains(".")
        return Candidate(bytes, isDetailed)
    }

    private fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        return decomposed.replace(Regex("""\p{InCombiningDiacriticalMarks}+"""), "")
            .lowercase(Locale.US)
    }
}

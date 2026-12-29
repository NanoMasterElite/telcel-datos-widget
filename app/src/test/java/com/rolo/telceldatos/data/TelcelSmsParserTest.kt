package com.rolo.telceldatos.data

import com.rolo.telceldatos.model.BYTES_PER_GB
import com.rolo.telceldatos.model.BYTES_PER_MB
import com.rolo.telceldatos.model.SmsParseResult
import com.rolo.telceldatos.model.TelcelCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelcelSmsParserTest {

    @Test
    fun parsesRealTelcelSaldoAmigo200FolioSms() {
        val body = "Tu recarga de 200.00 de Saldo Amigo Folio 123456 activo el paquete SIN LIMITE 200 vig 27/12/2026 a las 23:59 hrs. Mas Info *133# o mitelcel.com"
        val res = TelcelSmsParser.parse("Telcel", body, 1_795_791_446_000L)
        assertTrue(res is SmsParseResult.RechargeDetected)
        val r = res as SmsParseResult.RechargeDetected
        assertEquals(200, r.amountMxn)
        assertEquals((3.5 * BYTES_PER_GB).toLong(), r.totalBytes)
        assertNotNull(r.explicitExpiryMs)
    }

    @Test
    fun supportsDoubleDataPresetScaling() {
        val base = TelcelCatalog.presetForAmount(200, doubleData = false)
        val doubled = TelcelCatalog.presetForAmount(200, doubleData = true)
        assertNotNull(base)
        assertNotNull(doubled)
        assertEquals(3.5, base!!.totalGb, 0.001)
        assertEquals(7.0, doubled!!.totalGb, 0.001)
    }

    @Test
    fun parsesMiTelcelDomSummaryAndDetailedText() {
        val summary = """
            Mi consumo actual
            Amigo Sin Límite 200
            Mostrar detalles
            Incluidos
            7GB
            Usados
            3GB
            Te quedan
            4GB
            Faltan 12 días para que venza tu paquete
        """.trimIndent()
        val s = MiTelcelDomParser.parse(summary)
        assertNotNull(s)
        assertEquals(7L * BYTES_PER_GB, s!!.totalBytes)
        assertEquals(4L * BYTES_PER_GB, s.remainingBytes)
        assertEquals(12, s.daysRemaining)

        val detailed = """
            Incluidos 7GB
            Te quedan 4GB
            Detalle: Incluidos 7,000 MB, Disponibles 4,125 MB
            Faltan 12 días
        """.trimIndent()
        val d = MiTelcelDomParser.parse(detailed)
        assertNotNull(d)
        assertTrue(d!!.isDetailedPrecision)
        assertEquals(4_125L * BYTES_PER_MB, d.remainingBytes)
    }

    @Test
    fun prioritizesActivatedPackageOverRechargeAmountWhenAdelantaDeducted() {
        val body = "Tu recarga de 200.00 de Saldo Amigo Folio 654321 activo el paquete SIN LIMITE 150 vig 29/10/2026 a las 23:59 hrs. Mas Info *133# o mitelcel.com"
        val res = TelcelSmsParser.parse("Telcel", body, 1_791_128_289_000L)
        assertTrue(res is SmsParseResult.RechargeDetected)
        val r = res as SmsParseResult.RechargeDetected
        assertEquals(150, r.amountMxn)
        assertEquals((2.5 * BYTES_PER_GB).toLong(), r.totalBytes)
    }

    @Test
    fun rejectsAdelantaPromoSpamSmsFrom2890() {
        val body = "¿Sin datos para navegar? Telcel te ADELANTA 220MB Nav+ 300MB Redes+ WA ILIMx3DIAS. Paga en tu sig recarga \$33. Responde SI o visita telcel.com/0/DYU"
        val res = TelcelSmsParser.parse("2890", body, 1_795_651_290_000L)
        assertNull(res)
    }

    @Test
    fun rejectsClaroMusicaAndAirtimeZeroAndExpiryReminders() {
        assertNull(
            TelcelSmsParser.parse(
                "Telcel",
                "Por promocion disfruta de 500 MB para Claro Musica durante la vigencia de tu paquete",
                1_795_791_451_000L
            )
        )
        assertNull(
            TelcelSmsParser.parse(
                "Telcel",
                "Tus saldos se han agotado: Amigo \$0.",
                1_797_342_688_000L
            )
        )
        assertNull(
            TelcelSmsParser.parse(
                "Telcel",
                "Hoy expira tu Paquete Amigo Sin Limite 200 a las 23:59 hrs. Compra uno nuevo",
                1_790_867_789_000L
            )
        )
    }

    @Test
    fun parsesInternetPorTiempoActivationAndExpiration() {
        val act = TelcelSmsParser.parse(
            "Telcel",
            "Se activo tu Paquete Internet por tiempo con 4 hrs ilimitadas, navega cuanto quieras a partir de ahora.",
            1_796_250_316_000L
        )
        assertTrue(act is SmsParseResult.UnlimitedTimeActivated)
        assertEquals(4, (act as SmsParseResult.UnlimitedTimeActivated).durationHours)

        val exp = TelcelSmsParser.parse(
            "Telcel",
            "Tu Paquete Internet por tiempo ha expirado. Activa otro paquete marcando al *133#",
            1_796_265_175_000L
        )
        assertTrue(exp is SmsParseResult.UnlimitedTimeExpired)
    }

    @Test
    fun parsesDataExhaustedSmsAsZeroRemaining() {
        val body = "Agotaste los datos de tu Paquete Amigo Sin Limite. Tienes Min y SMS ilimitados. Vigencia 30/11/2026 23:59 hrs."
        val res = TelcelSmsParser.parse("Telcel", body, 1_795_653_491_000L)
        assertTrue(res is SmsParseResult.BalanceDetected)
        assertEquals(0L, (res as SmsParseResult.BalanceDetected).remainingBytes)
    }

    @Test
    fun parsesAmigoSinLimite200WithExplicitMbAndBalanceAndPercentAlert() {
        val act = TelcelSmsParser.parse(
            "5050",
            "Activaste tu Paquete Amigo Sin Limite 200 con 3,500 MB para navegar. Vigencia 30 dias.",
            1_700_000_000_000L
        )
        assertTrue(act is SmsParseResult.RechargeDetected)
        assertEquals(3_500L * BYTES_PER_MB, (act as SmsParseResult.RechargeDetected).totalBytes)

        val bal = TelcelSmsParser.parse(
            "333",
            "Saldo Amigo: \$0.00. Paquete Amigo Sin Limite 200: te quedan 1.85 GB disponibles, vence el 14/01/2027.",
            1_700_000_000_000L
        )
        assertTrue(bal is SmsParseResult.BalanceDetected)
        assertEquals((1.85 * BYTES_PER_GB).toLong(), (bal as SmsParseResult.BalanceDetected).remainingBytes)

        val pct = TelcelSmsParser.parse(
            "Telcel",
            "Telcel te informa que has consumido el 80% de los MB de tu Paquete Amigo Sin Limite.",
            1_700_000_000_000L
        )
        assertTrue(pct is SmsParseResult.PercentAlertDetected)
        assertEquals(80, (pct as SmsParseResult.PercentAlertDetected).consumedPercent)
    }

    @Test
    fun parsesSharedTextForRechargeBalanceAndRejectsSpam() {
        val recharge = TelcelSmsParser.parseSharedText(
            "  Tu recarga de 200.00 de Saldo Amigo Folio 112233 activo el paquete SIN LIMITE 200 vig 27/12/2026 a las 23:59 hrs.  ",
            1_795_791_446_000L
        )
        assertTrue(recharge is SmsParseResult.RechargeDetected)
        assertEquals(200, (recharge as SmsParseResult.RechargeDetected).amountMxn)

        val balance = TelcelSmsParser.parseSharedText(
            "Paquete Amigo Sin Limite 200: te quedan 2.10 GB disponibles, vence el 14/01/2027.",
            1_700_000_000_000L
        )
        assertTrue(balance is SmsParseResult.BalanceDetected)
        assertEquals((2.10 * BYTES_PER_GB).toLong(), (balance as SmsParseResult.BalanceDetected).remainingBytes)

        assertNull(TelcelSmsParser.parseSharedText("   "))
        assertNull(
            TelcelSmsParser.parseSharedText(
                "¿Sin datos para navegar? Telcel te ADELANTA 220MB Nav+ 300MB Redes+. Responde SI",
                1_795_651_290_000L
            )
        )
    }
}

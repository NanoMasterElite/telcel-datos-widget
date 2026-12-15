package com.rolo.telceldatos.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.rolo.telceldatos.data.DataUsageRepository
import com.rolo.telceldatos.data.MiTelcelDomParser
import com.rolo.telceldatos.data.MiTelcelReading
import com.rolo.telceldatos.data.TelcelPrefs
import com.rolo.telceldatos.databinding.ActivityMiTelcelSyncBinding
import com.rolo.telceldatos.widget.TelcelWidgetProvider
import org.json.JSONTokener

class MiTelcelSyncActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMiTelcelSyncBinding
    private lateinit var prefs: TelcelPrefs
    private val handler = Handler(Looper.getMainLooper())
    private var latestReading: MiTelcelReading? = null
    private var polling = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!polling || isFinishing) return
            inspectPageDom()
            handler.postDelayed(this, 1800L)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMiTelcelSyncBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = TelcelPrefs(this)

        binding.btnCloseSync.setOnClickListener { finish() }
        binding.btnReloadWeb.setOnClickListener { binding.webViewMiTelcel.reload() }
        binding.btnApplySync.setOnClickListener { applyDetectedReading() }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(binding.webViewMiTelcel, true)

        binding.webViewMiTelcel.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
        }

        binding.webViewMiTelcel.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.webProgress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }

        binding.webViewMiTelcel.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                binding.tvSyncStatus.text = "Inicia sesión o abre Mi consumo actual"
                inspectPageDom()
            }
        }

        binding.webViewMiTelcel.loadUrl("https://www.mitelcel.com/")
    }

    override fun onResume() {
        super.onResume()
        polling = true
        handler.postDelayed(pollRunnable, 1500L)
    }

    override fun onPause() {
        super.onPause()
        polling = false
        handler.removeCallbacks(pollRunnable)
        CookieManager.getInstance().flush()
    }

    private fun inspectPageDom() {
        binding.webViewMiTelcel.evaluateJavascript(
            "(function(){ return document.body ? document.body.innerText : ''; })();"
        ) { rawJson ->
            if (rawJson.isNullOrBlank() || rawJson == "null") return@evaluateJavascript
            val plainText = runCatching {
                JSONTokener(rawJson).nextValue()?.toString()
            }.getOrNull() ?: return@evaluateJavascript

            val reading = MiTelcelDomParser.parse(plainText) ?: return@evaluateJavascript
            val current = latestReading
            // Never downgrade from a detailed MB reading to a rounded integer GB reading
            if (current != null && current.isDetailedPrecision && !reading.isDetailedPrecision) {
                return@evaluateJavascript
            }
            latestReading = reading
            showDetectedBanner(reading)
        }
    }

    private fun showDetectedBanner(reading: MiTelcelReading) {
        binding.bannerDetected.visibility = View.VISIBLE
        val remStr = DataUsageRepository.formatBytes(reading.remainingBytes)
        val totStr = DataUsageRepository.formatBytes(reading.totalBytes)
        val daysSuffix = reading.daysRemaining?.let { " · $it días" } ?: ""
        binding.tvDetectedSummary.text = "Detectado: $remStr de $totStr$daysSuffix"
        binding.tvDetectedHint.text = if (reading.isDetailedPrecision) {
            "Precisión exacta en MB detectada · listo para aplicar"
        } else {
            "Toca 'Mostrar detalles' si quieres precisión en MB o pulsa Aplicar"
        }
        binding.tvSyncStatus.text = "Consumo detectado de Mi Telcel"
    }

    private fun applyDetectedReading() {
        val reading = latestReading ?: return
        prefs.applyMiTelcelSync(
            totalBytes = reading.totalBytes,
            remainingBytes = reading.remainingBytes,
            daysRemaining = reading.daysRemaining
        )
        TelcelWidgetProvider.updateAllWidgets(this)
        Toast.makeText(
            this,
            "Sincronizado con Mi Telcel: ${DataUsageRepository.formatBytes(reading.remainingBytes)} de ${DataUsageRepository.formatBytes(reading.totalBytes)}",
            Toast.LENGTH_LONG
        ).show()
        finish()
    }
}

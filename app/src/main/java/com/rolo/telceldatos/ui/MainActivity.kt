package com.rolo.telceldatos.ui

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.rolo.telceldatos.R
import com.rolo.telceldatos.data.DataUsageRepository
import com.rolo.telceldatos.data.TelcelPrefs
import com.rolo.telceldatos.data.TelcelSmsParser
import com.rolo.telceldatos.databinding.ActivityMainBinding
import com.rolo.telceldatos.databinding.SheetSettingsBinding
import com.rolo.telceldatos.model.BYTES_PER_GB
import com.rolo.telceldatos.model.RechargePlan
import com.rolo.telceldatos.model.SmsParseResult
import com.rolo.telceldatos.model.SyncSource
import com.rolo.telceldatos.model.TelcelCatalog
import com.rolo.telceldatos.model.UsageSnapshot
import com.rolo.telceldatos.widget.TelcelWidgetProvider
import com.rolo.telceldatos.worker.WidgetSyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: TelcelPrefs
    private lateinit var repository: DataUsageRepository

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.READ_SMS] == true
        if (granted) {
            scanTelcelSms(showToast = true)
        } else {
            Toast.makeText(
                this,
                "Puedes usar el widget en modo manual o activar SMS después",
                Toast.LENGTH_SHORT
            ).show()
        }
        refreshUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = TelcelPrefs(this)
        repository = DataUsageRepository(this)
        WidgetSyncWorker.schedule(this)

        setupActions()

        if (repository.hasSmsPermission()) {
            val active = prefs.getActivePlan()
            val shouldAutoScan = active.lastSmsTimeMs == null ||
                active.lastSmsSender == "2890" ||
                active.syncSource == SyncSource.SMS_RECHARGE
            if (shouldAutoScan) {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        TelcelSmsParser.scanInbox(this@MainActivity, prefs, lookbackDays = 45L)
                    }
                    refreshUi()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun setupActions() {
        binding.btnGrantUsage.setOnClickListener {
            try {
                startActivity(
                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                )
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        }

        binding.btnSyncMiTelcel.setOnClickListener {
            startActivity(Intent(this, MiTelcelSyncActivity::class.java))
        }

        binding.btnCalibrate.setOnClickListener {
            showCalibrationDialog()
        }

        binding.btnSettings.setOnClickListener {
            showSettingsBottomSheet()
        }

        binding.btnRefreshTop.setOnClickListener {
            lifecycleScope.launch {
                val snapshot = withContext(Dispatchers.IO) {
                    if (repository.hasSmsPermission()) {
                        TelcelSmsParser.scanInbox(this@MainActivity, prefs, lookbackDays = 45L)
                    }
                    repository.getUsageSnapshot()
                }
                bindSnapshot(snapshot)
                Toast.makeText(this@MainActivity, "Consumo actualizado", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshUi() {
        lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                repository.getUsageSnapshot()
            }
            bindSnapshot(snapshot)
        }
    }

    private fun bindSnapshot(snapshot: UsageSnapshot) {
        bindPermissionsCard(snapshot)
        bindHeroCard(snapshot)
        bindTopApps(snapshot)
        TelcelWidgetProvider.updateAllWidgets(this, snapshot)
    }

    private fun bindPermissionsCard(s: UsageSnapshot) {
        binding.cardPermissions.visibility = if (s.hasUsagePermission) View.GONE else View.VISIBLE
    }

    private fun bindHeroCard(s: UsageSnapshot) {
        binding.tvHeroPlan.text = s.plan.name
        binding.tvHeroSource.text = s.plan.syncSource.label
        binding.tvHeroRemaining.text = DataUsageRepository.formatBytes(s.remainingBytes)
        val approxPrefix = if (s.isAnchorApproximate) "~" else ""
        binding.tvHeroUsedTotal.text =
            "${approxPrefix}Usados ${DataUsageRepository.formatBytes(s.countableUsedBytes)} de ${DataUsageRepository.formatBytes(s.totalBytes)} · ${s.remainingPercent}%"

        binding.progressHero.progress = s.remainingPercent
        val indicatorColor = when {
            s.remainingPercent <= 15 || s.isExpired || s.daysRemaining <= 3 -> R.color.status_red
            s.remainingPercent <= 35 -> R.color.status_amber
            else -> R.color.telcel_cyan
        }
        binding.progressHero.setIndicatorColor(ContextCompat.getColor(this, indicatorColor))

        binding.tvHeroToday.text = DataUsageRepository.formatBytes(s.todayCountableBytes)

        binding.tvHeroDaily.text = when {
            s.isUnlimitedTimeActiveNow -> "Ilimitado"
            s.isExpired -> "Vencido"
            else -> "${DataUsageRepository.formatBytes(s.dailyAllowanceBytes)}/d"
        }

        val dateFmt = SimpleDateFormat("dd MMM", Locale("es", "MX"))
        val expiryDateStr = dateFmt.format(Date(s.plan.endTimeMs))
        binding.tvHeroDays.text = when {
            s.isExpired -> "Vencido"
            s.daysRemaining == 0 -> "${s.hoursRemaining.coerceAtLeast(1)}h · $expiryDateStr"
            s.daysRemaining == 1 -> "1 día · $expiryDateStr"
            else -> "${s.daysRemaining}d · $expiryDateStr"
        }
    }

    private fun bindTopApps(s: UsageSnapshot) {
        val socialLine = if (s.excludeUnlimitedEnabled) {
            "Redes ilimitadas excluidas: ${DataUsageRepository.formatBytes(s.unlimitedSocialBytes)}"
        } else {
            "Contando todas las apps (incluye redes sociales)"
        }
        binding.tvTopAppsSubtitle.text = if (s.unlimitedWindowCount > 0) {
            "$socialLine · Tiempo ilim.: ${DataUsageRepository.formatBytes(s.unlimitedTimeBytes)}"
        } else {
            socialLine
        }

        binding.containerTopApps.removeAllViews()
        if (!s.hasUsagePermission) {
            val tv = TextView(this).apply {
                text = "Activa \"Acceso a datos de uso\" para ver el desglose por app."
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 13f
            }
            binding.containerTopApps.addView(tv)
            return
        }
        if (s.topApps.isEmpty()) {
            val tv = TextView(this).apply {
                text = "Sin consumo móvil registrado desde el inicio del ciclo."
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 13f
            }
            binding.containerTopApps.addView(tv)
            return
        }

        val inflater = LayoutInflater.from(this)
        for (item in s.topApps) {
            val row = inflater.inflate(R.layout.item_app_usage, binding.containerTopApps, false)
            row.findViewById<TextView>(R.id.tvAppName).text = item.label
            row.findViewById<TextView>(R.id.tvAppBytes).text = DataUsageRepository.formatBytes(item.bytes)
            val badge = row.findViewById<TextView>(R.id.tvAppUnlimitedBadge)
            badge.visibility = if (item.isExcludedSocial) View.VISIBLE else View.GONE
            binding.containerTopApps.addView(row)
        }
    }

    private fun showSettingsBottomSheet() {
        val dialog = BottomSheetDialog(this)
        val sheet = SheetSettingsBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)

        // Quick tools
        sheet.btnPinWidget.setOnClickListener {
            dialog.dismiss()
            requestPinWidget()
        }

        sheet.btnScanSms.text = if (repository.hasSmsPermission()) "Escanear SMS" else "Activar SMS"
        sheet.btnScanSms.setOnClickListener {
            dialog.dismiss()
            if (!repository.hasSmsPermission()) {
                smsPermissionLauncher.launch(
                    arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
                )
            } else {
                scanTelcelSms(showToast = true)
            }
        }

        sheet.btnQuery333.setOnClickListener {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:*133%23"))
            try {
                startActivity(dialIntent)
            } catch (_: Exception) {
                Toast.makeText(this, "No se pudo abrir el marcador para *133#", Toast.LENGTH_SHORT).show()
            }
        }

        sheet.btnCustomPlan.setOnClickListener {
            dialog.dismiss()
            showCustomPlanDialog()
        }

        // Double Data switch
        sheet.switchDoubleData.isChecked = prefs.isDoubleDataEnabled()
        sheet.switchDoubleData.setOnCheckedChangeListener { _, isChecked ->
            prefs.setDoubleDataEnabled(isChecked)
            val current = prefs.getActivePlan()
            val preset = TelcelCatalog.presetForAmount(current.amountMxn, doubleData = isChecked)
            if (preset != null) {
                val newTotal = (preset.totalGb * BYTES_PER_GB).toLong()
                prefs.setPreferredBytesForAmount(current.amountMxn, newTotal)
                if (current.syncSource == SyncSource.SMS_RECHARGE || current.syncSource == SyncSource.MANUAL_PLAN) {
                    prefs.savePlan(current.copy(totalBytes = newTotal))
                }
            }
            refreshUi()
            Toast.makeText(
                this,
                if (isChecked) "Doble de Gigas (2×) activado" else "Doble de Gigas desactivado (cuota base)",
                Toast.LENGTH_SHORT
            ).show()
        }

        // Preset chips
        sheet.chipGroupPresets.removeAllViews()
        for (preset in TelcelCatalog.presets) {
            val chip = Chip(this).apply {
                text = "${preset.title} (${preset.subtitle})"
                isCheckable = false
                setChipBackgroundColorResource(R.color.chip_surface)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setChipStrokeColorResource(R.color.card_stroke)
                chipStrokeWidth = resources.displayMetrics.density * 1f
                setOnClickListener {
                    prefs.applyPreset(preset)
                    refreshUi()
                    Toast.makeText(
                        context,
                        "Recarga registrada: ${preset.title} (${preset.subtitle})",
                        Toast.LENGTH_SHORT
                    ).show()
                    dialog.dismiss()
                }
            }
            sheet.chipGroupPresets.addView(chip)
        }

        // Social exclusion controls
        sheet.switchExcludeSocial.isChecked = prefs.isExcludeUnlimitedSocialEnabled()
        sheet.chipGroupSocial.visibility =
            if (prefs.isExcludeUnlimitedSocialEnabled()) View.VISIBLE else View.GONE
        sheet.switchExcludeSocial.setOnCheckedChangeListener { _, isChecked ->
            prefs.setExcludeUnlimitedSocialEnabled(isChecked)
            sheet.chipGroupSocial.visibility = if (isChecked) View.VISIBLE else View.GONE
            refreshUi()
        }

        val enabledIds = prefs.getEnabledSocialIds().toMutableSet()
        sheet.chipGroupSocial.removeAllViews()
        for (option in TelcelCatalog.defaultSocialApps) {
            val chip = Chip(this).apply {
                text = option.displayName
                isCheckable = true
                isChecked = option.id in enabledIds
                setChipBackgroundColorResource(R.color.chip_selector_bg)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setOnCheckedChangeListener { _, checked ->
                    val current = prefs.getEnabledSocialIds().toMutableSet()
                    if (checked) current.add(option.id) else current.remove(option.id)
                    prefs.setEnabledSocialIds(current)
                    refreshUi()
                }
            }
            sheet.chipGroupSocial.addView(chip)
        }

        // Calibration factor display & reset
        fun updateCalibrationLabel() {
            val factor = prefs.getCalibrationFactor()
            sheet.tvCalibrationInfo.text = String.format(Locale.US, "Ajuste automático: %.2f×", factor)
            sheet.btnResetCalibration.isEnabled = kotlin.math.abs(factor - 1.0f) >= 0.005f
        }
        updateCalibrationLabel()
        sheet.btnResetCalibration.setOnClickListener {
            prefs.resetCalibrationFactor()
            updateCalibrationLabel()
            refreshUi()
            Toast.makeText(this, "Ajuste automático restablecido a 1.00×", Toast.LENGTH_SHORT).show()
        }

        // Last Telcel SMS diagnostics
        val plan = prefs.getActivePlan()
        val snippet = plan.lastSmsSnippet
        if (snippet.isNullOrBlank()) {
            sheet.sectionLastSms.visibility = View.GONE
        } else {
            sheet.sectionLastSms.visibility = View.VISIBLE
            val timeFmt = SimpleDateFormat("dd MMM HH:mm", Locale("es", "MX"))
            val ts = plan.lastSmsTimeMs?.let { timeFmt.format(Date(it)) } ?: ""
            sheet.tvLastSmsMeta.text = "De ${plan.lastSmsSender ?: "Telcel"} · $ts"
            sheet.tvLastSmsBody.text = snippet
        }

        dialog.show()
    }

    private fun scanTelcelSms(showToast: Boolean) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                TelcelSmsParser.scanInbox(this@MainActivity, prefs, lookbackDays = 45L)
            }
            refreshUi()
            if (showToast) {
                val msg = when (result) {
                    is SmsParseResult.RechargeDetected ->
                        "Recarga detectada: ${result.planName} (${DataUsageRepository.formatBytes(result.totalBytes)})"
                    is SmsParseResult.BalanceDetected ->
                        "Saldo SMS calibrado: ${DataUsageRepository.formatBytes(result.remainingBytes)} disponibles"
                    is SmsParseResult.PercentAlertDetected ->
                        "Alerta SMS detectada: ${result.consumedPercent}% consumido"
                    is SmsParseResult.UnlimitedTimeActivated ->
                        "Internet por tiempo detectado (${result.durationHours}h ilimitadas excluidas)"
                    is SmsParseResult.UnlimitedTimeExpired ->
                        "Fin de Internet por tiempo registrado"
                    null -> "No se encontraron SMS recientes de Telcel (45 días)"
                }
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showCalibrationDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 32, 56, 8)
        }
        val etGb = EditText(this).apply {
            hint = "GB disponibles actuales (ej. 2.40)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val etDays = EditText(this).apply {
            hint = "Días restantes (opcional, ej. 18)"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        container.addView(etGb)
        container.addView(etDays)

        MaterialAlertDialogBuilder(this)
            .setTitle("Calibrar saldo actual")
            .setMessage("Ingresa los GB que te muestra Mi Telcel o *133#; a partir de este instante el widget descontará automáticamente.")
            .setView(container)
            .setPositiveButton("Guardar") { _, _ ->
                val gb = etGb.text.toString().replace(",", ".").toDoubleOrNull()
                if (gb == null || gb < 0.0) {
                    Toast.makeText(this, "Ingresa un número válido de GB", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val days = etDays.text.toString().toIntOrNull()
                val newExpiry = days?.takeIf { it > 0 }?.let {
                    System.currentTimeMillis() + TimeUnit.DAYS.toMillis(it.toLong())
                }
                lifecycleScope.launch {
                    val snapshot = withContext(Dispatchers.IO) {
                        repository.recordManualCalibration((gb * BYTES_PER_GB).toLong(), newExpiry)
                        repository.getUsageSnapshot()
                    }
                    bindSnapshot(snapshot)
                    Toast.makeText(
                        this@MainActivity,
                        "Saldo calibrado a %.2f GB".format(Locale.US, gb),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showCustomPlanDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 32, 56, 8)
        }
        val etAmount = EditText(this).apply {
            hint = "Monto recarga MXN (ej. 200)"
            setText("200")
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val etGb = EditText(this).apply {
            hint = "Total de GB incluidos (ej. 3.5 o 6)"
            setText("3.5")
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val etDays = EditText(this).apply {
            hint = "Vigencia en días (ej. 30)"
            setText("30")
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        container.addView(etAmount)
        container.addView(etGb)
        container.addView(etDays)

        MaterialAlertDialogBuilder(this)
            .setTitle("Recarga personalizada")
            .setView(container)
            .setPositiveButton("Iniciar ciclo") { _, _ ->
                val amount = etAmount.text.toString().toIntOrNull() ?: 200
                val gb = etGb.text.toString().replace(",", ".").toDoubleOrNull()
                val days = etDays.text.toString().toIntOrNull()
                if (gb == null || gb <= 0.0 || days == null || days <= 0) {
                    Toast.makeText(this, "Revisa GB y días de vigencia", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val now = System.currentTimeMillis()
                val current = prefs.getActivePlan()
                prefs.savePlan(
                    RechargePlan(
                        name = "Amigo Sin Límite $$amount",
                        amountMxn = amount,
                        totalBytes = (gb * BYTES_PER_GB).toLong(),
                        startTimeMs = now,
                        endTimeMs = now + TimeUnit.DAYS.toMillis(days.toLong()),
                        anchorRemainingBytes = null,
                        anchorTimestampMs = null,
                        syncSource = SyncSource.MANUAL_PLAN,
                        lastSmsSnippet = current.lastSmsSnippet,
                        lastSmsSender = current.lastSmsSender,
                        lastSmsTimeMs = current.lastSmsTimeMs
                    )
                )
                refreshUi()
                Toast.makeText(this, "Nuevo ciclo iniciado", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun requestPinWidget() {
        val manager = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, TelcelWidgetProvider::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.isRequestPinAppWidgetSupported) {
            manager.requestPinAppWidget(provider, null, null)
        } else {
            Toast.makeText(
                this,
                "Mantén presionada tu pantalla de inicio → Widgets → Telcel Datos",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}

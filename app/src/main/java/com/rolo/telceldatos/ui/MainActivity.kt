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
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.rolo.telceldatos.R
import com.rolo.telceldatos.data.DataUsageRepository
import com.rolo.telceldatos.data.TelcelPrefs
import com.rolo.telceldatos.data.TelcelSmsParser
import com.rolo.telceldatos.databinding.ActivityMainBinding
import com.rolo.telceldatos.model.BYTES_PER_GB
import com.rolo.telceldatos.model.RechargePlan
import com.rolo.telceldatos.model.SmsParseResult
import com.rolo.telceldatos.model.SyncSource
import com.rolo.telceldatos.model.TelcelCatalog
import com.rolo.telceldatos.model.UsageSnapshot
import com.rolo.telceldatos.widget.TelcelWidgetProvider
import com.rolo.telceldatos.worker.WidgetSyncWorker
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

        setupPresetChips()
        setupDoubleDataSwitch()
        setupSocialControls()
        setupActions()

        if (repository.hasSmsPermission()) {
            val active = prefs.getActivePlan()
            val shouldAutoScan = active.lastSmsTimeMs == null ||
                active.lastSmsSender == "2890" ||
                active.syncSource == SyncSource.SMS_RECHARGE
            if (shouldAutoScan) {
                TelcelSmsParser.scanInbox(this, prefs, lookbackDays = 45L)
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

        binding.btnGrantSms.setOnClickListener {
            smsPermissionLauncher.launch(
                arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
            )
        }

        binding.btnSyncMiTelcel.setOnClickListener {
            startActivity(Intent(this, MiTelcelSyncActivity::class.java))
        }

        binding.btnQuery333.setOnClickListener {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:*133%23"))
            try {
                startActivity(dialIntent)
            } catch (_: Exception) {
                Toast.makeText(this, "No se pudo abrir el marcador para *133#", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnScanSms.setOnClickListener {
            if (!repository.hasSmsPermission()) {
                smsPermissionLauncher.launch(
                    arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
                )
            } else {
                scanTelcelSms(showToast = true)
            }
        }

        binding.btnCalibrate.setOnClickListener {
            showCalibrationDialog()
        }

        binding.btnPinWidget.setOnClickListener {
            requestPinWidget()
        }

        binding.btnCustomPlan.setOnClickListener {
            showCustomPlanDialog()
        }

        binding.btnRefreshTop.setOnClickListener {
            if (repository.hasSmsPermission()) {
                TelcelSmsParser.scanInbox(this, prefs, lookbackDays = 45L)
            }
            refreshUi()
            Toast.makeText(this, "Consumo actualizado", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupPresetChips() {
        binding.chipGroupPresets.removeAllViews()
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
                }
            }
            binding.chipGroupPresets.addView(chip)
        }
    }

    private fun setupDoubleDataSwitch() {
        binding.switchDoubleData.isChecked = prefs.isDoubleDataEnabled()
        binding.switchDoubleData.setOnCheckedChangeListener { _, isChecked ->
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
    }

    private fun setupSocialControls() {
        binding.switchExcludeSocial.isChecked = prefs.isExcludeUnlimitedSocialEnabled()
        binding.switchExcludeSocial.setOnCheckedChangeListener { _, isChecked ->
            prefs.setExcludeUnlimitedSocialEnabled(isChecked)
            binding.chipGroupSocial.visibility = if (isChecked) View.VISIBLE else View.GONE
            refreshUi()
        }

        binding.chipGroupSocial.visibility =
            if (prefs.isExcludeUnlimitedSocialEnabled()) View.VISIBLE else View.GONE

        val enabledIds = prefs.getEnabledSocialIds().toMutableSet()
        binding.chipGroupSocial.removeAllViews()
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
            binding.chipGroupSocial.addView(chip)
        }
    }

    private fun scanTelcelSms(showToast: Boolean) {
        val result = TelcelSmsParser.scanInbox(this, prefs, lookbackDays = 45L)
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
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshUi() {
        val snapshot = repository.getUsageSnapshot()
        bindPermissionsCard(snapshot)
        bindHeroCard(snapshot)
        bindTopApps(snapshot)
        bindLastSms(snapshot)
        TelcelWidgetProvider.updateAllWidgets(this)
    }

    private fun bindPermissionsCard(s: UsageSnapshot) {
        val needsUsage = !s.hasUsagePermission
        val needsSms = !s.hasSmsPermission

        binding.cardPermissions.visibility = if (needsUsage || needsSms) View.VISIBLE else View.GONE
        binding.btnGrantUsage.visibility = if (needsUsage) View.VISIBLE else View.GONE
        binding.btnGrantSms.visibility = if (needsSms) View.VISIBLE else View.GONE

        binding.tvPermissionsHint.text = when {
            needsUsage && needsSms ->
                "Activa ambos permisos para medir tu consumo real y detectar tus SMS de Telcel automáticamente."
            needsUsage ->
                "Falta activar \"Acceso a datos de uso\" para contar tus MB/GB reales de datos móviles."
            else ->
                "Opcional: activa permiso de SMS para detectar tus recargas y alertas de Telcel automáticamente."
        }
    }

    private fun bindHeroCard(s: UsageSnapshot) {
        binding.tvHeroPlan.text = s.plan.name
        binding.tvHeroSource.text = s.plan.syncSource.label
        binding.tvHeroRemaining.text = DataUsageRepository.formatBytes(s.remainingBytes)
        binding.tvHeroUsedTotal.text =
            "Usados ${DataUsageRepository.formatBytes(s.countableUsedBytes)} de ${DataUsageRepository.formatBytes(s.totalBytes)}"

        binding.progressHero.progress = s.remainingPercent
        val indicatorColor = when {
            s.remainingPercent <= 15 || s.isExpired || s.daysRemaining <= 3 -> R.color.status_red
            s.remainingPercent <= 35 -> R.color.status_amber
            else -> R.color.telcel_cyan
        }
        binding.progressHero.setIndicatorColor(ContextCompat.getColor(this, indicatorColor))

        val dateFmt = SimpleDateFormat("dd MMM", Locale("es", "MX"))
        val expiryDateStr = dateFmt.format(Date(s.plan.endTimeMs))
        binding.tvHeroDays.text = when {
            s.isExpired -> "Vencido ($expiryDateStr)"
            s.daysRemaining == 0 -> "Hoy vence (${s.hoursRemaining.coerceAtLeast(1)}h) · $expiryDateStr"
            s.daysRemaining == 1 -> "1 día · vence $expiryDateStr"
            else -> "${s.daysRemaining} días · vence $expiryDateStr"
        }

        binding.tvHeroDaily.text = if (!s.isExpired) {
            "Presupuesto diario: ${DataUsageRepository.formatBytes(s.dailyAllowanceBytes)}/día"
        } else {
            "Renueva o registra tu recarga"
        }

        val socialLine = if (s.excludeUnlimitedEnabled) {
            "Redes ilimitadas excluidas: ${DataUsageRepository.formatBytes(s.unlimitedSocialBytes)}"
        } else {
            "Contando todas las apps (incluye redes sociales)"
        }
        binding.tvHeroSocial.text = if (s.unlimitedWindowCount > 0) {
            "$socialLine\nInternet por tiempo excluido (${s.unlimitedWindowCount}): ${DataUsageRepository.formatBytes(s.unlimitedTimeBytes)}"
        } else {
            socialLine
        }
    }

    private fun bindTopApps(s: UsageSnapshot) {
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

    private fun bindLastSms(s: UsageSnapshot) {
        val snippet = s.plan.lastSmsSnippet
        if (snippet.isNullOrBlank()) {
            binding.cardLastSms.visibility = View.GONE
            return
        }
        binding.cardLastSms.visibility = View.VISIBLE
        val timeFmt = SimpleDateFormat("dd MMM HH:mm", Locale("es", "MX"))
        val ts = s.plan.lastSmsTimeMs?.let { timeFmt.format(Date(it)) } ?: ""
        binding.tvLastSmsMeta.text = "De ${s.plan.lastSmsSender ?: "Telcel"} · $ts"
        binding.tvLastSmsBody.text = snippet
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
                prefs.applyManualCalibration((gb * BYTES_PER_GB).toLong(), newExpiry)
                refreshUi()
                Toast.makeText(this, "Saldo calibrado a %.2f GB".format(Locale.US, gb), Toast.LENGTH_SHORT).show()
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

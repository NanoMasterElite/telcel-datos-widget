package com.rolo.telceldatos.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.rolo.telceldatos.R
import com.rolo.telceldatos.data.DataUsageRepository
import com.rolo.telceldatos.data.TelcelPrefs
import com.rolo.telceldatos.data.TelcelSmsParser
import com.rolo.telceldatos.model.BYTES_PER_GB
import com.rolo.telceldatos.model.BYTES_PER_MB
import com.rolo.telceldatos.model.UsageSnapshot
import com.rolo.telceldatos.ui.MainActivity
import com.rolo.telceldatos.ui.MiTelcelSyncActivity
import com.rolo.telceldatos.worker.WidgetSyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TelcelWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetSyncWorker.schedule(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        WidgetSyncWorker.schedule(context)
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val snapshot = DataUsageRepository(appContext).getUsageSnapshot()
                for (widgetId in appWidgetIds) {
                    val options = appWidgetManager.getAppWidgetOptions(widgetId)
                    updateSingleWidget(appContext, appWidgetManager, widgetId, options, snapshot)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val snapshot = DataUsageRepository(appContext).getUsageSnapshot()
                updateSingleWidget(appContext, appWidgetManager, appWidgetId, newOptions, snapshot)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH_WIDGET) {
            val appContext = context.applicationContext
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val repo = DataUsageRepository(appContext)
                    if (repo.hasSmsPermission()) {
                        TelcelSmsParser.scanInbox(appContext, TelcelPrefs(appContext), lookbackDays = 45L)
                    }
                    updateAllWidgets(appContext, repo.getUsageSnapshot())
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    companion object {
        const val ACTION_REFRESH_WIDGET = "com.rolo.telceldatos.ACTION_REFRESH_WIDGET"

        fun updateAllWidgets(context: Context, precomputedSnapshot: UsageSnapshot? = null) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(
                ComponentName(appContext, TelcelWidgetProvider::class.java)
            )
            if (ids.isEmpty()) return
            val snapshot = precomputedSnapshot ?: DataUsageRepository(appContext).getUsageSnapshot()
            for (id in ids) {
                val options = manager.getAppWidgetOptions(id)
                updateSingleWidget(appContext, manager, id, options, snapshot)
            }
        }

        private fun updateSingleWidget(
            context: Context,
            manager: AppWidgetManager,
            widgetId: Int,
            options: Bundle,
            snapshot: UsageSnapshot
        ) {
            val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
            val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)

            val views = when {
                minHeight < 90 -> buildCompactRowViews(context, snapshot)
                minWidth < 190 -> buildCompactTileViews(context, snapshot)
                else -> buildStandardViews(context, snapshot)
            }

            manager.updateAppWidget(widgetId, views)
        }

        private fun buildStandardViews(context: Context, s: UsageSnapshot): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_telcel_standard)
            bindCommonClicks(context, views)

            val syncIntent = Intent(context, MiTelcelSyncActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val syncPending = PendingIntent.getActivity(
                context,
                1003,
                syncIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.footerSyncRow, syncPending)

            views.setTextViewText(R.id.tvPlanName, s.plan.name)
            views.setTextViewText(R.id.tvDaysBadge, formatDaysBadge(s))

            views.setTextViewText(R.id.tvRemainingValue, DataUsageRepository.formatCompact(s.remainingBytes))
            views.setTextViewText(R.id.tvRemainingUnit, DataUsageRepository.formatUnit(s.remainingBytes))

            val totalShort = formatShortGb(s.totalBytes)
            val approxPrefix = if (s.isAnchorApproximate) "~" else ""
            val subtitleText = when {
                !s.hasUsagePermission -> "activa permiso de uso"
                s.isUnlimitedTimeActiveNow -> "ilimitado activo"
                s.isExpired -> "recarga vencida"
                else -> "${approxPrefix}de $totalShort · ${s.remainingPercent}%"
            }
            views.setTextViewText(R.id.tvRemainingSubtitle, subtitleText)

            views.setTextViewText(
                R.id.tvTodayUsage,
                DataUsageRepository.formatBytes(s.todayCountableBytes)
            )

            val dailyText = when {
                s.isUnlimitedTimeActiveNow -> "Ilimitado"
                s.isExpired -> "Vencido"
                else -> "${DataUsageRepository.formatBytes(s.dailyAllowanceBytes)}/d"
            }
            views.setTextViewText(R.id.tvDailyPace, dailyText)

            bindProgressBar(views, s.remainingPercent, s.isExpired || s.daysRemaining <= 3)

            val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(s.updatedAtMs))
            views.setTextViewText(R.id.tvFooterLeft, "${s.plan.syncSource.label} · $timeStr")
            views.setTextViewText(
                R.id.tvFooterRight,
                if (s.isUnlimitedTimeActiveNow) "Ilimitado" else "Sync ↗"
            )

            return views
        }

        private fun formatShortGb(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return if (safe >= BYTES_PER_GB) {
                String.format(Locale.US, "%.1f GB", safe.toDouble() / BYTES_PER_GB)
            } else {
                String.format(Locale.US, "%.0f MB", safe.toDouble() / BYTES_PER_MB)
            }
        }

        private fun buildCompactRowViews(context: Context, s: UsageSnapshot): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_telcel_compact_row)
            bindCommonClicks(context, views)

            views.setTextViewText(
                R.id.tvCompactTitle,
                "${DataUsageRepository.formatBytes(s.remainingBytes)} disp."
            )
            views.setTextViewText(R.id.tvCompactDays, formatDaysBadge(s))
            bindProgressBar(views, s.remainingPercent, s.isExpired || s.daysRemaining <= 3)
            return views
        }

        private fun buildCompactTileViews(context: Context, s: UsageSnapshot): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_telcel_compact_tile)
            bindCommonClicks(context, views)

            views.setTextViewText(R.id.tvTileValue, DataUsageRepository.formatCompact(s.remainingBytes))
            views.setTextViewText(
                R.id.tvTileUnit,
                "${DataUsageRepository.formatUnit(s.remainingBytes)} libres"
            )
            views.setTextViewText(R.id.tvTileDays, formatDaysBadge(s))
            bindProgressBar(views, s.remainingPercent, s.isExpired || s.daysRemaining <= 3)
            return views
        }

        private fun bindProgressBar(views: RemoteViews, remainingPercent: Int, urgentDays: Boolean) {
            val showRed = remainingPercent <= 15 || urgentDays
            val showAmber = !showRed && remainingPercent <= 35

            views.setViewVisibility(R.id.pbBlue, if (!showRed && !showAmber) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.pbAmber, if (showAmber) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.pbRed, if (showRed) View.VISIBLE else View.GONE)

            views.setProgressBar(R.id.pbBlue, 100, remainingPercent, false)
            views.setProgressBar(R.id.pbAmber, 100, remainingPercent, false)
            views.setProgressBar(R.id.pbRed, 100, remainingPercent, false)
        }

        private fun bindCommonClicks(context: Context, views: RemoteViews) {
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                1001,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, openPending)

            val refreshIntent = Intent(context, TelcelWidgetProvider::class.java).apply {
                action = ACTION_REFRESH_WIDGET
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                1002,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.btnRefresh, refreshPending)
        }

        private fun formatDaysBadge(s: UsageSnapshot): String {
            return when {
                s.isExpired -> "Vencido"
                s.daysRemaining == 0 -> "${s.hoursRemaining.coerceAtLeast(1)} h"
                s.daysRemaining == 1 -> "1 día"
                else -> "${s.daysRemaining} días"
            }
        }
    }
}

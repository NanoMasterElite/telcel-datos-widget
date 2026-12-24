package com.rolo.telceldatos.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.rolo.telceldatos.R
import com.rolo.telceldatos.data.DataUsageRepository
import com.rolo.telceldatos.data.TelcelPrefs
import com.rolo.telceldatos.model.UsageSnapshot
import com.rolo.telceldatos.ui.MainActivity

object AlertNotifier {

    private const val CHANNEL_ID = "telcel_datos_alerts"
    private const val NOTIF_LOW_DATA = 2001
    private const val NOTIF_EXPIRY_SOON = 2002

    fun checkAndNotify(context: Context, snapshot: UsageSnapshot) {
        if (!snapshot.hasUsagePermission || snapshot.isExpired) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val prefs = TelcelPrefs(context)
        val cycleId = snapshot.plan.startTimeMs
        ensureChannel(context)

        // Alert once per cycle when remaining data drops to <= 15%
        if (snapshot.remainingPercent <= 15 && prefs.getLastLowDataAlertCycle() != cycleId) {
            val remText = DataUsageRepository.formatBytes(snapshot.remainingBytes)
            postNotification(
                context = context,
                id = NOTIF_LOW_DATA,
                title = "Quedan pocos datos (${snapshot.remainingPercent}%)",
                message = "Te quedan $remText de tu ${snapshot.plan.name}."
            )
            prefs.setLastLowDataAlertCycle(cycleId)
        }

        // Alert once per cycle when <= 2 days remain before expiration
        if (snapshot.daysRemaining in 1..2 && prefs.getLastExpiryAlertCycle() != cycleId) {
            val dayLabel = if (snapshot.daysRemaining == 1) "1 día" else "${snapshot.daysRemaining} días"
            val remText = DataUsageRepository.formatBytes(snapshot.remainingBytes)
            postNotification(
                context = context,
                id = NOTIF_EXPIRY_SOON,
                title = "Tu recarga Telcel vence en $dayLabel",
                message = "Aún tienes $remText disponibles de ${snapshot.plan.name}."
            )
            prefs.setLastExpiryAlertCycle(cycleId)
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Alertas de datos Telcel",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Avisos cuando tus datos bajan de 15% o tu recarga vence pronto"
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun postNotification(context: Context, id: Int, title: String, message: String) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sync_cloud)
            .setContentTitle(title)
            .setContentText(message)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
            // Ignored if notification permission was revoked
        }
    }
}

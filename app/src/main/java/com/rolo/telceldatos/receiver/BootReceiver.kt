package com.rolo.telceldatos.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rolo.telceldatos.widget.TelcelWidgetProvider
import com.rolo.telceldatos.worker.WidgetSyncWorker

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            WidgetSyncWorker.schedule(context)
            TelcelWidgetProvider.updateAllWidgets(context)
        }
    }
}

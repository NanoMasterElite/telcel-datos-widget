package com.rolo.telceldatos.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rolo.telceldatos.widget.TelcelWidgetProvider
import com.rolo.telceldatos.worker.WidgetSyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            val appContext = context.applicationContext
            WidgetSyncWorker.schedule(appContext)
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    TelcelWidgetProvider.updateAllWidgets(appContext)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}

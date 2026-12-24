package com.rolo.telceldatos.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.rolo.telceldatos.data.DataUsageRepository
import com.rolo.telceldatos.data.TelcelPrefs
import com.rolo.telceldatos.data.TelcelSmsParser
import com.rolo.telceldatos.model.SmsParseResult
import com.rolo.telceldatos.widget.TelcelWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class TelcelSmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        // Concatenate multi-part SMS by sender
        val grouped = LinkedHashMap<String, StringBuilder>()
        var latestTimestamp = System.currentTimeMillis()
        for (sms in messages) {
            val sender = sms.displayOriginatingAddress ?: sms.originatingAddress ?: continue
            val body = sms.messageBody ?: continue
            grouped.getOrPut(sender) { StringBuilder() }.append(body)
            if (sms.timestampMillis > 0L) {
                latestTimestamp = sms.timestampMillis
            }
        }

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = TelcelPrefs(appContext)
                val repo = DataUsageRepository(appContext)
                var changed = false
                for ((sender, bodyBuilder) in grouped) {
                    val parsed = TelcelSmsParser.parse(sender, bodyBuilder.toString(), latestTimestamp)
                    if (parsed != null) {
                        if (TelcelSmsParser.applyParseResult(prefs, parsed)) {
                            changed = true
                            if (repo.hasUsageStatsPermission() &&
                                (parsed is SmsParseResult.BalanceDetected || parsed is SmsParseResult.PercentAlertDetected)
                            ) {
                                repo.attachLiveBaselineToCurrentAnchor()
                            }
                        }
                    }
                }

                if (changed) {
                    TelcelWidgetProvider.updateAllWidgets(appContext, repo.getUsageSnapshot())
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

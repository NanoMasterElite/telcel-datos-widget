package com.rolo.telceldatos.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.rolo.telceldatos.data.DataUsageRepository
import com.rolo.telceldatos.notification.AlertNotifier
import com.rolo.telceldatos.widget.TelcelWidgetProvider
import java.util.concurrent.TimeUnit

class WidgetSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val snapshot = DataUsageRepository(applicationContext).getUsageSnapshot()
        AlertNotifier.checkAndNotify(applicationContext, snapshot)
        TelcelWidgetProvider.updateAllWidgets(applicationContext, snapshot)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "telcel_datos_widget_sync"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<WidgetSyncWorker>(
                15, TimeUnit.MINUTES
            ).build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}

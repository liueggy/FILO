package com.filo.filemanager.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class FolderSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val rules = FolderSyncEngine.loadRules(applicationContext)
        val updated = rules.map { rule ->
            if (!rule.enabled || rule.schedule == SyncSchedule.OFF) {
                rule
            } else {
                val report = FolderSyncEngine.runSync(applicationContext, rule, dryRun = false)
                rule.copy(
                    lastSyncMs = System.currentTimeMillis(),
                    lastSummary = report.summary()
                )
            }
        }
        FolderSyncEngine.persistRules(applicationContext, updated)
        return Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "filo_periodic_folder_sync"
        private const val MIN_INTERVAL_HOURS = 1L

        fun schedulePeriodicSync(
            context: Context,
            intervalHours: Long,
            wifiOnly: Boolean = false,
            requireCharging: Boolean = false
        ) {
            val safeHours = intervalHours.coerceAtLeast(MIN_INTERVAL_HOURS)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.NOT_REQUIRED)
                .setRequiresCharging(requireCharging)
                .build()
            val request = PeriodicWorkRequestBuilder<FolderSyncWorker>(safeHours, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request
                )
        }

        fun cancelPeriodicSync(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}

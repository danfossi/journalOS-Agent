package io.journalos.mobile.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.journalos.mobile.JournalOsApplication
import java.util.concurrent.TimeUnit

class JournalSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? JournalOsApplication ?: return Result.failure()
        return when (app.syncEngine.runFullCycle(trigger = "workmanager")) {
            SyncOutcome.SUCCESS, SyncOutcome.SKIPPED_UNPAIRED -> Result.success()
            SyncOutcome.TRANSIENT_RETRY -> Result.retry()
            SyncOutcome.HALTED_REVOKED -> Result.failure()
        }
    }
}

object SyncScheduler {

    private const val PERIODIC_WORK_NAME = "journalos_periodic_evidence_sync"
    private const val IMMEDIATE_WORK_NAME = "journalos_immediate_evidence_sync"

    fun schedulePeriodic(context: Context, intervalMinutes: Int = 15) {
        val safeInterval = intervalMinutes.coerceAtLeast(15).toLong()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val periodicRequest = PeriodicWorkRequestBuilder<JournalSyncWorker>(
            safeInterval,
            TimeUnit.MINUTES,
        )
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodicRequest,
        )
    }

    fun triggerImmediate(context: Context) {
        val oneTime = OneTimeWorkRequestBuilder<JournalSyncWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            oneTime,
        )
    }

    fun cancelAll(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(PERIODIC_WORK_NAME)
        wm.cancelUniqueWork(IMMEDIATE_WORK_NAME)
    }
}

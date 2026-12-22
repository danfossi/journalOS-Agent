package io.journalos.mobile.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.journalos.mobile.JournalOsApplication

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val app = context.applicationContext as? JournalOsApplication ?: return
        val state = app.credentialStore.state.value
        if (state.isPaired && !state.isRevoked) {
            SyncScheduler.schedulePeriodic(context, state.syncIntervalMinutes)
        }
    }
}

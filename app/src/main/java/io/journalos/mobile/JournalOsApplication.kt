package io.journalos.mobile

import android.app.Application
import io.journalos.mobile.core.auth.CredentialStore
import io.journalos.mobile.core.db.AppDatabase
import io.journalos.mobile.core.network.MobileAgentApiClient
import io.journalos.mobile.sync.SyncEngine
import io.journalos.mobile.sync.SyncScheduler

class JournalOsApplication : Application() {

    lateinit var credentialStore: CredentialStore
        private set

    lateinit var database: AppDatabase
        private set

    lateinit var apiClient: MobileAgentApiClient
        private set

    lateinit var syncEngine: SyncEngine
        private set

    override fun onCreate() {
        super.onCreate()
        credentialStore = CredentialStore(this)
        database = AppDatabase.getInstance(this)
        apiClient = MobileAgentApiClient(credentialStore)
        syncEngine = SyncEngine(
            appContext = this,
            credentialStore = credentialStore,
            database = database,
            apiClient = apiClient,
        )

        val snap = credentialStore.state.value
        if (snap.isPaired && !snap.isRevoked && !snap.isDisconnected) {
            SyncScheduler.schedulePeriodic(this, snap.syncIntervalMinutes)
        }
    }
}

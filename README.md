# JournalOS Android Mobile Agent (`v1.0`)

Client nativo Android (**Kotlin + Jetpack Compose Material 3 + Room + WorkManager + Android Keystore**) progettato come APK personale **sideloaded** per raccogliere evidenze native sullo smartphone e sincronizzarle in modo incrementale, idempotente e offline-first con **JournalOS (`/api/mobile-agent/v1`)**.

---

## Architettura & Componenti

- **`core/auth/CredentialStore`**: conserva URL server, `device_uid` e `device_token` (Sanctum `mobile-agent`) cifrati in `EncryptedSharedPreferences` (`AES256_GCM` su Android Keystore). Nessuna password viene mai salvata sul dispositivo.
- **`core/db/AppDatabase` (Room)**:
  - `pending_evidence`: coda offline resiliente con deduplicazione su `event_id` e `content_hash` (`SHA-256`) e stati `PENDING`, `SYNCED`, `QUARANTINED`.
  - `collector_checkpoints`: cursori incrementali per singolo collector (evita qualsiasi riscansione dello storico già acquisito, salvo reset manuale del cursore dalla UI).
  - `sync_logs`: registro audit locale consultabile e filtrabile dalla tab **Log**.
- **`collectors/`**:
  - `SmsCollector` (`sms_messages`): lettura incrementale `Telephony.Sms` + risoluzione nome rubrica (`ContactsContract.PhoneLookup`).
  - `CallLogCollector` (`call_logs`): chiamate ricevute/effettuate/perse con durata in secondi e contatto.
  - `CalendarCollector` (`calendar_events`): appuntamenti `CalendarContract.Instances` con titolo, luogo e durata.
  - `AppUsageCollector` (`app_usage`): minuti giornalieri di schermo e ripartizione categorie tramite `UsageStatsManager`.
  - `LocationCollector` (`gps_location`): posizione periodica a basso consumo (`FusedLocationProviderClient` + `Geocoder`) e distanza spostamenti.
  - `HealthConnectCollector` (`health_connect`): sonno, sessioni allenamento, passi, peso, HRV e idratazione tramite Jetpack Health Connect.
  - `PersonalMediaCollector` (`personal_media`): metadati foto recenti e coordinate GPS EXIF originali (`ACCESS_MEDIA_LOCATION`).
  - `JournalNotificationListenerService` + `NotificationClassifier`: cattura in tempo reale notifiche WhatsApp (`whatsapp_communications`), Telegram/Signal/Gmail/Slack (`messaging_notifications`) e avvisi carte/banche (`financial_notifications`, marcati `unverified`), sempre con `completeness_level = "partial_notification"`.
  - `WhatsAppExportImporter`: importazione completa (`completeness_level = "complete"`) di file `.zip` o `.txt` esportati da WhatsApp tramite menu **Condividi -> JournalOS Agent** o file picker integrato.
- **`sync/SyncEngine` & `JournalSyncWorker`**:
  - Sincronizzazione periodica con `WorkManager` (riarmata automaticamente al riavvio da `BootCompletedReceiver`) + pulsante **Raccogli & Sincronizza Ora**.
  - `batch_uid` deterministico per replay idempotente in caso di caduta rete.
  - Rilevamento immediato `403 DEVICE_REVOKED`: arresta tutti i worker e richiede un nuovo pairing.

---

## Build & Installazione APK (Sideload)

1. Apri `/home/sub-zero/Progetti/journalos-android` in **Android Studio** (oppure imposta `ANDROID_HOME` verso l'Android SDK 35 e JDK 17).
2. Compila l'APK debug ed esegui i test unitari:
   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   ```
3. Installa via ADB sullo smartphone:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

> **Nota Android 13 / 14 / 15 (Impostazioni limitate per APK sideloaded):**
> Dopo aver installato l'APK fuori dal Play Store, per abilitare `NotificationListener` e `READ_SMS`/`READ_CALL_LOG`:
> vai su **Impostazioni Android -> App -> JournalOS Agent -> menu `⋮` in alto a destra -> "Consenti impostazioni limitate" (Allow restricted settings)**, poi apri la tab **Collector** nell'app e premi **Autorizza Permesso** sui collector desiderati.

---

## Pairing Rapido con JournalOS

1. Nella web app JournalOS apri **Settings -> Android Mobile Agent** (`/journals/{slug}/settings/mobile-devices`).
2. Crea un nuovo dispositivo (es. `Pixel`) e copia il **Device Token** mostrato una sola volta.
3. Nell'app Android inserisci l'URL del server (es. `http://192.168.33.170:8000`), incolla il token nella tab **Device Token** e premi **Verifica Token & Associa** (in alternativa usa la tab **Email & Password**).

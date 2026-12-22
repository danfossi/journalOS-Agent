# JournalOS Android Mobile Agent (`v1.1.0`)

Client nativo Android (**Kotlin + Jetpack Compose Material 3 + Room + WorkManager + Android Keystore**) progettato come APK personale **sideloaded** per raccogliere evidenze native sullo smartphone, consultare JournalOS direttamente in-app e sincronizzare in modo incrementale, idempotente e offline-first con **JournalOS (`/api/mobile-agent/v1`)**.

---

## Architettura & Componenti

- **`ui/` (4 tab: `Diario`, `Sync`, `Connector`, `Log`)**:
  - **`Diario` (Portale in-app SSO)**: `WebView` autenticata tramite bridge SSO monouso firmato da 90s (`POST /api/mobile-agent/v1/auth/web-session` → `GET /mobile-agent/sso/{device}`) con menu rapido (**Oggi**, **Review AI**, **Timeline**, **Analytics**, **Intelligence**, **Ricerca**, **Grafo**, **Report**, **Obiettivi**, **Finanza**).
  - **`Sync`**: card **Riepilogo Oggi dallo Smartphone** (passi, km percorsi, tempo schermo, sblocchi, sveglia stimata, ultimo uso e meteo), stato coda offline e pulsante **Raccogli & Sincronizza Ora**.
  - **`Connector`**: toggle individuali, cursori incrementali e sblocco rapido permessi (inclusa guida Xiaomi HyperOS / Android 13+ per impostazioni limitate).
- **`core/auth/CredentialStore`**: conserva URL server, `device_uid` e `device_token` (Sanctum `mobile-agent`) cifrati in `EncryptedSharedPreferences` (`AES256_GCM` su Android Keystore). Nessuna password viene mai salvata sul dispositivo.
- **`core/db/AppDatabase` (Room)**:
  - `pending_evidence`: coda offline resiliente con deduplicazione su `event_id` e `content_hash` (`SHA-256`) e stati `PENDING`, `SYNCED`, `QUARANTINED`.
  - `collector_checkpoints`: cursori incrementali per singolo collector (evita qualsiasi riscansione dello storico già acquisito, salvo reset manuale del cursore dalla UI).
  - `sync_logs`: registro audit locale consultabile e filtrabile dalla tab **Log**.
- **`collectors/` (16 collector nativi + `NoiseFilter` zero-junk)**:
  - `NoiseFilter`: scarto immediato lato client di OTP/2FA (inclusi SMS Retriever `<#>`, Uber, Tinder), SMS di reperibilità/promo operatore (es. Vodafone) e chiamate brevi/sconosciute.
  - `StepsAndPedometerCollector` (`steps_and_pedometer`): contapassi hardware nativo (`Sensor.TYPE_STEP_COUNTER` con delta reboot-safe) fuso con Health Connect (`steps`, `distance_km`, `active_minutes`, `calories_kcal`). Funziona anche senza smartwatch.
  - `ActivityRecognitionCollector` (`activity_recognition`): riepilogo mobilità giornaliera (camminata, corsa, bici, auto).
  - `DeviceRoutineCollector` (`device_routine`): stima di `wake_up_time` (prima interazione mattutina), `bedtime` (ultima interazione serale/notturna), conteggio sblocchi, sveglia successiva e `day_type_hint` via `UsageStatsManager.queryEvents()`.
  - `WeatherContextCollector` (`weather_context`): meteo reale e storico (ultimi 14 giorni) via Open-Meteo dalle coordinate GPS del dispositivo + ore di luce astronomiche.
  - `WifiAndBluetoothContextCollector` (`wifi_and_bluetooth_context`): rete attiva (Wi-Fi/cellulare) e dispositivi Bluetooth collegati (rilevamento auto/Android Auto e cuffie/audio).
  - `SmsCollector` (`sms_messages`): lettura incrementale `Telephony.Sms` + risoluzione nome rubrica (`ContactsContract.PhoneLookup`).
  - `CallLogCollector` (`call_logs`): chiamate ricevute/effettuate/perse con durata in secondi e contatto.
  - `CalendarCollector` (`calendar_events`): appuntamenti `CalendarContract.Instances` con titolo, luogo, durata, partecipanti (`Attendees`) e rilevamento ferie/vacanze.
  - `AppUsageCollector` (`app_usage`): minuti giornalieri di schermo, categorie (social, gaming, musica, video, lavoro, lettura, navigazione) e routine sveglia/bedtime tramite `UsageStatsManager`.
  - `LocationCollector` (`gps_location`): posizione periodica a basso consumo (`FusedLocationProviderClient` + `Geocoder`) e distanza spostamenti.
  - `HealthConnectCollector` (`health_connect`): sonno, sessioni allenamento, passi, distanza (`DistanceRecord`), calorie (`TotalCaloriesBurnedRecord`), battito (`HeartRateRecord`), peso, HRV e idratazione.
  - `PersonalMediaCollector` (`personal_media`): metadati foto e video recenti con coordinate GPS EXIF originali (`ACCESS_MEDIA_LOCATION`).
  - `JournalNotificationListenerService` + `NotificationClassifier`: cattura in tempo reale notifiche WhatsApp (`whatsapp_communications`), Telegram/Signal/Gmail/Outlook/Teams/Slack/Discord (`messaging_notifications`), riproduzione media Spotify/YouTube Music/Audible/Pocket Casts/Netflix/YouTube (`media_playback_notifications`) e avvisi carte/banche/delivery (`financial_notifications`, marcati `unverified`), sempre con `completeness_level = "partial_notification"`.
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

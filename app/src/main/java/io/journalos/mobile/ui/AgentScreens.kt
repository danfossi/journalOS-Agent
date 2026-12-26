package io.journalos.mobile.ui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.journalos.mobile.BuildConfig
import io.journalos.mobile.collectors.CollectorCatalog
import io.journalos.mobile.collectors.CollectorSpec
import io.journalos.mobile.collectors.HealthConnectCollector
import io.journalos.mobile.collectors.JournalNotificationListenerService
import io.journalos.mobile.collectors.SpecialPermissionKind
import io.journalos.mobile.core.auth.CredentialStore
import io.journalos.mobile.core.db.CollectorCheckpointEntity
import io.journalos.mobile.core.db.SyncLogEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun JournalOsAgentTheme(content: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JournalOsAgentApp(viewModel: AgentViewModel) {
    val pairing by viewModel.pairingState.collectAsStateWithLifecycle()
    val banner by viewModel.bannerMessage.collectAsStateWithLifecycle()

    JournalOsAgentTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (!pairing.isPaired || pairing.isRevoked) {
                PairingScreen(
                    viewModel = viewModel,
                    initialUrl = pairing.serverBaseUrl.ifBlank { "http://192.168.33.170:8000" },
                    isRevoked = pairing.isRevoked,
                    bannerMessage = banner,
                )
            } else {
                DashboardScaffold(viewModel = viewModel, bannerMessage = banner)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PairingScreen(
    viewModel: AgentViewModel,
    initialUrl: String,
    isRevoked: Boolean,
    bannerMessage: String?,
) {
    val isBusy by viewModel.isBusyPairing.collectAsStateWithLifecycle()
    val pairing by viewModel.pairingState.collectAsStateWithLifecycle()

    var modeTab by remember { mutableIntStateOf(0) }
    var serverUrl by remember { mutableStateOf(initialUrl) }
    var deviceToken by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var deviceName by remember { mutableStateOf(pairing.deviceName) }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("JournalOS Mobile Agent") })
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isRevoked) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Accesso dispositivo revocato dal server JournalOS. Tutti i job in background sono stati fermati. Effettua un nuovo pairing per riprendere.",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            if (!bannerMessage.isNullOrBlank()) {
                BannerCard(message = bannerMessage, onDismiss = viewModel::dismissBanner)
            }

            Text(
                text = "Associa questo smartphone Android al tuo server JournalOS per sincronizzare in background evidenze native, salute, comunicazioni e posizione.",
                style = MaterialTheme.typography.bodyMedium,
            )

            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("URL Server JournalOS") },
                placeholder = { Text("http://192.168.33.170:8000") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            TabRow(selectedTabIndex = modeTab) {
                Tab(
                    selected = modeTab == 0,
                    onClick = { modeTab = 0 },
                    text = { Text("Device Token") },
                )
                Tab(
                    selected = modeTab == 1,
                    onClick = { modeTab = 1 },
                    text = { Text("Email & Password") },
                )
            }

            if (modeTab == 0) {
                Text(
                    text = "Genera un token dedicato in JournalOS -> Settings -> Android Mobile Agent e incollalo qui (nessuna password salvata sul telefono).",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = deviceToken,
                    onValueChange = { deviceToken = it },
                    label = { Text("Device Bearer Token") },
                    placeholder = { Text("1|...") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { viewModel.pairWithIssuedToken(serverUrl, deviceToken) },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Verifica Token & Associa")
                    }
                }
            } else {
                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { deviceName = it },
                    label = { Text("Nome Dispositivo") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email JournalOS") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { viewModel.pairWithAccountLogin(serverUrl, email, password, deviceName) },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Registra Dispositivo")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DashboardScaffold(
    viewModel: AgentViewModel,
    bannerMessage: String?,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val pairing by viewModel.pairingState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("JournalOS v${BuildConfig.VERSION_NAME}")
                        if (pairing.isDisconnected) {
                            Icon(
                                Icons.Default.CloudOff,
                                contentDescription = "Scollegato",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                actions = {
                    TextButton(
                        onClick = viewModel::triggerManualSync,
                        enabled = !pairing.isDisconnected,
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Sync")
                        Text(" Sync", modifier = Modifier.padding(start = 4.dp))
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                    label = { Text("Diario") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        viewModel.refreshTodayTelemetry()
                        selectedTab = 1
                    },
                    icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                    label = { Text("Sync") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Build, contentDescription = null) },
                    label = { Text("Connector") },
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = null) },
                    label = { Text("Log") },
                )
                NavigationBarItem(
                    selected = selectedTab == 4,
                    onClick = { selectedTab = 4 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Impost.") },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(
                    horizontal = if (selectedTab == 0) 0.dp else 16.dp,
                    vertical = if (selectedTab == 0) 2.dp else 6.dp,
                ),
        ) {
            if (!bannerMessage.isNullOrBlank()) {
                BannerCard(message = bannerMessage, onDismiss = viewModel::dismissBanner)
                Spacer(modifier = Modifier.height(6.dp))
            }

            when (selectedTab) {
                0 -> JournalOsPortalTab(viewModel, onOpenSettings = { selectedTab = 4 })
                1 -> StatusOverviewTab(viewModel)
                2 -> CollectorsConfigTab(viewModel)
                3 -> LogsAndDiagnosticsTab(viewModel)
                4 -> SettingsTab(viewModel)
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun JournalOsPortalTab(viewModel: AgentViewModel, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val pairing by viewModel.pairingState.collectAsStateWithLifecycle()
    val webSession by viewModel.webSession.collectAsStateWithLifecycle()
    val isLoadingSession by viewModel.isLoadingWebSession.collectAsStateWithLifecycle()

    if (pairing.isDisconnected) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Default.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Scollegato dal Server",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Server configurato: ${pairing.serverBaseUrl.ifBlank { "—" }}\nLa sincronizzazione automatica è in pausa e i dati in coda locale sono al sicuro.",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::reconnectServer) {
                    Text("Ricollega Ora")
                }
                OutlinedButton(onClick = onOpenSettings) {
                    Text("Impostazioni")
                }
            }
        }
        return
    }

    val sections = remember {
        listOf(
            "today" to "Oggi",
            "syntheses" to "Review AI",
            "timeline" to "Timeline",
            "analytics" to "Analytics",
            "intelligence" to "Intelligence",
            "search" to "Ricerca",
            "people" to "Persone",
            "graph" to "Grafo",
            "reports" to "Report",
            "goals" to "Obiettivi",
            "finance" to "Finanza",
        )
    }

    var selectedSection by remember { mutableStateOf("today") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var hasAuthenticatedSession by remember { mutableStateOf(false) }

    BackHandler(enabled = canGoBack) {
        webViewRef?.goBack()
    }

    LaunchedEffect(Unit) {
        if (!hasAuthenticatedSession) {
            viewModel.requestWebSession(selectedSection) { loginUrl ->
                hasAuthenticatedSession = true
                webViewRef?.loadUrl(loginUrl)
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            sections.forEach { (key, label) ->
                FilterChip(
                    selected = selectedSection == key,
                    onClick = {
                        selectedSection = key
                        val directUrl = webSession?.sections?.get(key)
                        if (hasAuthenticatedSession && !directUrl.isNullOrBlank()) {
                            webViewRef?.loadUrl(directUrl)
                        } else {
                            viewModel.requestWebSession(key) { loginUrl ->
                                hasAuthenticatedSession = true
                                webViewRef?.loadUrl(loginUrl)
                            }
                        }
                    },
                    label = { Text(label) },
                )
            }

            AssistChip(
                onClick = { webViewRef?.reload() },
                label = { Text("Ricarica") },
                leadingIcon = {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                },
            )

            AssistChip(
                onClick = {
                    val target = webViewRef?.url ?: webSession?.targetUrl ?: pairing.serverBaseUrl
                    if (target.isNotBlank()) {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                },
                label = { Text("Browser") },
                leadingIcon = {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                },
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = false
                        settings.builtInZoomControls = false
                        settings.displayZoomControls = false
                        settings.textZoom = 100
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val reqUrl = request?.url?.toString().orEmpty()
                                val serverRoot = pairing.serverBaseUrl.trimEnd('/')
                                if (serverRoot.isNotBlank() && reqUrl.startsWith(serverRoot)) {
                                    return false
                                }
                                return false
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                canGoBack = view?.canGoBack() == true
                            }
                        }
                        webViewRef = this
                        val cachedLogin = webSession?.loginUrl
                        if (!cachedLogin.isNullOrBlank()) {
                            loadUrl(cachedLogin)
                        }
                    }
                },
            )

            if (isLoadingSession) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Apertura sicura di JournalOS...", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusOverviewTab(viewModel: AgentViewModel) {
    val pairing by viewModel.pairingState.collectAsStateWithLifecycle()
    val counts by viewModel.queueCounts.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val lastSummary by viewModel.lastSyncSummary.collectAsStateWithLifecycle()
    val todaySnap by viewModel.todayTelemetry.collectAsStateWithLifecycle()

    val waFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) viewModel.importWhatsAppUri(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = pairing.deviceName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "UID: ${pairing.deviceUid}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = "Server: ${pairing.serverBaseUrl} (Journal #${pairing.journalId ?: 1})",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "WorkManager: ogni ${pairing.syncIntervalMinutes} min • Max batch: ${pairing.maxBatchSize}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MetricCard("In Coda", counts.pendingCount.toString(), Modifier.weight(1f))
            MetricCard("Sincronizzati", counts.syncedCount.toString(), Modifier.weight(1f))
            MetricCard("Quarantena", counts.quarantinedCount.toString(), Modifier.weight(1f))
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Riepilogo Oggi dallo Smartphone",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Passi: ${todaySnap.steps} (${String.format("%.2f", todaySnap.distanceKm)} km) • Schermo: ${todaySnap.screenTimeMinutes} min (${todaySnap.unlockCount} sblocchi)",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "Sveglia stimata: ${todaySnap.wakeUpTime ?: "—"} • Ultimo uso: ${todaySnap.bedtime ?: "—"}",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!todaySnap.weatherSummary.isNullOrBlank()) {
                    Text(
                        text = "Meteo: ${todaySnap.weatherSummary}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        Button(
            onClick = viewModel::triggerManualSync,
            enabled = !isSyncing,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isSyncing) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("  Sincronizzazione in corso...")
            } else {
                Text("Raccogli & Sincronizza Ora")
            }
        }

        if (!lastSummary.isNullOrBlank()) {
            Text(
                text = "Ultimo esito: $lastSummary",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        OutlinedButton(
            onClick = { waFilePicker.launch("*/*") },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Importa Export Chat WhatsApp (.zip / .txt)")
        }

        OutlinedButton(
            onClick = viewModel::clearSyncedLocalCache,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Pulisci Cache Locale Già Sincronizzata")
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedButton(
            onClick = viewModel::unpairDevice,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Scollega & Revoca Token Dispositivo")
        }
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(text = label, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollectorsConfigTab(viewModel: AgentViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val checkpoints by viewModel.checkpoints.collectAsStateWithLifecycle()
    val enabledVersion by viewModel.collectorEnabledVersion.collectAsStateWithLifecycle()

    var permissionRefreshTick by remember { mutableIntStateOf(0) }
    var healthConnectGranted by remember { mutableStateOf(false) }
    var showRestrictedGuideDialog by remember { mutableStateOf(false) }

    // Re-evaluate all Android & Xiaomi HyperOS permissions automatically every time user returns from Settings!
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(permissionRefreshTick) {
        healthConnectGranted = runCatching {
            if (HealthConnectCollector.isAvailable(context)) {
                HealthConnectClient.getOrCreate(context)
                    .permissionController
                    .getGrantedPermissions()
                    .isNotEmpty()
            } else {
                false
            }
        }.getOrDefault(false)
    }

    val runtimePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { resultMap ->
        permissionRefreshTick++
        if (resultMap.values.any { !it }) {
            // Android 13+ / Xiaomi HyperOS silently denies READ_SMS when Restricted Settings or MIUI Other Permissions block it
            showRestrictedGuideDialog = true
        }
    }

    val healthPermLauncher = rememberLauncherForActivityResult(
        contract = PermissionController.createRequestPermissionResultContract(),
    ) {
        permissionRefreshTick++
    }

    if (showRestrictedGuideDialog) {
        AlertDialog(
            onDismissRequest = { showRestrictedGuideDialog = false },
            title = { Text("Sblocco Permessi su Xiaomi / Android 13+") },
            text = {
                Text(
                    "Su Xiaomi HyperOS / MIUI e Android 13+, gli APK installati fuori dal Play Store richiedono lo sblocco manuale:\n\n" +
                        "1. Tocca 'Apri Info App' qui sotto.\n" +
                        "2. Scorri TUTTO IN FONDO alla schermata Info App e attiva 'Consenti impostazioni limitate' (accetta il timer di 10 secondi di Xiaomi).\n" +
                        "3. Per gli SMS su Xiaomi: apri sia 'Autorizzazioni app -> SMS -> Consenti' sia 'Altre autorizzazioni -> Leggi SMS -> Consenti sempre'.\n" +
                        "4. Torna qui per abilitare Accesso Notifiche (WhatsApp/Pagamenti) e Accesso Utilizzo (Screen Time).",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRestrictedGuideDialog = false
                        openAppDetailsSettings(context)
                    },
                ) {
                    Text("Apri Info App")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestrictedGuideDialog = false }) {
                    Text("Chiudi")
                }
            },
        )
    }

    val checkpointMap: Map<String, CollectorCheckpointEntity> = remember(checkpoints) {
        checkpoints.associateBy { it.collectorId }
    }

    val smsGranted = remember(permissionRefreshTick) {
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
    }
    val notifGranted = remember(permissionRefreshTick) {
        CollectorCatalog.isNotificationListenerEnabled(context)
    }
    val usageGranted = remember(permissionRefreshTick) {
        CollectorCatalog.hasUsageStatsPermission(context)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!smsGranted || !notifGranted || !usageGranted) {
            item(key = "xiaomi_restricted_helper") {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Sblocco Rapido Xiaomi HyperOS / Android 13+",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "• Passo 1: Apri 'Info App', scorri fino in fondo e attiva 'Consenti impostazioni limitate' (su Xiaomi abilita anche 'Altre autorizzazioni -> Leggi SMS').\n" +
                                "• Passo 2: Attiva 'Accesso Notifiche' (vale per WhatsApp, Messaggistica e Pagamenti) e 'Accesso Utilizzo' (Screen Time) confermando l'avviso di 10s.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Button(onClick = { openAppDetailsSettings(context) }) {
                                Text("1. Info App & SMS")
                            }
                            if (!notifGranted) {
                                OutlinedButton(onClick = { openNotificationListenerSettings(context) }) {
                                    Text("2. Accesso Notifiche")
                                }
                            }
                            if (!usageGranted) {
                                OutlinedButton(onClick = { openUsageAccessSettings(context) }) {
                                    Text("3. Screen Time")
                                }
                            }
                        }
                    }
                }
            }
        }

        items(CollectorCatalog.ALL_SPECS, key = { it.id }) { spec ->
            val enabled = remember(enabledVersion, spec.id) { viewModel.isCollectorEnabled(spec.id) }
            val permitted = remember(permissionRefreshTick, healthConnectGranted, spec.id) {
                if (spec.specialPermission == SpecialPermissionKind.HEALTH_CONNECT) {
                    healthConnectGranted
                } else {
                    CollectorCatalog.isSpecPermitted(context, spec)
                }
            }
            val cp = checkpointMap[spec.id]

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(spec.titleIt, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(spec.descriptionIt, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = enabled,
                            onCheckedChange = { viewModel.toggleCollector(spec.id, it) },
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AssistChip(
                            onClick = {
                                requestPermissionForSpec(
                                    context = context,
                                    spec = spec,
                                    launchRuntime = { perms -> runtimePermLauncher.launch(perms.toTypedArray()) },
                                    launchHealth = { healthPermLauncher.launch(HealthConnectCollector.REQUIRED_PERMISSIONS) },
                                    onShowRestrictedHelp = { showRestrictedGuideDialog = true },
                                )
                            },
                            label = {
                                Text(if (permitted) "Permesso attivo" else "Autorizza Permesso")
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (permitted) Icons.Default.CheckCircle else Icons.Default.Warning,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )

                        if (cp != null && !spec.isEventDriven) {
                            TextButton(onClick = { viewModel.resetCollectorCursor(spec.id) }) {
                                Text("Reset cursore")
                            }
                        }
                    }

                    if (cp != null) {
                        Text(
                            text = "Raccolti: ${cp.totalCollected} • Sync: ${cp.totalSynced} • Stato: ${cp.lastStatus}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

private fun openAppDetailsSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun openNotificationListenerSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val cn = ComponentName(context, JournalNotificationListenerService::class.java)
        val detailIntent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
            putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn.flattenToString())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(detailIntent) }.isSuccess) {
            return
        }
    }
    val fallback = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(fallback) }
}

private fun openUsageAccessSettings(context: Context) {
    val pkgIntent = Intent(
        Settings.ACTION_USAGE_ACCESS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(pkgIntent) }.isFailure) {
        val fallback = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(fallback) }
    }
}

private fun requestPermissionForSpec(
    context: Context,
    spec: CollectorSpec,
    launchRuntime: (List<String>) -> Unit,
    launchHealth: () -> Unit,
    onShowRestrictedHelp: () -> Unit,
) {
    when (spec.specialPermission) {
        SpecialPermissionKind.USAGE_STATS -> openUsageAccessSettings(context)
        SpecialPermissionKind.NOTIFICATION_LISTENER -> openNotificationListenerSettings(context)
        SpecialPermissionKind.HEALTH_CONNECT -> {
            if (HealthConnectCollector.isAvailable(context)) {
                launchHealth()
            } else {
                val marketIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(marketIntent) }
            }
        }
        SpecialPermissionKind.NONE -> {
            if (spec.runtimePermissions.isNotEmpty()) {
                launchRuntime(spec.runtimePermissions)
            } else {
                onShowRestrictedHelp()
            }
        }
    }
}

@Composable
private fun LogsAndDiagnosticsTab(viewModel: AgentViewModel) {
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf("ALL") }
    val timeFormatter = remember { SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()) }

    val filtered = remember(logs, filter) {
        when (filter) {
            "ERROR" -> logs.filter { it.level == "ERROR" || it.level == "WARN" }
            "SYNC" -> logs.filter { it.category == "SYNC" }
            "COLLECTOR" -> logs.filter { it.category == "COLLECTOR" }
            else -> logs
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("ALL" to "Tutti", "ERROR" to "Warn/Err", "SYNC" to "Sync", "COLLECTOR" to "Collector").forEach { (key, label) ->
                    FilterChip(
                        selected = filter == key,
                        onClick = { filter = key },
                        label = { Text(label) },
                    )
                }
            }
            TextButton(onClick = viewModel::clearLogs) {
                Text("Pulisci")
            }
        }

        if (filtered.isEmpty()) {
            Text(
                text = "Nessun log registrato.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 16.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filtered, key = { it.id }) { entry ->
                    LogItemRow(entry = entry, formatter = timeFormatter)
                }
            }
        }
    }
}

@Composable
private fun LogItemRow(entry: SyncLogEntity, formatter: SimpleDateFormat) {
    val containerColor = when (entry.level) {
        "ERROR" -> MaterialTheme.colorScheme.errorContainer
        "WARN" -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = containerColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = "${formatter.format(Date(entry.timestampMs))} • [${entry.level}/${entry.category}]${entry.collectorId?.let { " ($it)" }.orEmpty()}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = entry.message,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsTab(viewModel: AgentViewModel) {
    val pairing by viewModel.pairingState.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusyPairing.collectAsStateWithLifecycle()
    val isTesting by viewModel.isTestingServer.collectAsStateWithLifecycle()
    val testMsg by viewModel.serverTestMessage.collectAsStateWithLifecycle()

    val initialSplit = remember(pairing.serverBaseUrl) {
        CredentialStore.splitUrlAndPort(pairing.serverBaseUrl)
    }
    var serverHost by remember(pairing.serverBaseUrl) { mutableStateOf(initialSplit.first) }
    var serverPort by remember(pairing.serverBaseUrl) { mutableStateOf(initialSplit.second) }
    var showReauthForm by remember { mutableStateOf(false) }
    var authTab by remember { mutableIntStateOf(0) }
    var tokenInput by remember { mutableStateOf("") }
    var emailInput by remember { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }
    var deviceNameInput by remember(pairing.deviceName) { mutableStateOf(pairing.deviceName) }
    var showRevokeDialog by remember { mutableStateOf(false) }

    val previewUrl = remember(serverHost, serverPort) {
        CredentialStore.buildServerBaseUrl(serverHost, serverPort)
    }

    if (showRevokeDialog) {
        AlertDialog(
            onDismissRequest = { showRevokeDialog = false },
            title = { Text("Revoca Token & Reset") },
            text = { Text("Questa operazione revoca permanentemente il token sul server attuale e disassocia il telefono. Per sospendere temporaneamente o cambiare server usa invece \"Scollega dal Server\".") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRevokeDialog = false
                        viewModel.unpairDevice()
                    },
                ) {
                    Text("Revoca & Reset", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRevokeDialog = false }) {
                    Text("Annulla")
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Server Connection Status Card
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (pairing.isDisconnected) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.primaryContainer
                },
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (pairing.isDisconnected) "Stato: SCOLLEGATO (Sync in pausa)" else "Stato: CONNESSO",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Server attivo: ${pairing.serverBaseUrl.ifBlank { "non configurato" }}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = "Dispositivo: ${pairing.deviceName} · Journal #${pairing.journalId ?: 1}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (pairing.isDisconnected) {
                        Button(
                            onClick = viewModel::reconnectServer,
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Ricollega Ora")
                        }
                    } else {
                        OutlinedButton(
                            onClick = viewModel::disconnectServer,
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Scollega dal Server")
                        }
                    }
                }
            }
        }

        // Server URL & Port Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Configurazione Server (URL & Porta)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Modifica indirizzo IP/dominio e porta per passare facilmente tra server demo e produzione.",
                    style = MaterialTheme.typography.bodySmall,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = serverHost,
                        onValueChange = { serverHost = it },
                        label = { Text("URL / IP Server") },
                        placeholder = { Text("http://192.168.33.170") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = serverPort,
                        onValueChange = { value -> serverPort = value.filter { it.isDigit() }.take(5) },
                        label = { Text("Porta") },
                        placeholder = { Text("8000") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(0.42f),
                    )
                }

                if (previewUrl.isNotBlank()) {
                    Text(
                        text = "Endpoint risultante: $previewUrl",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }

                if (pairing.savedServers.isNotEmpty()) {
                    Text(
                        text = "Server recenti:",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        pairing.savedServers.forEach { saved ->
                            AssistChip(
                                onClick = {
                                    val pair = CredentialStore.splitUrlAndPort(saved)
                                    serverHost = pair.first
                                    serverPort = pair.second
                                },
                                label = { Text(saved, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }

                if (!testMsg.isNullOrBlank()) {
                    Text(
                        text = testMsg!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (testMsg!!.startsWith("Connessione riuscita")) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { viewModel.testServerConnection(serverHost, serverPort) },
                        enabled = !isTesting && !isBusy && previewUrl.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Testa")
                        }
                    }
                    Button(
                        onClick = { viewModel.saveServerEndpoint(serverHost, serverPort) },
                        enabled = !isBusy && previewUrl.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Salva & Applica")
                        }
                    }
                }
            }
        }

        // Authenticate / Switch credentials on target server
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Collega Credenziali su questo Server",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    TextButton(onClick = { showReauthForm = !showReauthForm }) {
                        Text(if (showReauthForm) "Chiudi" else "Apri")
                    }
                }
                if (showReauthForm || pairing.isDisconnected) {
                    TabRow(selectedTabIndex = authTab) {
                        Tab(selected = authTab == 0, onClick = { authTab = 0 }, text = { Text("Device Token") })
                        Tab(selected = authTab == 1, onClick = { authTab = 1 }, text = { Text("Email & Password") })
                    }
                    if (authTab == 0) {
                        OutlinedTextField(
                            value = tokenInput,
                            onValueChange = { tokenInput = it },
                            label = { Text("Device Bearer Token") },
                            placeholder = { Text("1|...") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = { viewModel.pairWithIssuedToken(previewUrl, tokenInput) },
                            enabled = !isBusy && previewUrl.isNotBlank() && tokenInput.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Collega via Token")
                        }
                    } else {
                        OutlinedTextField(
                            value = deviceNameInput,
                            onValueChange = { deviceNameInput = it },
                            label = { Text("Nome Dispositivo") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = emailInput,
                            onValueChange = { emailInput = it },
                            label = { Text("Email JournalOS") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = passwordInput,
                            onValueChange = { passwordInput = it },
                            label = { Text("Password") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = { viewModel.pairWithAccountLogin(previewUrl, emailInput, passwordInput, deviceNameInput) },
                            enabled = !isBusy && previewUrl.isNotBlank() && emailInput.isNotBlank() && passwordInput.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Accedi & Collega")
                        }
                    }
                }
            }
        }

        // Danger Zone: Full Remote Revocation
        OutlinedButton(
            onClick = { showRevokeDialog = true },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Revoca Token sul Server & Reset Associazione")
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun BannerCard(message: String, onDismiss: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) {
                Text("OK")
            }
        }
    }
}

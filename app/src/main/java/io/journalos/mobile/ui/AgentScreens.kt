package io.journalos.mobile.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.journalos.mobile.collectors.CollectorCatalog
import io.journalos.mobile.collectors.CollectorSpec
import io.journalos.mobile.collectors.HealthConnectCollector
import io.journalos.mobile.collectors.SpecialPermissionKind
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("JournalOS Agent") },
                actions = {
                    TextButton(onClick = viewModel::triggerManualSync) {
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
                    icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                    label = { Text("Stato & Sync") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Collector") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.List, contentDescription = null) },
                    label = { Text("Log") },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (!bannerMessage.isNullOrBlank()) {
                BannerCard(message = bannerMessage, onDismiss = viewModel::dismissBanner)
                Spacer(modifier = Modifier.height(8.dp))
            }

            when (selectedTab) {
                0 -> StatusOverviewTab(viewModel)
                1 -> CollectorsConfigTab(viewModel)
                2 -> LogsAndDiagnosticsTab(viewModel)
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

@Composable
private fun CollectorsConfigTab(viewModel: AgentViewModel) {
    val context = LocalContext.current
    val checkpoints by viewModel.checkpoints.collectAsStateWithLifecycle()
    val enabledVersion by viewModel.collectorEnabledVersion.collectAsStateWithLifecycle()
    var permissionRefreshTick by remember { mutableIntStateOf(0) }

    val runtimePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        permissionRefreshTick++
    }

    val healthPermLauncher = rememberLauncherForActivityResult(
        contract = PermissionController.createRequestPermissionResultContract(),
    ) {
        permissionRefreshTick++
    }

    val checkpointMap: Map<String, CollectorCheckpointEntity> = remember(checkpoints) {
        checkpoints.associateBy { it.collectorId }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(CollectorCatalog.ALL_SPECS, key = { it.id }) { spec ->
            val enabled = remember(enabledVersion, spec.id) { viewModel.isCollectorEnabled(spec.id) }
            val permitted = remember(permissionRefreshTick, spec.id) {
                CollectorCatalog.isSpecPermitted(context, spec)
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

private fun requestPermissionForSpec(
    context: Context,
    spec: CollectorSpec,
    launchRuntime: (List<String>) -> Unit,
    launchHealth: () -> Unit,
) {
    when (spec.specialPermission) {
        SpecialPermissionKind.USAGE_STATS -> {
            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        SpecialPermissionKind.NOTIFICATION_LISTENER -> {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        SpecialPermissionKind.HEALTH_CONNECT -> {
            if (HealthConnectCollector.isAvailable(context)) {
                launchHealth()
            }
        }
        SpecialPermissionKind.NONE -> {
            if (spec.runtimePermissions.isNotEmpty()) {
                launchRuntime(spec.runtimePermissions)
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

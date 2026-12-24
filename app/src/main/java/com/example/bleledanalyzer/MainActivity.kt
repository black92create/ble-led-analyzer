package com.example.bleledanalyzer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var bleManager: BleManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        bleManager = BleManager(applicationContext)

        setContent {
            BleLedAnalyzerTheme {
                BleLedAnalyzerApp(bleManager = bleManager)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        bleManager.cleanup()
    }
}

@Composable
private fun BleLedAnalyzerTheme(content: @Composable () -> Unit) {
    val colorScheme = darkColorScheme(
        primary = Color(0xFF4FC3F7),
        onPrimary = Color(0xFF00202E),
        secondary = Color(0xFF81C784),
        onSecondary = Color(0xFF062109),
        background = Color(0xFF101318),
        onBackground = Color(0xFFE6EAF0),
        surface = Color(0xFF181C24),
        onSurface = Color(0xFFE6EAF0),
        surfaceVariant = Color(0xFF232934),
        onSurfaceVariant = Color(0xFFB3BCC9),
        error = Color(0xFFEF5350)
    )
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}

@Composable
private fun BleLedAnalyzerApp(bleManager: BleManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    var hexInput by remember { mutableStateOf("") }
    // 書込方式: 0=自動, 1=WRITE_TYPE_NO_RESPONSE, 2=WRITE_TYPE_DEFAULT
    var writeTypeMode by remember { mutableIntStateOf(0) }
    var selectedDeviceAddress by remember { mutableStateOf<String?>(null) }
    var selectedCharKey by remember { mutableStateOf<String?>(null) }
    var hciResult by remember { mutableStateOf<HciParseResult?>(null) }
    var isParsingHci by remember { mutableStateOf(false) }

    val isScanning by bleManager.isScanning.collectAsState()
    val scannedDevices by bleManager.scannedDevices.collectAsState()
    val connectedDevices by bleManager.connectedDevices.collectAsState()
    val logs by bleManager.logs.collectAsState()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val denied = results.filterValues { !it }.keys
        if (denied.isEmpty()) {
            bleManager.appendLog("PERM", "Bluetooth関連権限が許可されました")
        } else {
            bleManager.appendLog("PERM", "未許可の権限: ${denied.joinToString(", ")}")
        }
    }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            isParsingHci = true
            scope.launch {
                val parsed = withContext(Dispatchers.IO) {
                    HciLogParser.parseUri(context, uri)
                }
                hciResult = parsed
                isParsingHci = false
                if (parsed.error != null) {
                    bleManager.appendLog("HCI", "解析失敗: ${parsed.error}")
                } else {
                    bleManager.appendLog(
                        "HCI",
                        "抽出完了: ${parsed.commands.size}件 (${parsed.sourceName})"
                    )
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!bleManager.hasScanPermission() || !bleManager.hasConnectPermission()) {
            permissionLauncher.launch(bleManager.requiredPermissions())
        }
    }

    LaunchedEffect(connectedDevices) {
        if (selectedDeviceAddress != null && connectedDevices.none { it.address == selectedDeviceAddress }) {
            selectedDeviceAddress = connectedDevices.firstOrNull()?.address
            selectedCharKey = null
        } else if (selectedDeviceAddress == null && connectedDevices.isNotEmpty()) {
            selectedDeviceAddress = connectedDevices.first().address
        }
        val activeDevice = connectedDevices.find { it.address == selectedDeviceAddress }
        if (activeDevice?.characteristics?.none { it.isWritable && it.key == selectedCharKey } != false) {
            selectedCharKey = null
        }
    }

    val tabTitles = listOf("スキャン/接続", "GATT/送信", "HCIログ解析")
    val tabBadges = listOf("BLE", "TX", "HCI")

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .padding(top = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "BLE LED Analyzer 1.5",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = tabTitles[selectedTab],
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = "接続 ${connectedDevices.size}/${BleManager.MAX_CONNECTIONS}",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (connectedDevices.isNotEmpty()) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                tabTitles.forEachIndexed { index, title ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = {
                            Text(
                                text = tabBadges[index],
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        },
                        label = {
                            Text(
                                text = title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 11.sp
                            )
                        }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            when (selectedTab) {
                0 -> ScanConnectTab(
                    isScanning = isScanning,
                    status = bleManager.scanStatus.collectAsState().value,
                    scannedDevices = scannedDevices,
                    connectedAddresses = connectedDevices.map { it.address }.toSet(),
                    onStartScan = {
                        if (!bleManager.hasScanPermission() || !bleManager.hasConnectPermission()) {
                            permissionLauncher.launch(bleManager.requiredPermissions())
                        } else {
                            bleManager.startScan()
                        }
                    },
                    onStopScan = { bleManager.stopScan() },
                    onClearScanResults = { bleManager.clearScanResults() },
                    onConnect = { address -> bleManager.connect(address) },
                    onDisconnect = { address -> bleManager.disconnect(address) },
                    onDisconnectAll = { bleManager.disconnectAll() }
                )

                1 -> GattSendTab(
                    bleManager = bleManager,
                    connectedDevices = connectedDevices,
                    selectedDeviceAddress = selectedDeviceAddress,
                    selectedCharKey = selectedCharKey,
                    hexInput = hexInput,
                    writeTypeMode = writeTypeMode,
                    logs = logs,
                    onSelectDevice = { address ->
                        selectedDeviceAddress = address
                        selectedCharKey = null
                    },
                    onSelectChar = { key -> selectedCharKey = key },
                    onHexInputChange = { hexInput = it },
                    onWriteTypeModeChange = { writeTypeMode = it },
                    onSendSelected = {
                        val addr = selectedDeviceAddress
                        val key = selectedCharKey
                        if (addr != null && key != null) {
                            val parts = key.split("|")
                            if (parts.size == 2) {
                                bleManager.writeHex(
                                    addr, parts[0], parts[1], hexInput,
                                    preferredWriteType = if (writeTypeMode == 0) null else writeTypeMode
                                )
                            }
                        } else {
                            bleManager.appendLog("ERR", "送信先デバイスとCharacteristicを選択してください")
                        }
                    },
                    onClearLogs = { bleManager.clearLogs() }
                )

                2 -> HciParserTab(
                    result = hciResult,
                    isParsing = isParsingHci,
                    onPickFile = {
                        openDocLauncher.launch(
                            arrayOf(
                                "application/zip",
                                "application/x-zip-compressed",
                                "application/octet-stream",
                                "*/*"
                            )
                        )
                    },
                    onSelectCommand = { cmd ->
                        if (cmd.payloadHex.isNotBlank()) {
                            hexInput = cmd.payloadHex
                            selectedCharKey = null
                            bleManager.appendLog(
                                "HCI",
                                "タブ2へセット: ${cmd.handleHex} -> ${cmd.payloadHex}"
                            )
                            selectedTab = 1
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun ScanConnectTab(
    isScanning: Boolean,
    status: String,
    scannedDevices: List<ScannedDevice>,
    connectedAddresses: Set<String>,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onClearScanResults: () -> Unit,
    onConnect: (String) -> Unit,
    onDisconnect: (String) -> Unit,
    onDisconnectAll: () -> Unit
) {
    // Unknownは数が多くて一覧が埋まるので、初期状態では隠す。
    // ただしLED候補・接続中のものはUnknownでも表示する。
    var showUnknown by remember { mutableStateOf(false) }
    val visibleDevices = scannedDevices.filter { device ->
        showUnknown || !device.isUnknown || device.isTargetCandidate ||
            connectedAddresses.contains(device.address)
    }
    val hiddenUnknownCount = scannedDevices.size - visibleDevices.size
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { if (isScanning) onStopScan() else onStartScan() },
                modifier = Modifier.weight(1f),
                colors = if (isScanning) {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.buttonColors()
                }
            ) {
                Text(if (isScanning) "スキャン停止" else "BLEスキャン開始")
            }

            OutlinedButton(
                onClick = onClearScanResults,
                enabled = scannedDevices.isNotEmpty() || isScanning
            ) {
                Text("一覧消去")
            }

            OutlinedButton(
                onClick = onDisconnectAll,
                enabled = connectedAddresses.isNotEmpty()
            ) {
                Text("全切断")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "検出 ${scannedDevices.size}件  /  LED候補 ${scannedDevices.count { it.isTargetCandidate }}件" +
                    if (hiddenUnknownCount > 0) "  /  Unknown ${hiddenUnknownCount}件を非表示" else "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "Unknownも表示",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(4.dp))
            Switch(
                checked = showUnknown,
                onCheckedChange = { showUnknown = it }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        if (visibleDevices.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = when {
                        isScanning -> "周囲の機器を探しています…"
                        scannedDevices.isNotEmpty() ->
                            "名前のある機器・LED候補は見つかりませんでした。\nUnknown ${hiddenUnknownCount}件は「Unknownも表示」で見られます"
                        else -> "「BLEスキャン開始」を押してください"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                items(visibleDevices, key = { it.address }) { device ->
                    val isConnected = connectedAddresses.contains(device.address)
                    val canConnectMore = connectedAddresses.size < BleManager.MAX_CONNECTIONS

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isConnected) {
                                Color(0xFF1A2D24)
                            } else {
                                MaterialTheme.colorScheme.surface
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = device.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (device.isTargetCandidate) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                                            shape = RoundedCornerShape(4.dp)
                                        ) {
                                            Text(
                                                text = when {
                                                    device.name.startsWith("ATW-PDL", true) -> "上段候補"
                                                    device.isUnknown -> "LED候補"
                                                    else -> "候補"
                                                },
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${device.address}  |  RSSI: ${device.rssi} dBm",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (device.serviceUuids.isNotEmpty()) {
                                    Text(
                                        text = "Service: " + device.serviceUuids
                                            .joinToString(", ") { shortServiceLabel(it) },
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            if (isConnected) {
                                OutlinedButton(onClick = { onDisconnect(device.address) }) {
                                    Text("切断")
                                }
                            } else {
                                Button(
                                    onClick = { onConnect(device.address) },
                                    enabled = canConnectMore
                                ) {
                                    Text("接続")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GattSendTab(
    bleManager: BleManager,
    connectedDevices: List<ConnectedDeviceInfo>,
    selectedDeviceAddress: String?,
    selectedCharKey: String?,
    hexInput: String,
    writeTypeMode: Int,
    logs: List<LogEntry>,
    onSelectDevice: (String) -> Unit,
    onSelectChar: (String) -> Unit,
    onHexInputChange: (String) -> Unit,
    onWriteTypeModeChange: (Int) -> Unit,
    onSendSelected: () -> Unit,
    onClearLogs: () -> Unit
) {
    val activeDevice = connectedDevices.find { it.address == selectedDeviceAddress }
    val destination = activeDevice?.characteristics?.singleOrNull { it.key == selectedCharKey && it.isWritable }
    var confirming by remember(activeDevice?.address, destination, hexInput) { mutableStateOf(false) }
    if (confirming && activeDevice != null && destination != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("この機器に送信しますか？") },
            text = {
                LazyColumn {
                    item { Text("${activeDevice.name}\n${activeDevice.address}\n\nService\n${destination.serviceUuid}\nCharacteristic\n${destination.charUuid}\n\n書込方式: " + when (writeTypeMode) { 1 -> "応答なし (NO_RSP)"; 2 -> "応答あり (WRITE)"; else -> "自動" } + "\n\nHex\n$hexInput") }
                }
            },
            confirmButton = { TextButton(onClick = { confirming = false; onSendSelected() }) { Text("送信") } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("キャンセル") } }
        )
    }

    val logListState = rememberLazyListState()

    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) {
            logListState.animateScrollToItem(logs.size - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        OutlinedTextField(
            value = hexInput,
            onValueChange = onHexInputChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("送信Hexコマンド（例: 7E 00 04 F0 00 01 FF 00 EF）") },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
        )

        Spacer(modifier = Modifier.height(8.dp))

        // 書込方式セレクタ（切り分け用）
        Text(
            text = "書込方式",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(0 to "自動", 1 to "応答なし", 2 to "応答あり").forEach { (mode, label) ->
                if (writeTypeMode == mode) {
                    Button(
                        onClick = { onWriteTypeModeChange(mode) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                    ) { Text(label, maxLines = 1) }
                } else {
                    OutlinedButton(
                        onClick = { onWriteTypeModeChange(mode) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                    ) { Text(label, maxLines = 1) }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // プリセット（Hex欄に入れるだけ。自動送信しない）
        val presetGroups = listOf(
            "ELK形式" to listOf(
                "白" to "7E 00 05 03 FF FF FF 00 EF",
                "青" to "7E 00 05 03 00 00 FF 00 EF",
                "赤" to "7E 00 05 03 FF 00 00 00 EF",
                "OFF" to "7E 00 04 00 00 00 FF 00 EF",
                "ON" to "7E 00 04 F0 00 01 FF 00 EF"
            ),
            "LED LAMP形式" to listOf(
                "白" to "7E FF 05 03 FF FF FF FF EF",
                "青" to "7E FF 05 03 00 00 FF FF EF",
                "赤" to "7E FF 05 03 FF 00 00 FF EF",
                "OFF" to "7E FF 04 00 FF FF FF FF EF",
                "ON" to "7E FF 04 01 FF FF FF FF EF"
            )
        )
        presetGroups.forEach { (groupLabel, presets) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = groupLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(72.dp)
                )
                presets.forEach { (label, hex) ->
                    OutlinedButton(
                        onClick = { onHexInputChange(hex) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp)
                    ) { Text(label, maxLines = 1, fontSize = 12.sp) }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { confirming = true },
                modifier = Modifier.weight(1f),
                enabled = destination != null && hexInput.isNotBlank()
            ) {
                Text("送信先を確認", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = "接続中デバイス / 書込可能Characteristic",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(6.dp))

        if (connectedDevices.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Text(
                    text = "接続中のデバイスがありません。「スキャン/接続」タブから接続してください。",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.45f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(connectedDevices, key = { it.address }) { dev ->
                    val isSelected = dev.address == selectedDeviceAddress
                    val writableChars = dev.characteristics.filter { it.isWritable }

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectDevice(dev.address) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.surfaceVariant
                            } else {
                                MaterialTheme.colorScheme.surface
                            }
                        )
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${dev.name} (${dev.address})",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = dev.stateText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }

                            if (isSelected && writableChars.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                writableChars.forEach { ch ->
                                    val chSelected = ch.key == selectedCharKey
                                    val modeLabel = buildString {
                                        if (ch.supportsWrite) append("W ")
                                        if (ch.supportsWriteNoResponse) append("NR")
                                    }.trim()
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 2.dp)
                                            .clickable { onSelectChar(ch.key) },
                                        color = if (chSelected) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                                        } else {
                                            MaterialTheme.colorScheme.background
                                        },
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "SVC: ${bleManager.shortUuidLabel(ch.serviceUuid)}",
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Text(
                                                    text = "CHR: ${ch.charUuid}",
                                                    fontSize = 11.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = if (chSelected) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurface
                                                    },
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "[$modeLabel]",
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.secondary
                                            )
                                        }
                                    }
                                }
                            } else if (isSelected && dev.servicesDiscovered && writableChars.isEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "書き込み可能なCharacteristicが見つかりませんでした",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        if (activeDevice != null && selectedCharKey == null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "上のリストから書き込み可能Characteristicをタップしてください",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "通信ログ（直近${BleManager.MAX_LOGS}件 / 現在${logs.size}件）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = onClearLogs) {
                Text("クリア")
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.55f),
            color = Color(0xFF0A0D12),
            shape = RoundedCornerShape(8.dp)
        ) {
            if (logs.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "ログはまだありません",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    state = logListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    items(logs) { entry ->
                        Text(
                            text = "${entry.timestamp} [${entry.tag}] ${entry.message}",
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            fontFamily = FontFamily.Monospace,
                            color = when (entry.tag) {
                                "TX", "BCAST" -> Color(0xFF4FC3F7)
                                "TX-CB" -> Color(0xFF81C784)
                                "ERR", "TX-FAIL", "TIMEOUT" -> Color(0xFFEF5350)
                                "HCI" -> Color(0xFFFFB74D)
                                else -> Color(0xFFD0D7E2)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HciParserTab(
    result: HciParseResult?,
    isParsing: Boolean,
    onPickFile: () -> Unit,
    onSelectCommand: (AttWriteCommand) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Button(
            onClick = onPickFile,
            modifier = Modifier.fillMaxWidth(),
            enabled = !isParsing
        ) {
            Text("バグレポートZIP / btsnoop_hci.log を開く")
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (isParsing) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                CircularProgressIndicator(modifier = Modifier.height(20.dp).width(20.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
                Text("btsnoop_hci.log を解析中...")
            }
        }

        result?.let { parsed ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "ソース: ${parsed.sourceName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (parsed.error != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = parsed.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "抽出件数: ${parsed.commands.size}件（タップでタブ2のHex欄にセット）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (parsed.commands.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 8.dp)
                ) {
                    items(parsed.commands, key = { it.index }) { cmd ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectCommand(cmd) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "#${cmd.index}  ${cmd.opcodeName}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "Handle: ${cmd.handleHex}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = cmd.payloadHex.ifBlank { "(empty payload)" },
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        } ?: run {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Androidバグレポート（.zip）または btsnoop_hci.log を選択すると\nHost -> Controller の ATT Write (0x12 / 0x52) を抽出します。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 0000fff0-0000-1000-8000-00805f9b34fb のような標準UUIDを 0xFFF0 と短く表示する */
private fun shortServiceLabel(uuid: String): String {
    val lower = uuid.lowercase()
    return if (lower.startsWith("0000") && lower.endsWith("-0000-1000-8000-00805f9b34fb")) {
        "0x" + lower.substring(4, 8).uppercase()
    } else {
        uuid.take(8).uppercase()
    }
}

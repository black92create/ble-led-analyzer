package com.example.bleledanalyzer

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

data class ScannedDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val isTargetCandidate: Boolean,
    val serviceUuids: List<String> = emptyList(),
    val lastSeenMs: Long = 0L
) {
    val isUnknown: Boolean get() = name.equals("Unknown", ignoreCase = true)
}

data class GattCharInfo(
    val serviceUuid: String,
    val charUuid: String,
    val properties: Int,
    val isWritable: Boolean,
    val supportsWrite: Boolean,
    val supportsWriteNoResponse: Boolean
) {
    val key: String get() = "$serviceUuid|$charUuid"
}

data class ConnectedDeviceInfo(
    val address: String,
    val name: String,
    val stateText: String,
    val servicesDiscovered: Boolean,
    val characteristics: List<GattCharInfo>
)

data class LogEntry(
    val timestamp: String,
    val tag: String,
    val message: String
)

private data class WriteRequest(
    val serviceUuid: UUID,
    val charUuid: UUID,
    val payload: ByteArray,
    val preferredWriteType: Int? = null
)

class BleManager(private val context: Context) {

    companion object {
        const val MAX_CONNECTIONS = 4
        const val MAX_LOGS = 100
        private const val WRITE_TIMEOUT_MS = 3000L
        private const val SCAN_DURATION_MS = 20_000L
        private const val STALE_AFTER_MS = 15_000L
        private const val PRUNE_INTERVAL_MS = 2_000L

        // よくあるLEDコントローラーのサービスUUID（短縮形）。
        // 名前がUnknownでも、これがあれば候補として拾う。
        private val TARGET_SERVICE_SHORT_UUIDS = setOf(
            "FFF0", "FFE0", "FFE5", "FFD5", "FFF5", "18F0", "AE00"
        )

        private val TARGET_KEYWORDS = listOf(
            "led lamp", "ledlamp", "ledcar", "led dmx", "leddmx", "atw-pdl", "elk-", "elk~",
            "colourful led",
            "colorful led",
            "colourful",
            "colorful",
            "dmx",
            "lotus lantern",
            "胖灯莱",
            "氛围灯"
        )
    }

    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val scannedMap = ConcurrentHashMap<String, ScannedDevice>()
    private val connectedGatts = ConcurrentHashMap<String, BluetoothGatt>()
    private val deviceNames = ConcurrentHashMap<String, String>()
    private val deviceInfoMap = ConcurrentHashMap<String, ConnectedDeviceInfo>()
    private val writeQueues = ConcurrentHashMap<String, LinkedBlockingQueue<WriteRequest>>()
    private val isWritingMap = ConcurrentHashMap<String, AtomicBoolean>()
    private val writeTimeoutRunnables = ConcurrentHashMap<String, Runnable>()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _scannedDevices = MutableStateFlow<List<ScannedDevice>>(emptyList())
    val scannedDevices: StateFlow<List<ScannedDevice>> = _scannedDevices.asStateFlow()

    private val _connectedDevices = MutableStateFlow<List<ConnectedDeviceInfo>>(emptyList())
    val connectedDevices: StateFlow<List<ConnectedDeviceInfo>> = _connectedDevices.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    private val stopTimedScan = Runnable { stopScan() }

    // 検索中、一定時間見えなくなった未接続デバイスを一覧から外す
    private val pruneStaleResults = object : Runnable {
        override fun run() {
            if (!_isScanning.value) return
            val cutoff = System.currentTimeMillis() - STALE_AFTER_MS
            var changed = false
            scannedMap.values.toList().forEach { device ->
                val connected = deviceInfoMap.containsKey(device.address) ||
                    connectedGatts.containsKey(device.address)
                if (!connected && device.lastSeenMs in 1 until cutoff) {
                    scannedMap.remove(device.address)
                    changed = true
                }
            }
            if (changed) publishScannedDevices()
            mainHandler.postDelayed(this, PRUNE_INTERVAL_MS)
        }
    }
    private val _scanStatus = MutableStateFlow("ライトの電源を入れ、専用アプリの接続を切ってください")
    val scanStatus = _scanStatus.asStateFlow()

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (result in results) {
                handleScanResult(result)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            _isScanning.value = false
            mainHandler.removeCallbacks(stopTimedScan)
            mainHandler.removeCallbacks(pruneStaleResults)
            _scanStatus.value = "検索失敗 ($errorCode) ・少し待って再試行してください"
            appendLog("SCAN", "スキャン失敗 (errorCode=$errorCode)")
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResult(result: ScanResult) {
        if (!_isScanning.value) return
        val device = result.device ?: return
        val address = device.address ?: return
        val rawName = if (hasConnectPermission()) {
            try {
                result.scanRecord?.deviceName?.takeIf { it.isNotBlank() && !it.equals("Unknown", true) } ?: device.name
            } catch (_: SecurityException) {
                result.scanRecord?.deviceName
            }
        } else {
            result.scanRecord?.deviceName
        }
        val displayName = rawName?.takeIf { it.isNotBlank() } ?: "Unknown"
        val lowerName = displayName.lowercase(Locale.ROOT)
        val nameIsTarget = TARGET_KEYWORDS.any { lowerName.contains(it) }

        val advertisedServices = result.scanRecord?.serviceUuids
            ?.map { it.uuid.toString() }
            .orEmpty()
        val serviceIsTarget = advertisedServices.any { uuid ->
            shortUuidLabel(uuid).removePrefix("0x") in TARGET_SERVICE_SHORT_UUIDS
        }

        val existing = scannedMap[address]
        val finalName = if (displayName == "Unknown" && existing != null && existing.name != "Unknown") {
            existing.name
        } else {
            displayName
        }
        val mergedServices = (existing?.serviceUuids.orEmpty() + advertisedServices)
            .distinct()

        scannedMap[address] = ScannedDevice(
            address = address,
            name = finalName,
            rssi = result.rssi,
            isTargetCandidate = nameIsTarget || serviceIsTarget ||
                (existing?.isTargetCandidate == true),
            serviceUuids = mergedServices,
            lastSeenMs = System.currentTimeMillis()
        )
        publishScannedDevices()
    }

    private fun discardUnconnectedResults() {
        scannedMap.keys.toList().forEach { address ->
            if (!deviceInfoMap.containsKey(address) && !connectedGatts.containsKey(address)) {
                scannedMap.remove(address)
            }
        }
        publishScannedDevices()
    }

    /**
     * 一覧のリセット。検索中でも押せるよう、先に検索を止めてから
     * 未接続の検出結果を全部消す。接続中の機器だけ残す。
     */
    fun clearScanResults() {
        if (_isScanning.value) stopScan()
        discardUnconnectedResults()
        _scanStatus.value = if (scannedMap.isEmpty()) "一覧を消去しました"
            else "接続中の機器を残して一覧を消去しました"
        appendLog("SCAN", "検出結果の一覧を消去しました（残り ${scannedMap.size}件）")
    }

    private fun publishScannedDevices() {
        val sorted = scannedMap.values.sortedWith(
            compareByDescending<ScannedDevice> { it.isTargetCandidate }
                .thenBy { it.isUnknown }
                .thenByDescending { it.rssi }
        )
        _scannedDevices.value = sorted
    }

    private fun publishConnectedDevices() {
        _connectedDevices.value = deviceInfoMap.values.sortedBy { it.address }
    }

    fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan() {
        if (!hasScanPermission()) {
            appendLog("PERM", "スキャン権限がありません")
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            _scanStatus.value = "Bluetoothが無効か非対応です"
            appendLog("BLE", "Bluetoothが無効か非対応です")
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            _scanStatus.value = "BLEスキャナーを取得できません"
            appendLog("BLE", "BLEスキャナーを取得できません")
            return
        }
        if (_isScanning.value) {
            return
        }

        discardUnconnectedResults()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            scanner.startScan(null, settings, scanCallback)
            _isScanning.value = true
            _scanStatus.value = "検索中 ・20秒で自動停止します"
            mainHandler.postDelayed(stopTimedScan, SCAN_DURATION_MS)
            mainHandler.removeCallbacks(pruneStaleResults)
            mainHandler.postDelayed(pruneStaleResults, PRUNE_INTERVAL_MS)
            appendLog("SCAN", "BLEスキャンを開始しました")
        } catch (e: SecurityException) {
            _isScanning.value = false
            _scanStatus.value = "スキャン開始で権限エラー: ${e.message}"
            appendLog("PERM", "スキャン開始で権限エラー: ${e.message}")
        } catch (e: Exception) {
            _isScanning.value = false
            _scanStatus.value = "スキャン開始エラー: ${e.message}"
            appendLog("SCAN", "スキャン開始エラー: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        if (!_isScanning.value) return
        mainHandler.removeCallbacks(stopTimedScan)
        mainHandler.removeCallbacks(pruneStaleResults)
        try {
            val scanner = bluetoothAdapter?.bluetoothLeScanner
            if (hasScanPermission()) {
                scanner?.stopScan(scanCallback)
            }
        } catch (e: Exception) {
            appendLog("SCAN", "スキャン停止エラー: ${e.message}")
        } finally {
            _isScanning.value = false
            _scanStatus.value = if (scannedMap.isEmpty()) "検出なし ・電源と他アプリの接続を確認してください"
                else "検索完了 ・再検索すると一覧が更新されます"
            appendLog("SCAN", "スキャン停止 ・検出 ${scannedMap.size}件")
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String) {
        if (!hasConnectPermission()) {
            appendLog("PERM", "接続権限がありません")
            return
        }
        if (connectedGatts.containsKey(address)) {
            appendLog("GATT", "既に接続済みです: $address")
            return
        }
        if (connectedGatts.size >= MAX_CONNECTIONS) {
            appendLog("GATT", "同時接続上限（${MAX_CONNECTIONS}台）に達しています")
            return
        }
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            appendLog("BLE", "Bluetoothが無効です")
            return
        }

        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            appendLog("GATT", "不正なアドレス: $address")
            return
        }

        val displayName = scannedMap[address]?.name ?: try {
            device.name?.takeIf { it.isNotBlank() } ?: "Unknown"
        } catch (_: SecurityException) {
            "Unknown"
        }
        deviceNames[address] = displayName
        writeQueues[address] = LinkedBlockingQueue()
        isWritingMap[address] = AtomicBoolean(false)

        deviceInfoMap[address] = ConnectedDeviceInfo(
            address = address,
            name = displayName,
            stateText = "接続中...",
            servicesDiscovered = false,
            characteristics = emptyList()
        )
        publishConnectedDevices()

        try {
            val gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (gatt != null) {
                connectedGatts[address] = gatt
                appendLog("GATT", "接続要求送信: $displayName ($address)")
            } else {
                cleanupDevice(address)
                appendLog("GATT", "connectGatt が null を返しました: $address")
            }
        } catch (e: SecurityException) {
            cleanupDevice(address)
            appendLog("PERM", "接続で権限エラー: ${e.message}")
        } catch (e: Exception) {
            cleanupDevice(address)
            appendLog("GATT", "接続エラー ($address): ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect(address: String) {
        val gatt = connectedGatts[address]
        if (gatt == null) {
            cleanupDevice(address)
            return
        }
        appendLog("GATT", "切断要求: ${deviceNames[address] ?: address} ($address)")
        try {
            if (hasConnectPermission()) {
                gatt.disconnect()
                gatt.close()
            }
        } catch (e: Exception) {
            appendLog("GATT", "切断エラー ($address): ${e.message}")
        } finally {
            cleanupDevice(address)
        }
    }

    fun disconnectAll() {
        val addresses = connectedGatts.keys.toList()
        for (addr in addresses) {
            disconnect(addr)
        }
    }

    private fun cleanupDevice(address: String) {
        cancelWriteTimeout(address)
        connectedGatts.remove(address)
        deviceInfoMap.remove(address)
        writeQueues.remove(address)?.clear()
        isWritingMap.remove(address)
        publishConnectedDevices()
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val address = gatt.device.address
            val name = deviceNames[address] ?: address

            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    appendLog("GATT", "接続完了: $name ($address), status=$status")
                    deviceInfoMap[address] = ConnectedDeviceInfo(
                        address = address,
                        name = name,
                        stateText = "サービス探索中...",
                        servicesDiscovered = false,
                        characteristics = emptyList()
                    )
                    publishConnectedDevices()
                    try {
                        if (hasConnectPermission()) {
                            gatt.discoverServices()
                        }
                    } catch (e: Exception) {
                        appendLog("GATT", "discoverServices 失敗 ($address): ${e.message}")
                    }
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    appendLog("GATT", "切断されました: $name ($address), status=$status")
                    try {
                        if (hasConnectPermission()) {
                            gatt.close()
                        }
                    } catch (_: Exception) {
                    }
                    cleanupDevice(address)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val address = gatt.device.address
            val name = deviceNames[address] ?: address

            if (status != BluetoothGatt.GATT_SUCCESS) {
                appendLog("GATT", "サービス探索失敗: $name (status=$status)")
                deviceInfoMap[address] = ConnectedDeviceInfo(
                    address = address,
                    name = name,
                    stateText = "探索失敗 ($status)",
                    servicesDiscovered = false,
                    characteristics = emptyList()
                )
                publishConnectedDevices()
                return
            }

            val chars = mutableListOf<GattCharInfo>()
            for (service in gatt.services) {
                val svcUuid = service.uuid.toString()
                for (characteristic in service.characteristics) {
                    val props = characteristic.properties
                    val canWrite = (props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                    val canWriteNoRsp =
                        (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    chars.add(
                        GattCharInfo(
                            serviceUuid = svcUuid,
                            charUuid = characteristic.uuid.toString(),
                            properties = props,
                            isWritable = canWrite || canWriteNoRsp,
                            supportsWrite = canWrite,
                            supportsWriteNoResponse = canWriteNoRsp
                        )
                    )
                }
            }

            val writableCount = chars.count { it.isWritable }
            deviceInfoMap[address] = ConnectedDeviceInfo(
                address = address,
                name = name,
                stateText = "接続済み (書込可: $writableCount/${chars.size})",
                servicesDiscovered = true,
                characteristics = chars
            )
            publishConnectedDevices()
            appendLog("GATT", "サービス探索完了: $name (全${chars.size}件 / 書込可${writableCount}件)")
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val address = gatt.device.address
            cancelWriteTimeout(address)
            val shortUuid = shortUuidLabel(characteristic.uuid.toString())
            val statusLabel = if (status == BluetoothGatt.GATT_SUCCESS) "OK" else "ERR($status)"
            appendLog("TX-CB", "$address [$shortUuid] write -> $statusLabel")
            isWritingMap[address]?.set(false)
            processNextWrite(address)
        }
    }

    fun writeHex(
        address: String,
        serviceUuidStr: String,
        charUuidStr: String,
        hexInput: String,
        preferredWriteType: Int? = null
    ): Boolean {
        val payload = parseHexString(hexInput)
        if (payload == null || payload.isEmpty()) {
            appendLog("ERR", "不正なHex文字列です: \"$hexInput\"")
            return false
        }
        if (!connectedGatts.containsKey(address)) {
            appendLog("ERR", "デバイスが未接続です: $address")
            return false
        }
        val serviceUuid = try {
            UUID.fromString(serviceUuidStr)
        } catch (_: IllegalArgumentException) {
            appendLog("ERR", "不正なService UUID: $serviceUuidStr")
            return false
        }
        val charUuid = try {
            UUID.fromString(charUuidStr)
        } catch (_: IllegalArgumentException) {
            appendLog("ERR", "不正なCharacteristic UUID: $charUuidStr")
            return false
        }

        val queue = writeQueues.getOrPut(address) { LinkedBlockingQueue() }
        queue.offer(WriteRequest(serviceUuid, charUuid, payload, preferredWriteType))
        appendLog("QUEUE", "$address [${shortUuidLabel(charUuidStr)}] キュー追加: ${bytesToHex(payload)}")
        processNextWrite(address)
        return true
    }

    fun broadcastWriteHex(hexInput: String): Int {
        val payload = parseHexString(hexInput)
        if (payload == null || payload.isEmpty()) {
            appendLog("ERR", "不正なHex文字列です: \"$hexInput\"")
            return 0
        }
        val devices = _connectedDevices.value
        if (devices.isEmpty()) {
            appendLog("ERR", "接続中のデバイスがありません")
            return 0
        }

        var count = 0
        for (device in devices) {
            val writableChars = device.characteristics.filter { it.isWritable }
            val queue = writeQueues.getOrPut(device.address) { LinkedBlockingQueue() }
            for (charInfo in writableChars) {
                try {
                    queue.offer(
                        WriteRequest(
                            serviceUuid = UUID.fromString(charInfo.serviceUuid),
                            charUuid = UUID.fromString(charInfo.charUuid),
                            payload = payload
                        )
                    )
                    count++
                } catch (_: IllegalArgumentException) {
                }
            }
            processNextWrite(device.address)
        }

        appendLog("BCAST", "一斉送信キュー登録: ${count}件 -> ${bytesToHex(payload)}")
        return count
    }

    @SuppressLint("MissingPermission")
    private fun processNextWrite(address: String) {
        val gatt = connectedGatts[address] ?: return
        val queue = writeQueues[address] ?: return
        val writingFlag = isWritingMap.getOrPut(address) { AtomicBoolean(false) }

        if (!writingFlag.compareAndSet(false, true)) {
            return
        }

        val request = queue.poll()
        if (request == null) {
            writingFlag.set(false)
            return
        }

        if (!hasConnectPermission()) {
            appendLog("PERM", "送信権限がありません ($address)")
            writingFlag.set(false)
            return
        }

        val characteristic = gatt.getService(request.serviceUuid)?.getCharacteristic(request.charUuid)
        if (characteristic == null) {
            appendLog("ERR", "Characteristic未発見: $address [${shortUuidLabel(request.charUuid.toString())}]")
            writingFlag.set(false)
            processNextWrite(address)
            return
        }

        val props = characteristic.properties
        val writeType = request.preferredWriteType ?: when {
            (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0 ->
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else ->
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }

        val initiated = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val code = gatt.writeCharacteristic(characteristic, request.payload, writeType)
                code == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    characteristic.writeType = writeType
                    characteristic.value = request.payload
                    gatt.writeCharacteristic(characteristic)
                }
            }
        } catch (e: SecurityException) {
            appendLog("PERM", "送信で権限エラー: ${e.message}")
            false
        } catch (e: Exception) {
            appendLog("ERR", "送信例外 ($address): ${e.message}")
            false
        }

        val typeLabel = if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) "NO_RSP" else "WRITE"
        if (initiated) {
            appendLog(
                "TX",
                "$address [${shortUuidLabel(request.charUuid.toString())}] ($typeLabel) ${bytesToHex(request.payload)}"
            )
            scheduleWriteTimeout(address)
        } else {
            appendLog(
                "TX-FAIL",
                "$address [${shortUuidLabel(request.charUuid.toString())}] 送信開始失敗"
            )
            writingFlag.set(false)
            processNextWrite(address)
        }
    }

    private fun scheduleWriteTimeout(address: String) {
        cancelWriteTimeout(address)
        val runnable = Runnable {
            if (isWritingMap[address]?.compareAndSet(true, false) == true) {
                appendLog("TIMEOUT", "$address 書き込みコールバックタイムアウト")
                processNextWrite(address)
            }
        }
        writeTimeoutRunnables[address] = runnable
        mainHandler.postDelayed(runnable, WRITE_TIMEOUT_MS)
    }

    private fun cancelWriteTimeout(address: String) {
        writeTimeoutRunnables.remove(address)?.let {
            mainHandler.removeCallbacks(it)
        }
    }

    fun appendLog(tag: String, message: String) {
        val entry = LogEntry(
            timestamp = synchronized(timeFormat) { timeFormat.format(Date()) },
            tag = tag,
            message = message
        )
        val current = _logs.value
        val updated = if (current.size >= MAX_LOGS) {
            current.subList(current.size - MAX_LOGS + 1, current.size) + entry
        } else {
            current + entry
        }
        _logs.value = updated
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun cleanup() {
        stopScan()
        disconnectAll()
        mainHandler.removeCallbacksAndMessages(null)
    }

    fun parseHexString(input: String): ByteArray? {
        val cleaned = input
            .replace("0x", "", ignoreCase = true)
            .replace("0X", "")
            .replace(Regex("[\\s,:\\-]"), "")
        if (cleaned.isEmpty() || cleaned.length % 2 != 0) return null
        if (!cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null

        val result = ByteArray(cleaned.length / 2)
        for (i in result.indices) {
            val high = cleaned[i * 2].digitToInt(16)
            val low = cleaned[i * 2 + 1].digitToInt(16)
            result[i] = ((high shl 4) or low).toByte()
        }
        return result
    }

    fun bytesToHex(bytes: ByteArray): String {
        return bytes.joinToString(" ") { "%02X".format(it) }
    }

    fun shortUuidLabel(uuid: String): String {
        val lower = uuid.lowercase(Locale.ROOT)
        return if (lower.startsWith("0000") && lower.endsWith("-0000-1000-8000-00805f9b34fb")) {
            "0x${lower.substring(4, 8).uppercase(Locale.ROOT)}"
        } else {
            uuid.take(8).uppercase(Locale.ROOT)
        }
    }
}

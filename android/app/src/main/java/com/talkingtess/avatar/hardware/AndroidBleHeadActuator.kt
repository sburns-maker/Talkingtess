package com.talkingtess.avatar.hardware

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class BleDeviceCandidate(
    val name: String,
    val address: String,
    val rssi: Int,
)

/**
 * Real Android Bluetooth LE (`BluetoothGatt`) transport for the ESP32 dual-MG90S servo head.
 * Uses Nordic UART Service (NUS):
 *  - Service: `6E400001-B5A3-F393-E0A9-E50E24DCCA9E`
 *  - TX (write): `6E400002-B5A3-F393-E0A9-E50E24DCCA9E`
 *  - RX (notify ACK): `6E400003-B5A3-F393-E0A9-E50E24DCCA9E`
 *
 * Includes explicit Android 12+ runtime permission guards, 10s scan timeout, MTU negotiation,
 * ACK telemetry parsing, and exponential-backoff auto-reconnect on link drops.
 */
class AndroidBleHeadActuatorTransport(
    context: Context,
    private val onUnexpectedDisconnect: () -> Unit = {},
) : HeadActuatorTransport {

    companion object {
        private val NUS_SERVICE_UUID = UUID.fromString(Esp32ServoProtocol.NUS_SERVICE_UUID)
        private val NUS_TX_UUID = UUID.fromString(Esp32ServoProtocol.NUS_TX_CHAR_UUID)
        private val NUS_RX_UUID = UUID.fromString(Esp32ServoProtocol.NUS_RX_CHAR_UUID)
        private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val SCAN_TIMEOUT_MS = 10_000L
        private const val MAX_RECONNECT_ATTEMPTS = 6
    }

    private val appContext = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bluetoothManager = runCatching {
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    }.getOrNull()
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val _stateFlow = MutableStateFlow(ActuatorConnectionState.DISCONNECTED)
    val stateFlow: StateFlow<ActuatorConnectionState> = _stateFlow.asStateFlow()

    private val _statusFlow = MutableStateFlow("No ESP32 head connected (app fully functional)")
    val statusFlow: StateFlow<String> = _statusFlow.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<BleDeviceCandidate>>(emptyList())
    val discoveredDevices: StateFlow<List<BleDeviceCandidate>> = _discoveredDevices.asStateFlow()

    private val _lastAck = MutableStateFlow<Esp32Ack?>(null)
    val lastAck: StateFlow<Esp32Ack?> = _lastAck.asStateFlow()

    override val state: ActuatorConnectionState get() = _stateFlow.value
    override val statusText: String get() = _statusFlow.value

    private var gatt: BluetoothGatt? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var userDesiredAddress: String? = null
    private var reconnectAttempt = 0
    private var scanning = false
    private var scanStopRunnable: Runnable? = null
    private var reconnectRunnable: Runnable? = null
    private val rxLineBuffer = StringBuilder()

    fun hasScanPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
    }

    fun hasConnectPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun startScan(): Boolean {
        if (!hasScanPermission()) {
            updateState(ActuatorConnectionState.ERROR, "Bluetooth Scan permission required")
            return false
        }
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            updateState(ActuatorConnectionState.ERROR, "Bluetooth is turned off")
            return false
        }
        val scanner = bt.bluetoothLeScanner ?: run {
            updateState(ActuatorConnectionState.ERROR, "BLE scanner unavailable on this device")
            return false
        }
        stopScan()
        _discoveredDevices.value = emptyList()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(NUS_SERVICE_UUID)).build(),
        )
        return runCatching {
            scanning = true
            updateState(ActuatorConnectionState.SCANNING, "Scanning for MiniTess ESP32…")
            // Use unfiltered scan on Android devices where advertisement packet omits 128-bit UUID,
            // filtering cleanly inside onScanResult by NUS UUID or name prefix.
            scanner.startScan(null, settings, scanCallback)
            scanStopRunnable = Runnable { stopScan() }.also {
                mainHandler.postDelayed(it, SCAN_TIMEOUT_MS)
            }
            TessDiagnostics.record("BLE", "Started scan (filters=${filters.size} NUS + name match)")
            true
        }.onFailure { err ->
            scanning = false
            updateState(ActuatorConnectionState.ERROR, "BLE scan failed: ${err.message}")
            TessDiagnostics.record("BLE-ERR", "Scan failed: ${err.message}")
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        scanStopRunnable?.let { mainHandler.removeCallbacks(it) }
        scanStopRunnable = null
        if (!scanning) return
        scanning = false
        if (hasScanPermission()) {
            runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        }
        if (_stateFlow.value == ActuatorConnectionState.SCANNING) {
            val count = _discoveredDevices.value.size
            updateState(
                ActuatorConnectionState.DISCONNECTED,
                if (count > 0) "Found $count BLE candidate(s)" else "No MiniTess ESP32 found",
            )
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val dev = result?.device ?: return
            val name = runCatching {
                result.scanRecord?.deviceName ?: (if (hasConnectPermission()) dev.name else null)
            }.getOrNull().orEmpty()
            val hasNus = result.scanRecord?.serviceUuids?.any { it.uuid == NUS_SERVICE_UUID } == true
            val nameMatch = name.startsWith("MiniTess", ignoreCase = true) ||
                name.startsWith("TESS", ignoreCase = true)
            if (!hasNus && !nameMatch) return

            val candidate = BleDeviceCandidate(
                name = name.ifBlank { "MiniTess ESP32" },
                address = dev.address,
                rssi = result.rssi,
            )
            val existing = _discoveredDevices.value
            val updated = (existing.filterNot { it.address == candidate.address } + candidate)
                .sortedByDescending { it.rssi }
            _discoveredDevices.value = updated
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            updateState(ActuatorConnectionState.ERROR, "BLE scan error ($errorCode)")
        }
    }

    @SuppressLint("MissingPermission")
    override fun connect(deviceAddress: String): Boolean {
        val clean = deviceAddress.trim()
        if (clean.isEmpty()) return false
        if (!hasConnectPermission()) {
            updateState(ActuatorConnectionState.ERROR, "Bluetooth Connect permission required")
            return false
        }
        val bt = adapter
        if (bt == null || !bt.isEnabled) {
            updateState(ActuatorConnectionState.ERROR, "Bluetooth is disabled")
            return false
        }
        stopScan()
        cancelReconnect()
        userDesiredAddress = clean
        reconnectAttempt = 0
        return connectInternal(clean)
    }

    @SuppressLint("MissingPermission")
    private fun connectInternal(address: String): Boolean {
        if (!hasConnectPermission()) return false
        closeGattOnly()
        val bt = adapter ?: return false
        val device: BluetoothDevice = try {
            bt.getRemoteDevice(address)
        } catch (t: Throwable) {
            updateState(ActuatorConnectionState.ERROR, "Invalid BLE address: $address")
            return false
        }
        updateState(ActuatorConnectionState.CONNECTING, "Connecting to $address…")
        return try {
            gatt = device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            TessDiagnostics.record("BLE", "Connecting GATT to $address")
            true
        } catch (t: Throwable) {
            updateState(ActuatorConnectionState.ERROR, "GATT connect failed: ${t.message}")
            TessDiagnostics.record("BLE-ERR", "connectGatt failed: ${t.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun disconnect() {
        userDesiredAddress = null
        cancelReconnect()
        stopScan()
        closeGattOnly()
        updateState(ActuatorConnectionState.DISCONNECTED, "Disconnected (software-only)")
        TessDiagnostics.record("BLE", "Disconnected by user")
    }

    @SuppressLint("MissingPermission")
    private fun closeGattOnly() {
        txChar = null
        val old = gatt
        gatt = null
        if (old != null && hasConnectPermission()) {
            runCatching { old.disconnect() }
            runCatching { old.close() }
        }
    }

    @SuppressLint("MissingPermission")
    override fun sendFrame(frame: String): Boolean {
        if (_stateFlow.value != ActuatorConnectionState.CONNECTED) return false
        if (!hasConnectPermission()) return false
        val g = gatt ?: return false
        val tx = txChar ?: return false
        val bytes = frame.toByteArray(Charsets.US_ASCII)
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val writeType = if ((tx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                }
                g.writeCharacteristic(tx, bytes, writeType) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                tx.value = bytes
                @Suppress("DEPRECATION")
                tx.writeType = if ((tx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                }
                @Suppress("DEPRECATION")
                g.writeCharacteristic(tx)
            }
        }.onFailure { err ->
            TessDiagnostics.record("BLE-WARN", "sendFrame error: ${err.message}")
        }.getOrDefault(false)
    }

    private fun scheduleReconnect() {
        val target = userDesiredAddress ?: return
        if (reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
            updateState(ActuatorConnectionState.ERROR, "Lost ESP32 connection (reconnect limit reached)")
            return
        }
        val delayMs = (1500L shl reconnectAttempt).coerceAtMost(12_000L)
        reconnectAttempt++
        updateState(
            ActuatorConnectionState.CONNECTING,
            "Reconnecting to ESP32 (attempt $reconnectAttempt/$MAX_RECONNECT_ATTEMPTS)…",
        )
        reconnectRunnable = Runnable {
            reconnectRunnable = null
            if (userDesiredAddress == target) {
                connectInternal(target)
            }
        }.also { mainHandler.postDelayed(it, delayMs) }
    }

    private fun cancelReconnect() {
        reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        reconnectRunnable = null
    }

    private fun updateState(newState: ActuatorConnectionState, text: String) {
        _stateFlow.value = newState
        _statusFlow.value = text
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    reconnectAttempt = 0
                    updateState(ActuatorConnectionState.CONNECTING, "Discovering MiniTess NUS service…")
                    if (hasConnectPermission()) {
                        runCatching { gatt.requestMtu(128) }
                        mainHandler.postDelayed({
                            if (this@AndroidBleHeadActuatorTransport.gatt === gatt && hasConnectPermission()) {
                                runCatching { gatt.discoverServices() }
                            }
                        }, 250L)
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    txChar = null
                    runCatching { gatt.close() }
                    if (this@AndroidBleHeadActuatorTransport.gatt === gatt) {
                        this@AndroidBleHeadActuatorTransport.gatt = null
                    }
                    if (userDesiredAddress != null) {
                        TessDiagnostics.record("BLE-WARN", "Unexpected disconnect (status=$status); scheduling reconnect")
                        mainHandler.post { onUnexpectedDisconnect() }
                        scheduleReconnect()
                    } else {
                        updateState(ActuatorConnectionState.DISCONNECTED, "Disconnected (software-only)")
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                updateState(ActuatorConnectionState.ERROR, "Service discovery failed ($status)")
                return
            }
            val service = gatt.getService(NUS_SERVICE_UUID)
            val tx = service?.getCharacteristic(NUS_TX_UUID)
            val rx = service?.getCharacteristic(NUS_RX_UUID)
            if (service == null || tx == null) {
                updateState(ActuatorConnectionState.ERROR, "Connected device lacks Nordic UART Service")
                TessDiagnostics.record("BLE-ERR", "NUS service/TX characteristic missing")
                return
            }
            txChar = tx
            if (rx != null && hasConnectPermission()) {
                runCatching {
                    gatt.setCharacteristicNotification(rx, true)
                    val cccd = rx.getDescriptor(CCCD_UUID)
                    if (cccd != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                        } else {
                            @Suppress("DEPRECATION")
                            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            @Suppress("DEPRECATION")
                            gatt.writeDescriptor(cccd)
                        }
                    }
                }
            }
            updateState(ActuatorConnectionState.CONNECTED, "Connected (${gatt.device.address})")
            TessDiagnostics.record("BLE", "NUS ready on ${gatt.device.address}")
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (characteristic.uuid == NUS_RX_UUID) {
                handleRxBytes(value)
            }
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid == NUS_RX_UUID) {
                @Suppress("DEPRECATION")
                val bytes = characteristic.value ?: return
                handleRxBytes(bytes)
            }
        }
    }

    private fun handleRxBytes(bytes: ByteArray) {
        val text = bytes.toString(Charsets.US_ASCII)
        synchronized(rxLineBuffer) {
            rxLineBuffer.append(text)
            while (true) {
                val nl = rxLineBuffer.indexOf("\n")
                if (nl < 0) break
                val line = rxLineBuffer.substring(0, nl).trim()
                rxLineBuffer.delete(0, nl + 1)
                if (line.isNotEmpty()) {
                    _lastAck.value = Esp32ServoProtocol.parseAck(line)
                }
            }
            if (rxLineBuffer.length > 256) rxLineBuffer.clear()
        }
    }

    fun release() {
        disconnect()
    }
}

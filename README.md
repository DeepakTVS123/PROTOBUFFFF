# Vehicle Interface Protocol & Telemetry SDK (`:protolib`)

## Technical Engineering Manual & BLE Protocol Reference

> [!IMPORTANT]
> This document provides comprehensive engineering specifications covering **BLE Service/Characteristic UUIDs**, **Connection Sequences**, **GATT Read/Write Data Flows**, **ACK/Response Mechanisms**, **GATT Error Code References**, and **Protobuf Schemas** for the `:protolib` SDK.

---

## 📋 Table of Contents
1. [BLE GATT Architecture & UUID Specifications](#1-ble-gatt-architecture--uuid-specifications)
2. [Connection Sequence & Lifecycle Management](#2-connection-sequence--lifecycle-management)
3. [Detailed BLE Read & Write Data Flow](#3-detailed-ble-read--write-data-flow)
   - [A. Outbound Write Data Flow (App -> Vehicle)](#a-outbound-write-data-flow-app---vehicle)
   - [B. Inbound Read/Notification Data Flow (Vehicle -> App)](#b-inbound-readnotification-data-flow-vehicle---app)
4. [ACK & Response Mechanism](#4-ack--response-mechanism)
5. [GATT Status Error Codes Reference Table](#5-gatt-status-error-codes-reference-table)
6. [Unified Envelope Architecture (`VehicleInterfaceProtocol`)](#6-unified-envelope-architecture-vehicleinterfaceprotocol)
7. [Core API Usage & Method Signatures](#7-core-api-usage--method-signatures)
8. [Complete Protobuf Schema Specification (`vehicle.proto`)](#8-complete-protobuf-schema-specification-vehicleproto)
9. [Telemetry Data Fields & Formatted UI Helpers](#9-telemetry-data-fields--formatted-ui-helpers)
10. [SDK Security & Obfuscation](#10-sdk-security--obfuscation)

---

## 1. BLE GATT Architecture & UUID Specifications

The application communicates with the vehicle cluster via custom BLE GATT services and characteristics:

| Component Name | UUID String | GATT Properties | Function / Purpose |
| :--- | :--- | :--- | :--- |
| **Custom Primary Service** | `5456534d-5647-5341-5342-454e544f5251` | Primary | Main TVS Vehicle Cluster Service |
| **Transmit Characteristic** | `00005354-0000-1000-8000-00805f9b34fb` | Read, Notify | **Inbound Data (Vehicle -> App)**: Sends telemetry notifications (`VehicleInterfaceProtocol`) to the app. |
| **Receive Characteristic** | `00005352-0000-1000-8000-00805f9b34fb` | Write, Write No Response | **Outbound Data (App -> Vehicle)**: Accepts credentials (`UserCredentials`) and passcodes (`PassCode`). |
| **CCCD Descriptor** | `00002902-0000-1000-8000-00805f9b34fb` | Read, Write | **Client Characteristic Configuration**: Enables notifications on characteristic `00005354`. |

---

## 2. Connection Sequence & Lifecycle Management

```mermaid
sequenceDiagram
    autonumber
    actor App as App UI / Activity
    participant VM as BluetoothViewModel
    participant Repo as BluetoothRepository (Singleton)
    participant GATT as BluetoothGatt Engine
    participant Cluster as Vehicle Cluster Hardware

    rect rgb(240, 248, 255)
        note over App, GATT: Phase 1: Scanning & Discovery
        App->>VM: startScan()
        VM->>Repo: startLeScan()
        Repo->>GATT: startScan(LOW_LATENCY)
        GATT-->>Repo: onScanResult(Device starting with "T")
        Repo->>VM: Update scannedDevices Flow
    end

    rect rgb(255, 245, 238)
        note over App, Cluster: Phase 2: Connection & MTU Negotiation
        App->>VM: connectToDevice(targetDevice)
        VM->>Repo: connectToDevice(device)
        Repo->>GATT: stopLeScan() -> 150ms BLE Flush Delay
        Repo->>GATT: connectGatt(context, autoConnect=false, TRANSPORT_LE)
        GATT-->>Repo: onConnectionStateChange(STATE_CONNECTED)
        Repo->>GATT: requestMtu(247)
        GATT-->>Repo: onMtuChanged(mtu=247, status=0)
    end

    rect rgb(240, 255, 240)
        note over App, Cluster: Phase 3: Service Discovery & Notification Configuration
        Repo->>GATT: discoverServices()
        GATT-->>Repo: onServicesDiscovered(GATT_SUCCESS)
        Repo->>GATT: setCharacteristicNotification(TransmitChar 00005354, true)
        Repo->>GATT: writeDescriptor(CCCD 0x2902, ENABLE_NOTIFICATION_VALUE)
        GATT-->>Repo: onDescriptorWrite(GATT_SUCCESS)
        Repo->>VM: gattState = ServicesDiscovered
        Repo->>GATT: readRemoteRssi() [500ms Periodic Loop]
    end
```

---

## 3. Detailed BLE Read & Write Data Flow

### A. Outbound Write Data Flow (App -> Vehicle)

```
[ App UI Input ] (SSID / Password / Passcode)
      │
      ▼
[ VehicleSDK ] (encodeUserCredentials / encodePassCode)
      │
      ▼ (Wraps in VehicleInterfaceProtocol Envelope & converts to ByteArray)
[ BluetoothRepository.sendCommand(data) ]
      │
      ▼ (Checks GATT State & Inspects Characteristic Properties)
[ Select Write Type ] (WRITE_TYPE_NO_RESPONSE vs WRITE_TYPE_DEFAULT)
      │
      ▼ (Payload MTU Check <= 512 bytes)
[ BluetoothGatt.writeCharacteristic(ReceiveChar 00005352, data) ]
      │
      ▼
[ BluetoothGattCallback.onCharacteristicWrite(status) ]
      │
      ▼ (If status == GATT_SUCCESS)
[ BleWriteResult.Success ] -> UI Success Toast & Log Output
```

---

### B. Inbound Read/Notification Data Flow (Vehicle -> App)

```
[ Vehicle MCU / CAN Bus Sensors ] (Battery Voltage, Sensor OK Flags, Tyres...)
      │
      ▼
[ Encode VehicleHealthData ] (Wrapped in VehicleInterfaceProtocol Envelope)
      │
      ▼
[ BLE Notification ] (Fired on Transmit Characteristic 00005354)
      │
      ▼
[ BluetoothGattCallback.onCharacteristicChanged(value: ByteArray) ]
      │
      ▼
[ VehicleSDK.getInstance().processRawData(value) ]
      │
      ▼ (Parse VehicleInterfaceProtocol -> Extract VehicleHealthData -> Map to VehicleTelemetry)
[ MutableStateFlow<VehicleTelemetry>._telemetry.value = updatedTelemetry ]
      │
      ▼
[ UI Dashboard Observers ] (Triggers instant UI refresh via StateFlow)
```

---

## 4. ACK & Response Mechanism

1. **Low-Level Transport ACK (GATT Transport)**:
   - When sending with `WRITE_TYPE_DEFAULT`, Android receives a low-level ATT Write Response from the peripheral, triggering `BluetoothGattCallback.onCharacteristicWrite(gatt, characteristic, status)` with `status = 0 (GATT_SUCCESS)`.

2. **Application-Level ACK (Payload Protocol)**:
   - Upon receiving and decoding a `VehicleInterfaceProtocol` envelope (`UserCredentials` / `PassCode`), the vehicle cluster sends an application-level response notification back on characteristic `00005354`.
   - `VehicleSDK.getInstance().processRawData(value)` parses the response packet and updates the connection/status log.

---

## 5. GATT Status Error Codes Reference Table

| Error Code (Hex / Dec) | Status Name | Root Cause | SDK Self-Healing Mitigation |
| :--- | :--- | :--- | :--- |
| **`0x00` (0)** | `GATT_SUCCESS` | Operation completed successfully. | Normal operation. |
| **`0x85` (133)** | `GATT_ERROR` | BLE stack race condition caused by rapid connection right after scan without delay, or stale GATT table. | **150ms Scan Flush Delay**: Adds 150ms delay between `stopLeScan()` and `connectGatt()`, using `TRANSPORT_LE` explicitly. |
| **`0x08` (8)** | `GATT_CONN_TIMEOUT` | Connection supervision timeout; keyfob out of range (> 6.0m) or powered down. | **12s Timeout Handler**: Automatically closes GATT instance, clears state, and notifies UI. |
| **`0x13` (19)** | `GATT_CONN_TERMINATE_PEER_USER` | Link terminated by peripheral keyfob. | Flushes `VehicleSDK.getInstance().reset()` and cleans up resources. |
| **`0x80` (128)** | `GATT_WRITE_NOT_PERMITTED` | Attempted write on a characteristic without write properties, or incorrect write type. | **Auto Write-Type Fallback**: Tries `WRITE_TYPE_NO_RESPONSE` first; if rejected, automatically retries with `WRITE_TYPE_DEFAULT`. |
| **`0x0D` (13)** | `GATT_INVALID_ATTRIBUTE_LENGTH` | Payload size exceeds characteristic attribute length or MTU limit. | **MTU Negotiation**: Requests 247-byte ATT MTU upon connection (`gatt.requestMtu(247)`). |

---

## 6. Unified Envelope Architecture (`VehicleInterfaceProtocol`)

All transport payloads are wrapped inside a unified transport-level envelope: `VehicleInterfaceProtocol`.

```
VehicleInterfaceProtocol (envelope)
 └── oneof payload {
       ├── Tag 1: VehicleHealthData (Sensor telemetry: battery voltage, sensor health flags, tyres...)
       ├── Tag 2: UserCredentials   (SSID max 33, password max 33)
       └── Tag 3: PassCode          (4-digit security code)
     }
```

---

## 7. Core API Usage & Method Signatures

### A. Processing Incoming BLE Telemetry Data
```kotlin
import com.deepak.protolib.VehicleSDK

// In your BluetoothGattCallback
override fun onCharacteristicChanged(
    gatt: BluetoothGatt,
    characteristic: BluetoothGattCharacteristic,
    value: ByteArray
) {
    // Decodes raw BLE notification bytes and updates telemetry StateFlow
    VehicleSDK.getInstance().processRawData(value)
}
```

---

### B. Observing Telemetry Updates in UI (`StateFlow`)
```kotlin
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.deepak.protolib.VehicleSDK
import kotlinx.coroutines.launch

class TelemetryDashboardActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_telemetry)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                VehicleSDK.getInstance().telemetry.collect { data ->
                    // Voltage & Tyre Pressure (Formatted Display Helpers)
                    binding.tvBattery.text = "Battery Voltage: ${data.batteryVoltageDisplay} V"
                    binding.tvFrontTyre.text = "Front Tyre Pressure: ${data.frontTyrePressureDisplay} PSI"
                    binding.tvRearTyre.text = "Rear Tyre Pressure: ${data.rearTyrePressureDisplay} PSI"

                    // Sensor Health Status Flags
                    binding.tvEngineTempSensor.text = "Engine Temp Sensor: ${if (data.engineTempSensor) "OK" else "FAULT"}"
                    binding.tvEngineSpeedSensor.text = "Engine Speed Sensor: ${if (data.engineSpeedSensor) "OK" else "FAULT"}"
                    binding.tvThrottlePosSensor.text = "Throttle Position Sensor: ${if (data.throttlePosSensor) "OK" else "FAULT"}"
                    binding.tvIntakeAirTempSensor.text = "Intake Air Temp Sensor: ${if (data.intakeAirTempSensor) "OK" else "FAULT"}"
                    binding.tvFuelLevelSensor.text = "Fuel Level Sensor: ${if (data.fuelLevelSensor) "OK" else "FAULT"}"
                    binding.tvFrontSpeedSensor.text = "Front Wheel Speed Sensor: ${if (data.frontWheelSpeedSensor) "OK" else "FAULT"}"
                    binding.tvRearSpeedSensor.text = "Rear Wheel Speed Sensor: ${if (data.rearWheelSpeedSensor) "OK" else "FAULT"}"
                    binding.tvGearPosSensor.text = "Gear Position Sensor: ${if (data.gearPositionSensor) "OK" else "FAULT"}"
                    binding.tvSideStand.text = "Side Stand Sensor: ${if (data.sideStandStatus) "OK" else "FAULT"}"
                    binding.tvCanStatus.text = "CAN Bus Communication: ${if (data.canStatusOk) "OK" else "FAULT"}"

                    // MIL & Warning Indicators
                    binding.tvMilStatus.text = "Check Engine MIL: ${if (data.milOn) "ON ⚠️" else "OFF ✅"}"
                    binding.tvAbsMil.text = "ABS Warning MIL: ${if (data.absMil) "ON ⚠️" else "OFF ✅"}"
                    binding.tvIsgMil.text = "ISG System MIL: ${if (data.isgMil) "ON ⚠️" else "OFF ✅"}"
                }
            }
        }
    }
}
```

---

### C. Encoding User Credentials (`UserCredentials`)
```kotlin
import com.deepak.protolib.VehicleSDK

fun sendUserCredentials(ssidInput: String, passwordInput: String) {
    // High-level SDK encoding API (SSID max 33, Password max 33)
    val serializedBytes: ByteArray = VehicleSDK.getInstance().encodeUserCredentials(
        ssid = ssidInput,
        password = passwordInput
    )

    // Transmit via BLE Receive Characteristic (00005352)
    bluetoothRepository.sendCommand(serializedBytes)
}
```

---

### D. Encoding 4-Digit Passcode (`PassCode`)
```kotlin
import com.deepak.protolib.VehicleSDK

fun sendPasscode(passCodeString: String) {
    // High-level SDK encoding API for 4-digit passcode
    val serializedBytes: ByteArray = VehicleSDK.getInstance().encodePassCode("1234")

    // Transmit via BLE Receive Characteristic (00005352)
    bluetoothRepository.sendCommand(serializedBytes)
}
```

---

### E. Inbound Packet Parsing Status & Error Handling (`DataParseStatus`)
`VehicleSDK` provides real-time error handling and status tracking for inbound BLE data packets via `parseStatus: StateFlow<DataParseStatus>`.

- **`DataParseStatus.Idle`**: Initial state before data reception.
- **`DataParseStatus.Success(messageType, timestamp)`**: Emitted upon successfully parsing a valid `VehicleInterfaceProtocol` or `VehicleHealthData` packet.
- **`DataParseStatus.InvalidFormat(rawBytes, errorMessage, timestamp)`**: Emitted when incoming BLE notification bytes are corrupted or not in valid Protobuf format. The SDK catches parsing exceptions safely without crashing the host app and exposes the raw Hex string for diagnostics.

#### Observing Parse Status in UI / Activity:
```kotlin
import com.deepak.protolib.DataParseStatus
import com.deepak.protolib.VehicleSDK

lifecycleScope.launch {
    repeatOnLifecycle(Lifecycle.State.STARTED) {
        VehicleSDK.getInstance().parseStatus.collect { status ->
            when (status) {
                is DataParseStatus.Success -> {
                    Log.d("App", "Parsed ${status.messageType} successfully")
                }
                is DataParseStatus.InvalidFormat -> {
                    // Handles non-protobuf or corrupted packet warnings
                    showToast("⚠️ Received Invalid Packet: ${status.errorMessage}")
                }
                is DataParseStatus.Idle -> { /* Waiting for data */ }
            }
        }
    }
}
```

---

## 8. Complete Protobuf Schema Specification (`vehicle.proto`)

```protobuf
syntax = "proto3";

package vehicle;

option java_package = "com.deepak.protolib";
option java_outer_classname = "VehicleProto";

// Vehicle health data from the vehicle to the mobile app
message VehicleHealthData {
  float battery_voltage = 1;
  bool engine_temp_sensor = 2;
  bool engine_speed_sensor = 3;
  bool throttle_pos_sensor = 4;
  bool intake_air_temp_sensor = 5;
  bool mil_on = 6;
  bool abs_mil = 7;
  bool fuel_level_sensor = 8;
  bool front_wheel_speed_sensor = 9;
  bool rear_wheel_speed_sensor = 10;
  bool gear_position_sensor = 11;
  bool can_status_ok = 12;
  bool side_stand_status = 14;
  bool isg_mil = 15;
  float front_tyre_pressure_psi = 16;
  float rear_tyre_pressure_psi = 17;
}

// User credentials. The strings are statically bounded for NanoPB.
message UserCredentials {
  string SSID = 1;
  string password = 2;
}

// Four-digit passcode, represented as individual digits.
message PassCode {
  uint32 digit1 = 1;
  uint32 digit2 = 2;
  uint32 digit3 = 3;
  uint32 digit4 = 4;
}

message VehicleInterfaceProtocol {
  oneof payload {
    VehicleHealthData vehicle_health = 1;
    UserCredentials user_cred = 2;
    PassCode pass_code = 3;
  }
}
```

---

## 9. Telemetry Data Fields & Formatted UI Helpers

| Field Name | Type | Description | Display Helper Property | Example Output |
| :--- | :--- | :--- | :--- | :--- |
| `batteryVoltage` | `Float` | Battery Voltage (V) | `batteryVoltageDisplay` | `"12.6"` |
| `engineTempSensor` | `Boolean` | Engine Temp Sensor Health | -- | `true / false` |
| `engineSpeedSensor` | `Boolean` | Engine Speed Sensor Health | -- | `true / false` |
| `throttlePosSensor` | `Boolean` | Throttle Position Sensor Health | -- | `true / false` |
| `intakeAirTempSensor`| `Boolean` | Intake Air Temp Sensor Health | -- | `true / false` |
| `milOn` | `Boolean` | Check Engine Light State | -- | `true / false` |
| `absMil` | `Boolean` | ABS Warning Light State | -- | `true / false` |
| `fuelLevelSensor` | `Boolean` | Fuel Level Sensor Health | -- | `true / false` |
| `frontWheelSpeedSensor`| `Boolean` | Front Wheel Speed Sensor Health | -- | `true / false` |
| `rearWheelSpeedSensor` | `Boolean` | Rear Wheel Speed Sensor Health | -- | `true / false` |
| `gearPositionSensor` | `Boolean` | Gear Position Sensor Health | -- | `true / false` |
| `canStatusOk` | `Boolean` | CAN Bus Communication Status | -- | `true / false` |
| `sideStandStatus` | `Boolean` | Side Stand Deployed State | -- | `true / false` |
| `isgMil` | `Boolean` | ISG System Warning Light State | -- | `true / false` |
| `frontTyrePressurePsi`| `Float` | Front Tyre Pressure (PSI) | `frontTyrePressureDisplay` | `"32.5"` |
| `rearTyrePressurePsi` | `Float` | Rear Tyre Pressure (PSI) | `rearTyrePressureDisplay` | `"36.0"` |

---

## 10. SDK Security & Obfuscation

The `:protolib` release artifact (`protolib-release.aar`) is protected using **R8 Minification and Code Obfuscation** (`isMinifyEnabled = true`):

- **Symbol Protection**: All internal classes, fields, methods, and Protobuf generated code are obfuscated into unreadable single-letter symbols (`a.b.c`).
- **Internal Repackaging**: Internal classes are repackaged into `-repackageclasses 'com.deepak.protolib.internal'`.
- **Debug Stripping**: Local variable tables, source file names, and line debug attributes are stripped.
- **Consumer Rules**: Consumer applications automatically inherit [`consumer-rules.pro`](consumer-rules.pro) preserving only public SDK interfaces (`VehicleSDK`, `VehicleTelemetry`, `DataParseStatus`).

---

## 11. App-Level UI Update Code & Real-Time Data Flow Implementation

### A. Telemetry Dashboard UI Update Methods (`TelemetryActivity.kt`)

```kotlin
@SuppressLint("SetTextI18n")
private fun updateTelemetryUi(data: VehicleTelemetry) {
    val batteryBadge = if (data.batteryVoltage >= 12.0f) "🔋 (Healthy)" else if (data.batteryVoltage > 0f) "🪫 (Low)" else ""
    tvBatteryVoltage.text = "Battery Voltage: ${data.batteryVoltageDisplay} V $batteryBadge"

    val fSpeed = if (data.frontWheelSpeedSensor) "🟢 OK" else "🔴 FAULT"
    val rSpeed = if (data.rearWheelSpeedSensor) "🟢 OK" else "🔴 FAULT"
    tvWheelSpeed.text = "Wheel Speed Sensors: Front $fSpeed | Rear $rSpeed"

    val engSpeed = if (data.engineSpeedSensor) "🟢 OK" else "🔴 FAULT"
    tvEngineRpm.text = "Engine Speed Sensor: $engSpeed"

    val engTemp = if (data.engineTempSensor) "🟢 OK" else "🔴 FAULT"
    tvEngineTempSensor.text = "Engine Temp Sensor: $engTemp"

    val intakeTemp = if (data.intakeAirTempSensor) "🟢 OK" else "🔴 FAULT"
    tvIntakeAirTempSensor.text = "Intake Air Temp Sensor: $intakeTemp"

    val gearPos = if (data.gearPositionSensor) "🟢 OK" else "🔴 FAULT"
    tvGearPosition.text = "Gear Position Sensor: $gearPos"

    val throttlePos = if (data.throttlePosSensor) "🟢 OK" else "🔴 FAULT"
    tvThrottlePosition.text = "Throttle Position Sensor: $throttlePos"
}

@SuppressLint("SetTextI18n")
private fun updateGattUiState(state: GattState) {
    when (state) {
        is GattState.Disconnected -> tvGattState.text = "GATT State: Disconnected 🔴"
        is GattState.Connecting -> tvGattState.text = "GATT State: Connecting... 🟡"
        is GattState.Connected -> tvGattState.text = "GATT State: Connected 🟢 (Discovering...)"
        is GattState.ServicesDiscovered -> tvGattState.text = "GATT State: Active 🟢 (Services Ready)"
        is GattState.Error -> {
            tvGattState.text = "GATT Error: ${state.message} ⚠️"
            Toast.makeText(this, "GATT Error: ${state.message}", Toast.LENGTH_LONG).show()
        }
    }
}
```

### B. Lifecycle-Aware StateFlow Observation (`observeViewModel`)

```kotlin
private fun observeViewModel() {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            // 1. GATT State Observation
            launch {
                viewModel.gattState.collect { state ->
                    updateGattUiState(state)
                }
            }

            // 2. RSSI & Distance Observation
            launch {
                viewModel.rssiValue.collect { rssi ->
                    val distance = viewModel.distanceValue.value
                    val distanceText = if (distance != null) String.format(Locale.US, " (%.1fm)", distance) else ""
                    tvRssi.text = if (rssi != null) "Live RSSI: $rssi dBm$distanceText" else "Live RSSI: -- dBm"
                }
            }

            // 3. Telemetry StateFlow Observation
            launch {
                viewModel.vehicleTelemetry.collect { telemetry ->
                    updateTelemetryUi(telemetry)
                }
            }

            // 4. Error Status Observation
            launch {
                viewModel.errorStatus.collect { errorMsg ->
                    if (errorMsg != null) {
                        tvErrorStatus.text = "⚠️ $errorMsg"
                        tvErrorStatus.setTextColor(Color.parseColor("#EF4444"))
                    } else {
                        tvErrorStatus.text = "System Status: Operational ✅"
                        tvErrorStatus.setTextColor(Color.parseColor("#CBD5E1"))
                    }
                }
            }

            // 5. Packet Protobuf Format Status Observation
            launch {
                viewModel.packetStatus.collect { status ->
                    when (status) {
                        is PacketStatus.Idle -> {
                            tvPacketProtobufStatus.text = "Inbound Packet Format: Waiting for BLE Data... 📡"
                        }
                        is PacketStatus.ValidProtobuf -> {
                            tvPacketProtobufStatus.text = "Protobuf Format: VALID ✅ (${status.messageType})"
                        }
                        is PacketStatus.NonProtobuf -> {
                            tvPacketProtobufStatus.text = "Protobuf Format: INVALID / NON-PROTOBUF ❌\nReason: ${status.reason}"
                        }
                    }
                }
            }
        }
    }
}
```

### C. BluetoothRepository Update Callbacks

```kotlin
// Status, Distance, and RSSI update callbacks exposed by BluetoothRepository
var onStatusUpdate: ((String) -> Unit)? = null
var onDistanceUpdate: ((Double) -> Unit)? = null
var onRssiUpdate: ((Int) -> Unit)? = null
```

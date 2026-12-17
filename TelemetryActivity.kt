package com.example.protobuff.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.deepak.protolib.PacketStatus
import com.deepak.protolib.VehicleProto
import com.deepak.protolib.VehicleSDK
import com.deepak.protolib.VehicleTelemetry
import com.example.protobuff.R
import com.example.protobuff.data.model.BleWriteResult
import com.example.protobuff.data.model.GattState
import com.example.protobuff.utils.HexUtils
import com.example.protobuff.viewmodel.BluetoothViewModel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Activity displaying live vehicle telemetry data from VehicleSDK StateFlow,
 * UserCredentials Proto serialization, and PassCode Proto transmission over BLE.
 */
class TelemetryActivity : AppCompatActivity() {

    private val viewModel: BluetoothViewModel by viewModels()

    private lateinit var tvDeviceHeader: TextView
    private lateinit var tvGattState: TextView
    private lateinit var tvRssi: TextView
    private lateinit var tvErrorStatus: TextView
    private lateinit var tvPacketProtobufStatus: TextView

    private lateinit var tvBatteryVoltage: TextView
    private lateinit var tvWheelSpeed: TextView
    private lateinit var tvEngineRpm: TextView
    private lateinit var tvEngineTempSensor: TextView
    private lateinit var tvIntakeAirTempSensor: TextView
    private lateinit var tvGearPosition: TextView
    private lateinit var tvThrottlePosition: TextView
    private lateinit var tvFuelLevel: TextView
    private lateinit var tvCanStatus: TextView
    private lateinit var tvTyrePressure: TextView
    private lateinit var tvStatusIndicators: TextView

    private lateinit var etUsername: EditText
    private lateinit var etPassword: EditText
    private lateinit var btnSendUserData: Button
    private lateinit var tvUserDataResult: TextView

    private lateinit var etPassCode: EditText
    private lateinit var btnSendPassCode: Button
    private lateinit var tvPassCodeResult: TextView

    private lateinit var btnDisconnectTelemetry: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_telemetry)

        val deviceName = intent.getStringExtra("EXTRA_DEVICE_NAME") ?: "Unknown Device"
        val deviceAddress = intent.getStringExtra("EXTRA_DEVICE_ADDRESS") ?: "--:--:--:--:--"

        initViews(deviceName, deviceAddress)
        observeViewModel()
    }

    @SuppressLint("SetTextI18n")
    private fun initViews(deviceName: String, deviceAddress: String) {
        tvDeviceHeader = findViewById(R.id.tvDeviceHeader)
        tvGattState = findViewById(R.id.tvGattState)
        tvRssi = findViewById(R.id.tvRssi)
        tvErrorStatus = findViewById(R.id.tvErrorStatus)
        tvPacketProtobufStatus = findViewById(R.id.tvPacketProtobufStatus)

        tvBatteryVoltage = findViewById(R.id.tvBatteryVoltage)
        tvWheelSpeed = findViewById(R.id.tvWheelSpeed)
        tvEngineRpm = findViewById(R.id.tvEngineRpm)
        tvEngineTempSensor = findViewById(R.id.tvEngineTempSensor)
        tvIntakeAirTempSensor = findViewById(R.id.tvIntakeAirTempSensor)
        tvGearPosition = findViewById(R.id.tvGearPosition)
        tvThrottlePosition = findViewById(R.id.tvThrottlePosition)
        tvFuelLevel = findViewById(R.id.tvFuelLevel)
        tvCanStatus = findViewById(R.id.tvCanStatus)
        tvTyrePressure = findViewById(R.id.tvTyrePressure)
        tvStatusIndicators = findViewById(R.id.tvStatusIndicators)

        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        btnSendUserData = findViewById(R.id.btnSendUserData)
        tvUserDataResult = findViewById(R.id.tvUserDataResult)

        etPassCode = findViewById(R.id.etPassCode)
        btnSendPassCode = findViewById(R.id.btnSendPassCode)
        tvPassCodeResult = findViewById(R.id.tvPassCodeResult)

        btnDisconnectTelemetry = findViewById(R.id.btnDisconnectTelemetry)

        tvDeviceHeader.text = "Connected Device: $deviceName ($deviceAddress)"

        btnSendUserData.setOnClickListener {
            handleUserDataSerialization()
        }

        btnSendPassCode.setOnClickListener {
            handlePassCodeSerialization()
        }

        btnDisconnectTelemetry.setOnClickListener {
            viewModel.disconnect()
            finish()
        }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 1. Observe GATT State
                launch {
                    viewModel.gattState.collect { state ->
                        updateGattUiState(state)
                    }
                }

                // 2. Observe Live RSSI & Distance
                launch {
                    viewModel.rssiValue.collect { rssi ->
                        val distance = viewModel.distanceValue.value
                        val distanceText = if (distance != null) String.format(Locale.US, " (%.1fm)", distance) else ""
                        tvRssi.text = if (rssi != null) "Live RSSI: $rssi dBm$distanceText" else "Live RSSI: -- dBm"
                    }
                }

                // 3. Observe Vehicle Telemetry StateFlow from VehicleSDK
                launch {
                    viewModel.vehicleTelemetry.collect { telemetry ->
                        updateTelemetryUi(telemetry)
                    }
                }

                // 4. Observe Error Status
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

                // 5. Observe Inbound Packet Protobuf Format Status (Valid vs Non-Protobuf)
                launch {
                    viewModel.packetStatus.collect { status ->
                        when (status) {
                            is PacketStatus.Idle -> {
                                tvPacketProtobufStatus.text = "Inbound Packet Format: Waiting for BLE Data... 📡"
                                tvPacketProtobufStatus.setTextColor(Color.parseColor("#64748B"))
                            }
                            is PacketStatus.ValidProtobuf -> {
                                tvPacketProtobufStatus.text = "Protobuf Format: VALID ✅ (${status.messageType}, ${status.byteCount} bytes)"
                                tvPacketProtobufStatus.setTextColor(Color.parseColor("#10B981"))
                            }
                            is PacketStatus.NonProtobuf -> {
                                tvPacketProtobufStatus.text = "Protobuf Format: INVALID / NON-PROTOBUF ❌\nReason: ${status.reason}\nRaw Hex: ${status.rawHex}"
                                tvPacketProtobufStatus.setTextColor(Color.parseColor("#EF4444"))
                            }
                        }
                    }
                }
            }
        }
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

        val fuelSensor = if (data.fuelLevelSensor) "🟢 OK" else "🔴 FAULT"
        tvFuelLevel.text = "Fuel Level Sensor: $fuelSensor"

        val standText = if (data.sideStandStatus) "🟢 OK" else "🔴 FAULT"
        val canStatus = if (data.canStatusOk) "🟢 OK" else "🔴 FAULT"
        tvCanStatus.text = "CAN Bus: $canStatus | Side Stand Sensor: $standText"

        tvTyrePressure.text = "Tyre Pressure: Front ${data.frontTyrePressureDisplay} PSI 🛞 | Rear ${data.rearTyrePressureDisplay} PSI 🛞"

        val milText = if (data.milOn) "MIL: ON ⚠️" else "MIL: OFF ✅"
        val absText = if (data.absMil) "ABS MIL: ON ⚠️" else "ABS MIL: OFF ✅"
        val isgText = if (data.isgMil) "ISG MIL: ON ⚠️" else "ISG MIL: OFF ✅"

        tvStatusIndicators.text = "Warning Lights: $milText | $absText | $isgText"
    }

    @SuppressLint("SetTextI18n")
    private fun handleUserDataSerialization() {
        val username = etUsername.text.toString().trim()
        val password = etPassword.text.toString().trim()

        if (username.isEmpty()) {
            Toast.makeText(this, "Please enter a SSID / username", Toast.LENGTH_SHORT).show()
            return
        }

        if (username.length > 33) {
            Toast.makeText(this, "SSID must not exceed 33 characters (currently ${username.length})", Toast.LENGTH_SHORT).show()
            return
        }

        if (password.length > 33) {
            Toast.makeText(this, "Password must not exceed 33 characters (currently ${password.length})", Toast.LENGTH_SHORT).show()
            return
        }

        // 1. Encode UserCredentials into VehicleInterfaceProtocol envelope byte array using VehicleSDK
        val serializedBytes = VehicleSDK.getInstance().encodeUserCredentials(username, password)

        // 2. Convert bytes to Hex string representation
        val hexString = HexUtils.bytesToHex(serializedBytes)
        val formattedHex = HexUtils.bytesToFormattedHex(serializedBytes)

        // 3. Send serialized byte array over Bluetooth to connected device
        val writeResult = viewModel.sendDataViaBle(serializedBytes)

        val statusText = when (writeResult) {
            is BleWriteResult.Success -> "SENT USER CREDENTIALS OVER BLE SUCCESSFULLY! ✅ (${serializedBytes.size} bytes)"
            is BleWriteResult.Error -> "BLE SEND FAILED ❌ (${writeResult.reason})"
        }

        val parsedEnvelope = VehicleProto.VehicleInterfaceProtocol.parseFrom(serializedBytes)

        tvUserDataResult.text = """
            BLE Status: $statusText
            Envelope Size: ${serializedBytes.size} bytes
            Payload Case: ${parsedEnvelope.payloadCase}
            Hex String: $hexString
            Formatted Hex: $formattedHex
            Sent SSID: ${parsedEnvelope.userCred.ssid}
            Sent Password: ${parsedEnvelope.userCred.password}
        """.trimIndent()

        Toast.makeText(this, statusText, Toast.LENGTH_LONG).show()
    }

    @SuppressLint("SetTextI18n")
    private fun handlePassCodeSerialization() {
        val passCodeInput = etPassCode.text.toString().trim()

        if (passCodeInput.length != 4 || !passCodeInput.all { it.isDigit() }) {
            Toast.makeText(this, "Please enter a valid 4-digit passcode (e.g. 1234)", Toast.LENGTH_SHORT).show()
            return
        }

        // 1. Encode PassCode into VehicleInterfaceProtocol envelope byte array using VehicleSDK
        val serializedBytes = VehicleSDK.getInstance().encodePassCode(passCodeInput)

        // 2. Convert bytes to Hex string representation
        val hexString = HexUtils.bytesToHex(serializedBytes)
        val formattedHex = HexUtils.bytesToFormattedHex(serializedBytes)

        // 3. Send serialized byte array over Bluetooth to connected device
        val writeResult = viewModel.sendDataViaBle(serializedBytes)

        val statusText = when (writeResult) {
            is BleWriteResult.Success -> "PASSCODE SENT OVER BLE SUCCESSFULLY! ✅ (${serializedBytes.size} bytes)"
            is BleWriteResult.Error -> "BLE SEND FAILED ❌ (${writeResult.reason})"
        }

        val parsedEnvelope = VehicleProto.VehicleInterfaceProtocol.parseFrom(serializedBytes)
        val p = parsedEnvelope.passCode

        tvPassCodeResult.text = """
            BLE Status: $statusText
            Envelope Size: ${serializedBytes.size} bytes
            Payload Case: ${parsedEnvelope.payloadCase}
            Hex String: $hexString
            Formatted Hex: $formattedHex
            Sent Passcode Digits: ${p.digit1} ${p.digit2} ${p.digit3} ${p.digit4}
        """.trimIndent()

        Toast.makeText(this, statusText, Toast.LENGTH_LONG).show()
    }
}

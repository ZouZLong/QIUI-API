package com.example.openplatform.activity.equipment

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.Button
import androidx.databinding.DataBindingUtil
import androidx.lifecycle.ViewModelProvider
import com.example.openplatform.Config
import com.example.openplatform.R
import com.example.openplatform.activity.BaseActivity
import com.example.openplatform.bluetooth.BluetoothClient
import com.example.openplatform.bluetooth.Constants
import com.example.openplatform.bluetooth.connect.listener.BleConnectStatusListener
import com.example.openplatform.bluetooth.connect.response.BleNotifyResponse
import com.example.openplatform.databinding.ActivitySiliBrationCageBinding
import com.example.openplatform.util.StringUtil
import com.example.openplatform.vm.MainVm
import org.json.JSONObject
import java.util.UUID

/**
 * 硅胶震动锁
 */
class SiliBrationCageActivity : BaseActivity() {

    companion object {
        const val TYPE_ID = 22
        private const val API_PATH = "/system/api/device/sissyStarLock/siliBrationCage/"
        private val SERVICE_UUID = UUID.fromString("0000a301-0000-1000-8000-00805f9b34fb")
        private val WRITE_UUID = UUID.fromString("0000a303-0000-1000-8000-00805f9b34fb")
        private val NOTIFY_UUID = UUID.fromString("0000a302-0000-1000-8000-00805f9b34fb")
    }

    private enum class Command(val endpoint: String, val responseType: String, val label: Int) {
        TOKEN("getSiliBrationCageToken", "01", R.string.sili_token),
        STATE("getSiliBrationStateQuery", "02", R.string.sili_query),
        VIBRATION("getSiliBrationVibrationModel", "03", R.string.sili_vibration),
        OFFLINE("getSiliBrationOfflineModel", "04", R.string.sili_offline),
        TIMED("getSiliBrationTimingVibration", "05", R.string.sili_timed),
        CANCEL("getSiliBrationCancelTimingVibration", "06", R.string.sili_cancel)
    }

    private lateinit var binding: ActivitySiliBrationCageBinding
    private lateinit var vm: MainVm
    private lateinit var bluetoothClient: BluetoothClient
    private lateinit var mac: String
    private lateinit var serialNumber: String
    private lateinit var apiToken: String
    private val handler = Handler(Looper.getMainLooper())
    private val modes = (1..10).map { it.toString().padStart(2, '0') }
    private var session = 0
    private var connecting = false
    private var authenticated = false
    private var pendingCommand: Command? = null
    private var waitingForResponse = false
    private val timeout = Runnable { endSession(getString(R.string.sili_timeout)) }
    private val connectionListener = object : BleConnectStatusListener() {
        override fun onConnectStatusChanged(mac: String, status: Int) {
            if (status == Constants.STATUS_DISCONNECTED && (connecting || authenticated)) {
                endSession(getString(R.string.sili_disconnected))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = DataBindingUtil.setContentView(this, R.layout.activity_sili_bration_cage)
        vm = ViewModelProvider(this)[MainVm::class.java]
        binding.lifecycleOwner = this
        binding.setOnclick(MyOnclick())

        init()
        initView()
        setNavigationBar(0)
        connectBluetooth()
    }

    private fun init() {
        mac = intent.getStringExtra("mac").orEmpty()
        serialNumber = intent.getStringExtra("serialNumber").orEmpty()
        apiToken = intent.getStringExtra("Api_Token").orEmpty()
        bluetoothClient = BluetoothClient(this)
    }

    private fun initView() {
        binding.vibrationMode.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, modes
        )
    }

    inner class MyOnclick {
        fun changeConnection() {
            if (connecting || authenticated) {
                endSession(getString(R.string.sili_disconnected))
            } else {
                connectBluetooth()
            }
        }
        fun queryState() { //查询设备状态
            send(Command.STATE, deviceInfo())
        }

        fun vibration() { //设置震动模式
            send(Command.VIBRATION, modeBody(modes[binding.vibrationMode.selectedItemPosition]))
        }

        fun stop() { //停止震动
            send(Command.VIBRATION, modeBody("00"))
        }

        fun offlineMode() { //设置离线模式
            val mode = if (binding.continueOffline.isChecked) "00" else "01"
            send(Command.OFFLINE, modeBody(mode))
        }
        fun timedVibration() { //设置定时震动
            setTimedVibration()
        }

        fun cancelTimedVibration() { //取消定时震动
            send(Command.CANCEL, deviceInfo())
        }
    }

    private fun connectBluetooth() {
        if (mac.isBlank() || serialNumber.isBlank() || apiToken.isBlank()) {
            showStatus(getString(R.string.sili_missing_info))
            binding.connection.isEnabled = false
            return
        }
        val activeSession = ++session
        connecting = true
        showStatus(getString(R.string.sili_connecting))
        handler.postDelayed(timeout, 30_000)
        bluetoothClient.registerConnectStatusListener(mac, connectionListener)
        bluetoothClient.connect(mac) onConnected@{ code, _ ->
            if (activeSession != session) return@onConnected
            if (code == Constants.REQUEST_SUCCESS) {
                subscribe(activeSession)
            } else {
                endSession(getString(R.string.sili_connection_failed))
            }
        }
    }

    private fun subscribe(activeSession: Int) {
        bluetoothClient.notify(mac, SERVICE_UUID, NOTIFY_UUID, object : BleNotifyResponse {
            override fun onResponse(code: Int) {
                if (activeSession != session) return
                if (code == Constants.REQUEST_SUCCESS) {
                    send(Command.TOKEN, deviceInfo())
                } else {
                    endSession(getString(R.string.sili_notify_failed))
                }
            }

            override fun onNotify(service: UUID, character: UUID, value: ByteArray) {
                if (activeSession != session || !waitingForResponse || value.isEmpty()) return
                decryptResponse(StringUtil.byteToHexString(value))
            }
        })
    }

    private fun setTimedVibration() {
        val timingSec = binding.timingSeconds.text.toString().toLongOrNull()
        val vibrationSec = binding.vibrationSeconds.text.toString().toLongOrNull()
        if (timingSec == null || timingSec < 0) {
            binding.timingSeconds.error = getString(R.string.sili_invalid_seconds)
            return
        }
        if (vibrationSec == null || vibrationSec < 0) {
            binding.vibrationSeconds.error = getString(R.string.sili_invalid_seconds)
            return
        }
        val body = modeBody(modes[binding.vibrationMode.selectedItemPosition])
            .put("timingSec", timingSec)
            .put("vibrationSec", vibrationSec)
        send(Command.TIMED, body)
    }

    private fun deviceInfo() = JSONObject()
        .put("bluetoothAddress", mac)
        .put("serialNumber", serialNumber)
        .put("typeId", TYPE_ID)

    private fun modeBody(mode: String) = JSONObject()
        .put("basicDeviceApiReq", deviceInfo())
        .put("modelValue", mode)

    private fun send(command: Command, body: JSONObject) {
        if (pendingCommand != null || (command != Command.TOKEN && !authenticated)) return
        pendingCommand = command
        val activeSession = session
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, 30_000)
        showStatus(getString(R.string.sili_pending, getString(command.label)))
        request(command.endpoint, body) { response ->
            writeBluetooth(response.getString("data"), activeSession, command)
        }
    }

    private fun writeBluetooth(encryptedCommand: String, activeSession: Int, command: Command) {
        require(encryptedCommand.matches(Regex("(?:[0-9a-fA-F]{2})+")))
        val data = StringUtil.hexStr2Bytes(encryptedCommand)
        waitingForResponse = true
        bluetoothClient.write(mac, SERVICE_UUID, WRITE_UUID, data) { code ->
            if (activeSession == session && pendingCommand == command && code != Constants.REQUEST_SUCCESS) {
                endSession(getString(R.string.sili_write_failed))
            }
        }
    }

    private fun decryptResponse(encryptedResponse: String) {
        val command = pendingCommand ?: return
        waitingForResponse = false
        val body = JSONObject().put("lockCommand", encryptedResponse).put("serialNumber", serialNumber)
        request("decryBluetoothCommand", body) { response ->
            val data = response.getJSONObject("data")
            if (data.getString("commentType") != command.responseType) {
                waitingForResponse = true
                return@request
            }
            if (data.getString("isSuccess") != "00") {
                endSession(getString(R.string.sili_device_rejected, getString(command.label)))
                return@request
            }
            val battery = data.getInt("battery")
            handler.removeCallbacks(timeout)
            pendingCommand = null
            if (command == Command.TOKEN) {
                connecting = false
                authenticated = true
            }
            showStatus(getString(R.string.sili_success, getString(command.label), battery))
        }
    }

    private fun request(endpoint: String, body: JSONObject, onSuccess: (JSONObject) -> Unit) {
        val activeSession = session
        val result = vm.requestSiliBrationCage(this, Config.httpURL + API_PATH + endpoint, body, apiToken)
        result.observe(this) { response ->
            result.removeObservers(this)
            if (activeSession != session) return@observe
            if (response.error != null) {
                endSession(response.error)
                return@observe
            }
            try {
                onSuccess(response.data)
            } catch (e: Exception) {
                endSession(getString(R.string.sili_invalid_response))
            }
        }
    }

    private fun endSession(message: String) {
        session++
        connecting = false
        authenticated = false
        pendingCommand = null
        waitingForResponse = false
        handler.removeCallbacks(timeout)
        vm.cancelSiliBrationCageRequests(this)
        if (mac.isNotBlank()) {
            bluetoothClient.unregisterConnectStatusListener(mac, connectionListener)
            bluetoothClient.disconnect(mac)
        }
        showStatus(message)
    }

    private fun showStatus(message: String) {
        binding.status.text = message
        binding.connection.setText(
            if (connecting || authenticated) R.string.sili_disconnect else R.string.sili_connect
        )
        val buttons: List<Button> = listOf(
            binding.query, binding.vibrate, binding.stop, binding.offline, binding.timed, binding.cancelTimed
        )
        buttons.forEach { it.isEnabled = authenticated && pendingCommand == null }
    }

    override fun onDestroy() {
        endSession(getString(R.string.sili_disconnected))
        super.onDestroy()
    }
}

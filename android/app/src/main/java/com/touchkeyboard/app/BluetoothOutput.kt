package com.touchkeyboard.app

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build

/**
 * 無線: スマホ自体を Bluetooth キーボード (HID) として PC に見せる。
 * PC 側のソフトは不要。Android 9 (API 28) 以上が必要。
 */
@TargetApi(Build.VERSION_CODES.P)
@SuppressLint("MissingPermission") // 権限は MainActivity が start() 前に確認する
class BluetoothOutput(
    private val context: Context,
    private val listener: OutputListener,
    private val lastHost: () -> String,
    private val saveHost: (String) -> Unit,
) : KeyOutput {

    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var hid: BluetoothHidDevice? = null
    private var registered = false
    var host: BluetoothDevice? = null
        private set

    // 押されているキー (usage → 押している指の数)。順序を保つため LinkedHashMap
    private val pressed = LinkedHashMap<Int, Int>()
    private val modCount = IntArray(8)
    private val consumerPressed = LinkedHashMap<Int, Int>()

    val adapterName: String get() = adapter?.name ?: "このスマホ"
    val isBluetoothOn: Boolean get() = adapter?.isEnabled == true

    /** ペアリング済みの PC (イヤホンやコントローラーなど、キーボードをつなげない機器は除く) */
    val bondedDevices: List<BluetoothDevice>
        get() = adapter?.bondedDevices.orEmpty().filter {
            it.bluetoothClass?.majorDeviceClass in PC_CLASSES
        }.sortedBy { it.name ?: it.address }

    private var stopped = false

    /** 停止後に遅れて届いた通知で、別モードの表示を上書きしない */
    private fun notify(connected: Boolean, detail: String) {
        if (!stopped) listener.onOutputState(connected, detail)
    }

    override fun start() {
        val a = adapter ?: return notify(false, "この端末は Bluetooth に対応していません")
        if (!a.isEnabled) return notify(false, "Bluetooth がオフです")
        notify(false, "Bluetooth キーボードを準備中…")
        a.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
    }

    override fun stop() {
        releaseAll()
        stopped = true
        handler.removeCallbacksAndMessages(null)
        val h = hid ?: return
        if (registered) h.unregisterApp()
        adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, h)
        hid = null; registered = false; host = null
    }

    fun connect(device: BluetoothDevice) {
        val h = hid ?: return
        host?.let { if (it != device) h.disconnect(it) }
        notify(false, "${device.name ?: device.address} に接続中…")
        h.connect(device)
    }

    fun disconnect() {
        host?.let { hid?.disconnect(it) }
    }

    // ------------------------------------------------------------------ 入力
    override fun keys(codes: List<String>, down: Boolean) {
        var kb = false
        var cons = false
        val d = if (down) 1 else -1
        for (c in codes) {
            HidMap.MODIFIER[c]?.let { bit -> modCount[bit] = (modCount[bit] + d).coerceAtLeast(0); kb = true }
                ?: HidMap.KEY[c]?.let { u -> count(pressed, u, d); kb = true }
                ?: HidMap.CONSUMER[c]?.let { u -> count(consumerPressed, u, d); cons = true }
        }
        if (kb) sendKeyboard()
        if (cons) sendConsumer()
    }

    override fun releaseAll() {
        val hadKeys = pressed.isNotEmpty() || modCount.any { it > 0 }
        val hadCons = consumerPressed.isNotEmpty()
        pressed.clear(); modCount.fill(0); consumerPressed.clear()
        if (hadKeys) sendKeyboard()
        if (hadCons) sendConsumer()
    }

    private fun count(map: LinkedHashMap<Int, Int>, usage: Int, d: Int) {
        val n = (map[usage] ?: 0) + d
        if (n > 0) map[usage] = n else map.remove(usage)
    }

    private fun keyboardReport(): ByteArray {
        val r = ByteArray(8)
        var mods = 0
        for (i in 0 until 8) if (modCount[i] > 0) mods = mods or (1 shl i)
        r[0] = mods.toByte()
        pressed.keys.take(6).forEachIndexed { i, u -> r[2 + i] = u.toByte() } // 同時 6 キーまで
        return r
    }

    private fun sendKeyboard() {
        val h = hid ?: return; val d = host ?: return
        h.sendReport(d, REPORT_KEYBOARD, keyboardReport())
    }

    private fun sendConsumer() {
        val h = hid ?: return; val d = host ?: return
        val u = consumerPressed.keys.lastOrNull() ?: 0
        h.sendReport(d, REPORT_CONSUMER, byteArrayOf((u and 0xff).toByte(), (u shr 8).toByte()))
    }

    // ------------------------------------------------------------------ 登録 (失敗したら少し待って再試行)
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var retries = 0

    private fun register() {
        val h = hid ?: return
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "Touch Keyboard", "Touch Keyboard (Android)", "Touch Keyboard",
            BluetoothHidDevice.SUBCLASS1_KEYBOARD, HidMap.DESCRIPTOR,
        )
        if (!h.registerApp(sdp, null, null, context.mainExecutor, callback)) retryRegister()
    }

    /** アプリを再起動した直後などは、前の登録が残っていて失敗することがあるので再試行する */
    private fun retryRegister() {
        if (stopped) return
        if (retries >= MAX_RETRIES) {
            notify(false, "Bluetooth キーボードを登録できませんでした — アプリを開き直してください")
            return
        }
        retries++
        notify(false, "Bluetooth キーボードを準備中…")
        handler.postDelayed({
            if (!stopped) { hid?.unregisterApp(); register() }
        }, 1500)
    }

    // ------------------------------------------------------------------ Bluetooth コールバック
    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            this@BluetoothOutput.registered = registered
            if (!registered) {
                host = null
                if (!stopped) retryRegister()
                return
            }
            retries = 0
            // 前回つないだ PC があれば自動で再接続
            val target = pluggedDevice ?: bondedDevices.find { it.address == lastHost() }
            if (target != null) connect(target)
            else notify(false, "未接続 — メニューから PC に接続してください")
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    host = device
                    saveHost(device.address)
                    notify(true, "接続中: ${device.name ?: device.address}")
                }
                BluetoothProfile.STATE_DISCONNECTED -> if (host == null || host == device) {
                    host = null
                    pressed.clear(); modCount.fill(0); consumerPressed.clear()
                    notify(false, "未接続 — メニューから PC に接続してください")
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val h = hid ?: return
            when (id.toInt()) {
                REPORT_KEYBOARD -> h.replyReport(device, type, id, keyboardReport())
                REPORT_CONSUMER -> h.replyReport(device, type, id, ByteArray(2))
                else -> h.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID)
            }
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            hid?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS) // LED 状態などは使わない
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            hid = proxy as BluetoothHidDevice
            if (stopped) return
            register()
        }

        override fun onServiceDisconnected(profile: Int) {
            hid = null; registered = false; host = null
            notify(false, "Bluetooth が切断されました")
        }
    }

    companion object {
        const val REPORT_KEYBOARD = 1
        const val REPORT_CONSUMER = 2
        private const val MAX_RETRIES = 5
        private val PC_CLASSES = setOf(
            android.bluetooth.BluetoothClass.Device.Major.COMPUTER,
            android.bluetooth.BluetoothClass.Device.Major.UNCATEGORIZED,
            android.bluetooth.BluetoothClass.Device.Major.MISC,
        )
    }
}

/** キー名 → USB HID の usage */
object HidMap {
    /** Report 1 = キーボード (修飾 1 バイト + 予約 + 6 キー), Report 2 = コンシューマ (音量など, 16bit) */
    val DESCRIPTOR = byteArrayOf(
        0x05, 0x01, 0x09, 0x06, 0xA1.toByte(), 0x01,
        0x85.toByte(), 0x01,
        0x05, 0x07, 0x19, 0xE0.toByte(), 0x29, 0xE7.toByte(), 0x15, 0x00, 0x25, 0x01,
        0x75, 0x01, 0x95.toByte(), 0x08, 0x81.toByte(), 0x02,
        0x95.toByte(), 0x01, 0x75, 0x08, 0x81.toByte(), 0x01,
        0x95.toByte(), 0x05, 0x75, 0x01, 0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x91.toByte(), 0x02,
        0x95.toByte(), 0x01, 0x75, 0x03, 0x91.toByte(), 0x01,
        0x95.toByte(), 0x06, 0x75, 0x08, 0x15, 0x00, 0x26, 0xFF.toByte(), 0x00,
        0x05, 0x07, 0x19, 0x00, 0x2A, 0xFF.toByte(), 0x00, 0x81.toByte(), 0x00,
        0xC0.toByte(),
        0x05, 0x0C, 0x09, 0x01, 0xA1.toByte(), 0x01,
        0x85.toByte(), 0x02, 0x15, 0x00, 0x26, 0xFF.toByte(), 0x03, 0x19, 0x00, 0x2A, 0xFF.toByte(), 0x03,
        0x75, 0x10, 0x95.toByte(), 0x01, 0x81.toByte(), 0x00,
        0xC0.toByte(),
    )

    /** 修飾キー → 修飾バイトのビット位置 */
    val MODIFIER = mapOf(
        "ControlLeft" to 0, "ShiftLeft" to 1, "AltLeft" to 2, "MetaLeft" to 3,
        "ControlRight" to 4, "ShiftRight" to 5, "AltRight" to 6, "MetaRight" to 7,
    )

    val KEY: Map<String, Int> = HashMap<String, Int>().apply {
        "ABCDEFGHIJKLMNOPQRSTUVWXYZ".forEachIndexed { i, c -> put("Key$c", 0x04 + i) }
        for (n in 1..9) put("Digit$n", 0x1D + n)
        put("Digit0", 0x27)
        putAll(listOf(
            "Enter" to 0x28, "Escape" to 0x29, "Backspace" to 0x2A, "Tab" to 0x2B, "Space" to 0x2C,
            "Minus" to 0x2D, "Equal" to 0x2E, "BracketLeft" to 0x2F, "BracketRight" to 0x30, "Backslash" to 0x31,
            "Semicolon" to 0x33, "Quote" to 0x34, "Backquote" to 0x35, "Comma" to 0x36, "Period" to 0x37,
            "Slash" to 0x38, "CapsLock" to 0x39,
            "PrintScreen" to 0x46, "ScrollLock" to 0x47, "Pause" to 0x48, "Insert" to 0x49, "Home" to 0x4A,
            "PageUp" to 0x4B, "Delete" to 0x4C, "End" to 0x4D, "PageDown" to 0x4E,
            "ArrowRight" to 0x4F, "ArrowLeft" to 0x50, "ArrowDown" to 0x51, "ArrowUp" to 0x52,
            "NumLock" to 0x53, "NumpadDivide" to 0x54, "NumpadMultiply" to 0x55, "NumpadSubtract" to 0x56,
            "NumpadAdd" to 0x57, "NumpadEnter" to 0x58, "Numpad0" to 0x62, "NumpadDecimal" to 0x63,
            "IntlBackslash" to 0x64, "ContextMenu" to 0x65,
            // 日本語キーボード用 (International1〜5)
            "IntlRo" to 0x87, "KanaMode" to 0x88, "IntlYen" to 0x89, "Convert" to 0x8A, "NonConvert" to 0x8B,
        ))
        for (n in 1..9) put("Numpad$n", 0x58 + n)
        for (n in 1..12) put("F$n", 0x39 + n)
        for (n in 13..24) put("F$n", 0x68 + (n - 13))
    }

    /** メディアキー → Consumer usage */
    val CONSUMER = mapOf(
        "AudioVolumeMute" to 0xE2, "AudioVolumeUp" to 0xE9, "AudioVolumeDown" to 0xEA,
        "MediaPlayPause" to 0xCD, "MediaTrackNext" to 0xB5, "MediaTrackPrevious" to 0xB6, "MediaStop" to 0xB7,
    )
}

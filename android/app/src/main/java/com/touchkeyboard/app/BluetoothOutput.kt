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
import android.os.Process
import android.os.SystemClock
import android.util.Log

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
    @Volatile private var hid: BluetoothHidDevice? = null
    private var registered = false
    @Volatile var host: BluetoothDevice? = null
        private set

    // 押されているキー (usage → 押している指の数)。UI スレッドだけが触る
    private val keyCount = IntArray(256)
    private val modCount = IntArray(8)
    private val consumerPressed = LinkedHashMap<Int, Int>()
    @Volatile private var mouseButtons = 0

    val adapterName: String get() = adapter?.name ?: "このスマホ"
    val isBluetoothOn: Boolean get() = adapter?.isEnabled == true

    /** ペアリング済みの PC (イヤホンやコントローラーなど、キーボードをつなげない機器は除く) */
    val bondedDevices: List<BluetoothDevice>
        get() = adapter?.bondedDevices.orEmpty().filter {
            it.bluetoothClass?.majorDeviceClass in PC_CLASSES
        }.sortedBy { it.name ?: it.address }

    @Volatile private var stopped = false

    /** 停止後に遅れて届いた通知で、別モードの表示を上書きしない */
    private fun notify(connected: Boolean, detail: String) {
        if (!stopped) listener.onOutputState(connected, detail)
    }

    override fun start() {
        val a = adapter ?: return notify(false, "この端末は Bluetooth に対応していません")
        if (!a.isEnabled) return notify(false, "Bluetooth がオフです")
        notify(false, "Bluetooth キーボードを準備中…")
        sender.start()
        a.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
    }

    override fun stop() {
        releaseAll()
        stopped = true
        synchronized(lock) { (lock as Object).notifyAll() }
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
    // UI スレッドは「押されているキーの状態」を更新してキューに積むだけ。
    // 実際の送信 (Bluetooth サービスへの呼び出し) は専用スレッドで行うので、タッチ処理が待たされない。
    override fun keys(codes: List<String>, down: Boolean) {
        var kb = false
        var cons = false
        val d = if (down) 1 else -1
        if (down) totalDowns++
        for (c in codes) {
            HidMap.MODIFIER[c]?.let { bit -> modCount[bit] = (modCount[bit] + d).coerceAtLeast(0); kb = true }
                ?: HidMap.KEY[c]?.let { u -> keyCount[u] = (keyCount[u] + d).coerceAtLeast(0); kb = true }
                ?: HidMap.CONSUMER[c]?.let { u -> count(consumerPressed, u, d); cons = true }
        }
        if (kb) enqueue(Report(REPORT_KEYBOARD, keyboardReport(), true))
        if (cons) enqueue(Report(REPORT_CONSUMER, consumerReport(), false))
    }

    override fun releaseAll() {
        val hadKeys = keyCount.any { it > 0 } || modCount.any { it > 0 }
        val hadCons = consumerPressed.isNotEmpty()
        keyCount.fill(0); modCount.fill(0); consumerPressed.clear()
        if (hadKeys) enqueue(Report(REPORT_KEYBOARD, keyboardReport(), true))
        if (hadCons) enqueue(Report(REPORT_CONSUMER, consumerReport(), false))
    }

    // ------------------------------------------------------------------ マウス (タッチパッド)
    // 移動とホイールは送信スレッドが送るときにまとめて 1 回分にする (回線が混んでいても溜まらない)
    private var accDx = 0
    private var accDy = 0
    private var accWheelTicks = 0
    private var accPanTicks = 0

    override fun mouseMove(dx: Int, dy: Int) {
        synchronized(lock) { accDx += dx; accDy += dy; (lock as Object).notifyAll() }
    }

    override fun mouseWheel(ticks: Int) {
        synchronized(lock) { accWheelTicks += ticks; (lock as Object).notifyAll() }
    }

    override fun mouseHWheel(ticks: Int) {
        synchronized(lock) { accPanTicks += ticks; (lock as Object).notifyAll() }
    }

    override fun mouseButton(button: Int, down: Boolean) {
        mouseButtons = if (down) mouseButtons or button else mouseButtons and button.inv()
        synchronized(lock) {
            // クリックより前の移動を先に送る (順番を守る)
            takeMotionLocked()?.let { queue.addLast(it) }
            queue.addLast(Report(REPORT_MOUSE, byteArrayOf(mouseButtons.toByte(), 0, 0, 0, 0), false))
            totalQueued++
            (lock as Object).notifyAll()
        }
    }

    private fun hasMotionLocked() = accDx != 0 || accDy != 0 || accWheelTicks / 8 != 0 || accPanTicks / 8 != 0

    /** 溜まった移動量から 1 回分のマウスレポートを作る (±127 を超えた分は次回へ) */
    private fun takeMotionLocked(): Report? {
        if (!hasMotionLocked()) return null
        val x = accDx.coerceIn(-127, 127); val y = accDy.coerceIn(-127, 127)
        val w = (accWheelTicks / 8).coerceIn(-127, 127) // HID のホイールは 1 ノッチ単位
        val p = (accPanTicks / 8).coerceIn(-127, 127)
        accDx -= x; accDy -= y; accWheelTicks -= w * 8; accPanTicks -= p * 8
        return Report(REPORT_MOUSE, byteArrayOf(mouseButtons.toByte(), x.toByte(), y.toByte(), w.toByte(), p.toByte()), false, motion = true)
    }

    private fun count(map: LinkedHashMap<Int, Int>, usage: Int, d: Int) {
        val n = (map[usage] ?: 0) + d
        if (n > 0) map[usage] = n else map.remove(usage)
    }

    /** NKRO: [修飾 1 バイト][usage 0x00〜0x9F のビットマップ 20 バイト]。何キー同時に押しても全部届く */
    private fun keyboardReport(): ByteArray {
        val r = ByteArray(1 + HidMap.BITMAP_BYTES)
        var mods = 0
        for (i in 0 until 8) if (modCount[i] > 0) mods = mods or (1 shl i)
        r[0] = mods.toByte()
        for (u in 0 until HidMap.BITMAP_BYTES * 8) {
            if (keyCount[u] > 0) r[1 + u / 8] = (r[1 + u / 8].toInt() or (1 shl (u % 8))).toByte()
        }
        return r
    }

    private fun consumerReport(): ByteArray {
        val u = consumerPressed.keys.lastOrNull() ?: 0
        return byteArrayOf((u and 0xff).toByte(), (u shr 8).toByte())
    }

    // ------------------------------------------------------------------ 送信スレッド
    private class Report(val id: Int, val data: ByteArray, val keyboard: Boolean, val motion: Boolean = false) {
        val queuedAt = SystemClock.uptimeMillis()
    }

    // 動作確認用の累計カウンタ (logcat の TKHid に出る)
    @Volatile private var totalDowns = 0
    @Volatile private var totalQueued = 0
    @Volatile private var totalSent = 0
    @Volatile private var totalCongested = 0
    @Volatile private var totalCollapsed = 0

    private val lock = Any()
    private val queue = ArrayDeque<Report>()
    private var lastQueued: ByteArray? = null

    private fun enqueue(r: Report) {
        synchronized(lock) {
            if (r.keyboard) {
                if (lastQueued?.contentEquals(r.data) == true) return // 変化なし
                lastQueued = r.data
            }
            queue.addLast(r)
            totalQueued++
            (lock as Object).notifyAll()
        }
    }

    /**
     * 送信待ちが溜まったとき、途中の状態を間引く。
     * ただし「その状態の間だけ押されていたキー」がある状態 (= 素早いタップ) は残すので、入力は失われない。
     */
    private fun collapse() {
        var i = 1
        while (queue.size >= 3 && i < queue.size - 1) {
            val a = queue[i - 1]; val b = queue[i]; val c = queue[i + 1]
            if (a.keyboard && b.keyboard && c.keyboard && covered(b.data, a.data, c.data)) { queue.removeAt(i); totalCollapsed++ } else i++
        }
    }

    private fun covered(b: ByteArray, a: ByteArray, c: ByteArray): Boolean {
        for (j in b.indices) if (b[j].toInt() and (a[j].toInt() or c[j].toInt()).inv() != 0) return false
        return true
    }

    private val sender = Thread({
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
        var backoff = 1L
        var maxDelay = 0L; var maxBacklog = 0
        var loggedSent = 0
        while (!stopped) {
            val r: Report
            synchronized(lock) {
                while (queue.isEmpty() && !hasMotionLocked() && !stopped) {
                    (lock as Object).wait(500)
                    // 待機中に、まだ記録していない送信があれば記録する (最後の分が漏れないように)
                    if (queue.isEmpty() && !hasMotionLocked() && totalSent != loggedSent) {
                        Log.i(TAG, "downs=$totalDowns queued=$totalQueued sent=$totalSent congested=$totalCongested " +
                            "collapsed=$totalCollapsed maxDelay=${maxDelay}ms maxBacklog=$maxBacklog")
                        loggedSent = totalSent; maxDelay = 0; maxBacklog = 0
                    }
                }
                if (stopped) return@Thread
                maxBacklog = maxOf(maxBacklog, queue.size)
                collapse()
                r = queue.firstOrNull() ?: takeMotionLocked()!!
            }
            val h = hid; val d = host
            if (h == null || d == null) {
                synchronized(lock) { queue.clear(); lastQueued = null; accDx = 0; accDy = 0; accWheelTicks = 0; accPanTicks = 0 }
                continue
            }
            val ok = try { h.sendReport(d, r.id, r.data) } catch (e: Exception) { false }
            if (ok) {
                if (!r.motion) synchronized(lock) { if (queue.firstOrNull() === r) queue.removeFirst() }
                totalSent++
                maxDelay = maxOf(maxDelay, SystemClock.uptimeMillis() - r.queuedAt)
                backoff = 1
            } else {
                // 回線が混んでいて受け付けられなかった。捨てずに少し待って同じ (または最新の) 状態を送り直す
                totalCongested++
                if (r.motion) synchronized(lock) { // 送れなかった移動量は捨てずに戻す
                    accDx += r.data[1]; accDy += r.data[2]; accWheelTicks += r.data[3] * 8; accPanTicks += r.data[4] * 8
                }
                SystemClock.sleep(backoff)
                backoff = minOf(backoff * 2, 16)
            }
        }
    }, "tk-hid-send").apply { isDaemon = true }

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
                    keyCount.fill(0); modCount.fill(0); consumerPressed.clear()
                    mouseButtons = 0
                    synchronized(lock) { queue.clear(); lastQueued = null; accDx = 0; accDy = 0; accWheelTicks = 0; accPanTicks = 0 }
                    notify(false, "未接続 — メニューから PC に接続してください")
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val h = hid ?: return
            when (id.toInt()) {
                REPORT_KEYBOARD -> h.replyReport(device, type, id, ByteArray(1 + HidMap.BITMAP_BYTES))
                REPORT_CONSUMER -> h.replyReport(device, type, id, ByteArray(2))
                REPORT_MOUSE -> h.replyReport(device, type, id, ByteArray(5))
                // keyboardReport() は UI スレッドの状態を読むので、ここでは空の状態を返す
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
        const val REPORT_MOUSE = 3
        private const val MAX_RETRIES = 5
        private const val TAG = "TKHid"
        private val PC_CLASSES = setOf(
            android.bluetooth.BluetoothClass.Device.Major.COMPUTER,
            android.bluetooth.BluetoothClass.Device.Major.UNCATEGORIZED,
            android.bluetooth.BluetoothClass.Device.Major.MISC,
        )
    }
}

/** キー名 → USB HID の usage */
object HidMap {
    /** ビットマップで表せる usage の数 (0x00〜0x9F) = 160 ビット */
    const val BITMAP_BYTES = 20

    /**
     * Report 1 = キーボード (NKRO: 修飾 8 ビット + usage 0x00〜0x9F のビットマップ 160 ビット)
     * Report 2 = コンシューマ (音量など, 16 ビット)
     */
    val DESCRIPTOR = byteArrayOf(
        0x05, 0x01, 0x09, 0x06, 0xA1.toByte(), 0x01,
        0x85.toByte(), 0x01,
        // 修飾キー
        0x05, 0x07, 0x19, 0xE0.toByte(), 0x29, 0xE7.toByte(), 0x15, 0x00, 0x25, 0x01,
        0x75, 0x01, 0x95.toByte(), 0x08, 0x81.toByte(), 0x02,
        // キーのビットマップ
        0x05, 0x07, 0x19, 0x00, 0x29, 0x9F.toByte(), 0x15, 0x00, 0x25, 0x01,
        0x75, 0x01, 0x95.toByte(), 0xA0.toByte(), 0x81.toByte(), 0x02,
        // LED (PC → スマホ。使わないが標準的なキーボードとして宣言)
        0x95.toByte(), 0x05, 0x75, 0x01, 0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x91.toByte(), 0x02,
        0x95.toByte(), 0x01, 0x75, 0x03, 0x91.toByte(), 0x01,
        0xC0.toByte(),
        0x05, 0x0C, 0x09, 0x01, 0xA1.toByte(), 0x01,
        0x85.toByte(), 0x02, 0x15, 0x00, 0x26, 0xFF.toByte(), 0x03, 0x19, 0x00, 0x2A, 0xFF.toByte(), 0x03,
        0x75, 0x10, 0x95.toByte(), 0x01, 0x81.toByte(), 0x00,
        0xC0.toByte(),
        // Report 3 = マウス (ボタン 3 つ + X/Y/縦ホイール/横ホイール 各 -127〜127, 相対値)
        0x05, 0x01, 0x09, 0x02, 0xA1.toByte(), 0x01,
        0x85.toByte(), 0x03, 0x09, 0x01, 0xA1.toByte(), 0x00,
        0x05, 0x09, 0x19, 0x01, 0x29, 0x03, 0x15, 0x00, 0x25, 0x01,
        0x95.toByte(), 0x03, 0x75, 0x01, 0x81.toByte(), 0x02,
        0x95.toByte(), 0x01, 0x75, 0x05, 0x81.toByte(), 0x01,
        0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38, 0x15, 0x81.toByte(), 0x25, 0x7F,
        0x75, 0x08, 0x95.toByte(), 0x03, 0x81.toByte(), 0x06,
        // 横ホイール (Consumer: AC Pan)
        0x05, 0x0C, 0x0A, 0x38, 0x02, 0x15, 0x81.toByte(), 0x25, 0x7F, 0x75, 0x08, 0x95.toByte(), 0x01, 0x81.toByte(), 0x06,
        0xC0.toByte(), 0xC0.toByte(),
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

package com.touchkeyboard.app

/**
 * キー入力の出力先。有線 (USB) と無線 (Bluetooth) は完全に別の実装で、
 * 同時に動くのはどちらか一方だけ (MainActivity が切り替える)。
 */
interface KeyOutput {
    fun start()
    fun stop()
    fun keys(codes: List<String>, down: Boolean)
    fun releaseAll()

    // タッチパッド用 (マウス)
    fun mouseMove(dx: Int, dy: Int)
    /** button: 1 = 左, 2 = 右 */
    fun mouseButton(button: Int, down: Boolean)
    /** 1 tick = 1/8 ノッチ。正 = 上 (奥) へスクロール */
    fun mouseWheel(ticks: Int)
    /** 横スクロール。1 tick = 1/8 ノッチ。正 = 右へ */
    fun mouseHWheel(ticks: Int)
}

interface OutputListener {
    /** connected: PC につながっているか / detail: バーに出す補足 (遅延、接続先名、案内文) */
    fun onOutputState(connected: Boolean, detail: String)
}

/** 有線: USB (adb reverse) 経由で PC の server.py に送る */
class WiredOutput(
    private val listener: OutputListener,
    private val jis: () -> Boolean,
    private val repeat: () -> Boolean,
) : KeyOutput, Connection.Listener {

    private var conn: Connection? = null
    private var connected = false

    override fun start() {
        listener.onOutputState(false, NOT_CONNECTED)
        conn = Connection(MainActivity.PORT, this).also { it.start() }
    }

    override fun stop() {
        conn?.stop()
        conn = null
    }

    override fun keys(codes: List<String>, down: Boolean) {
        val out = ByteArray(codes.size * 3)
        var n = 0
        for (c in codes) {
            val b = Keys.encode(c, down, jis(), repeat()) ?: continue
            b.copyInto(out, n); n += 3
        }
        if (n > 0) conn?.send(if (n == out.size) out else out.copyOf(n))
    }

    override fun releaseAll() {
        conn?.send(byteArrayOf(5, 0, 0))
    }

    // マウス: 7 = 移動 (dx, dy は符号付き 1 バイト), 8 = ボタン (button, down), 9 / 10 = 縦 / 横ホイール (ticks 符号付き)
    override fun mouseMove(dx: Int, dy: Int) {
        val out = ArrayList<Byte>()
        var x = dx; var y = dy
        while (x != 0 || y != 0) { // 1 回で送れるのは ±127 まで
            val sx = x.coerceIn(-127, 127); val sy = y.coerceIn(-127, 127)
            out += 7; out += sx.toByte(); out += sy.toByte()
            x -= sx; y -= sy
        }
        if (out.isNotEmpty()) conn?.send(out.toByteArray())
    }

    override fun mouseButton(button: Int, down: Boolean) {
        conn?.send(byteArrayOf(8, button.toByte(), (if (down) 1 else 0).toByte()))
    }

    override fun mouseWheel(ticks: Int) = sendWheel(9, ticks)

    override fun mouseHWheel(ticks: Int) = sendWheel(10, ticks) // 10 = 横ホイール

    private fun sendWheel(op: Int, ticks: Int) {
        val out = ArrayList<Byte>()
        var t = ticks
        while (t != 0) {
            val s = t.coerceIn(-127, 127)
            out += op.toByte(); out += s.toByte(); out += 0
            t -= s
        }
        if (out.isNotEmpty()) conn?.send(out.toByteArray())
    }

    override fun onConnectionChanged(connected: Boolean) {
        if (conn == null) return // 停止後に遅れて届いた通知は無視
        this.connected = connected
        listener.onOutputState(connected, if (connected) "" else NOT_CONNECTED)
    }

    override fun onRtt(ms: Double) {
        if (conn != null && connected) listener.onOutputState(true, String.format("%.1f ms", ms))
    }

    companion object {
        const val NOT_CONNECTED = "未接続 — USB で PC につなぎ、PC でサーバーを起動してください"
    }
}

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

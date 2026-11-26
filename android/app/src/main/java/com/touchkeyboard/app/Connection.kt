package com.touchkeyboard.app

import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * PC サーバーとの接続。
 * USB 接続時に PC 側が `adb reverse tcp:8765 tcp:8765` を設定するので、
 * スマホからは 127.0.0.1:8765 へつなぐだけで USB 経由で PC に届く。
 *
 * プロトコル: 接続直後に双方が "TKB1" を送り合い、以降は 3 バイト単位のコマンド。
 */
class Connection(private val port: Int, private val listener: Listener) {
    interface Listener {
        fun onConnectionChanged(connected: Boolean)
        fun onRtt(ms: Double)
    }

    private val main = Handler(Looper.getMainLooper())
    private val queue = LinkedBlockingQueue<ByteArray>()
    private val pingSent = LongArray(256)
    @Volatile private var running = false
    @Volatile private var socket: Socket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile var connected = false
        private set

    fun start() {
        if (running) return
        running = true
        Thread(::connectLoop, "tk-conn").apply { isDaemon = true; start() }
        Thread(::sendLoop, "tk-send").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
    }

    fun stop() {
        running = false
        closeSocket()
        queue.offer(ByteArray(0)) // 送信スレッドを起こす
    }

    /** UI スレッドから呼ぶ。送信は専用スレッドで即座に行う */
    fun send(bytes: ByteArray) {
        if (connected && bytes.isNotEmpty()) queue.offer(bytes)
    }

    private fun connectLoop() {
        while (running) {
            try {
                Socket().use { s ->
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress("127.0.0.1", port), 1500)
                    s.soTimeout = 8000
                    val o = s.getOutputStream()
                    o.write(MAGIC); o.flush()
                    val input = s.getInputStream()
                    val hello = ByteArray(4)
                    readFully(input, hello)
                    if (!hello.contentEquals(MAGIC)) throw IOException("bad hello")
                    socket = s; out = o
                    setConnected(true)
                    val buf = ByteArray(3)
                    while (running) {
                        readFully(input, buf)
                        if (buf[0].toInt() == 6) {
                            val t = pingSent[buf[1].toInt() and 0xff]
                            if (t != 0L) {
                                val ms = (System.nanoTime() - t) / 1e6
                                main.post { listener.onRtt(ms) }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
            out = null; socket = null
            setConnected(false)
            if (running) try { Thread.sleep(500) } catch (_: InterruptedException) {}
        }
    }

    private fun sendLoop() {
        var seq = 0
        var lastPing = 0L
        while (running) {
            val b = queue.poll(500, TimeUnit.MILLISECONDS)
            val o = out ?: continue
            try {
                if (b != null && b.isNotEmpty()) o.write(b)
                val now = System.nanoTime()
                if (now - lastPing > 2_000_000_000L) { // 2 秒ごとに ping (生存確認 + 遅延計測)
                    seq = (seq + 1) and 0xff
                    pingSent[seq] = now
                    o.write(byteArrayOf(6, seq.toByte(), 0))
                    lastPing = now
                }
            } catch (_: IOException) {
                closeSocket()
            }
        }
    }

    private fun setConnected(c: Boolean) {
        if (connected == c) return
        connected = c
        if (!c) queue.clear()
        main.post { listener.onConnectionChanged(c) }
    }

    private fun closeSocket() {
        try { socket?.close() } catch (_: IOException) {}
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var n = 0
        while (n < buf.size) {
            val r = input.read(buf, n, buf.size - n)
            if (r < 0) throw IOException("eof")
            n += r
        }
    }

    companion object {
        val MAGIC = "TKB1".toByteArray()
    }
}

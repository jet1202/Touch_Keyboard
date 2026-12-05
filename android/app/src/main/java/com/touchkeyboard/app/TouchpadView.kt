package com.touchkeyboard.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * タッチパッド (Windows の高精度タッチパッドと同じ操作)
 *  - 1 本指でなぞる            → カーソル移動 (速く動かすほど遠くまで)
 *  - 1 本指でタップ            → 左クリック (2 回タップでダブルクリック)
 *  - タップしてすぐ触れてドラッグ → 左ボタンを押したまま移動 (範囲選択・ドラッグ&ドロップ)
 *  - 2 本指でタップ            → 右クリック
 *  - 2 本指でなぞる            → スクロール (縦・横・斜め。離すと慣性で少し続く)
 *  - 2 本指を広げる/狭める      → ズーム (Ctrl + ホイール)
 */
class TouchpadView(context: Context) : View(context) {

    interface Callbacks {
        fun mouseMove(dx: Int, dy: Int)
        fun mouseButton(button: Int, down: Boolean)
        /** 縦スクロール。1 tick = 1/8 ノッチ、正 = 上へ */
        fun mouseWheel(ticks: Int)
        /** 横スクロール。1 tick = 1/8 ノッチ、正 = 右へ */
        fun mouseHWheel(ticks: Int)
        /** ズーム中は Ctrl を押したままにする */
        fun zoomModifier(down: Boolean)
    }

    var callbacks: Callbacks? = null
    var haptics = true
    /** ポインターの速さ (1.0 = 普通) */
    var speed = 1f
    /** true: 指の動きに合わせて画面が動く (Windows のタッチパッドの既定と同じ) */
    var naturalScroll = true

    private enum class Mode { IDLE, TAP1, MOVE, DRAG_WAIT, DRAG, TWO, SCROLL, ZOOM, DONE }
    private enum class Axis { FREE, VERTICAL, HORIZONTAL }

    private var mode = Mode.IDLE
    private var axis = Axis.FREE
    private var downTime = 0L
    private var lastTime = 0L
    private var startX = 0f; private var startY = 0f
    private var lastX = 0f; private var lastY = 0f
    private var remX = 0f; private var remY = 0f
    private var remWheelV = 0f; private var remWheelH = 0f; private var remZoom = 0f
    private var leftHeld = false
    private var ctrlHeld = false

    // 直前のタップ (タップ&ドラッグの判定用)
    private var lastTapUpTime = 0L
    private var lastTapX = 0f; private var lastTapY = 0f

    // 2 本指 (それぞれの指の ID と、触れたときの位置)
    private var id0 = -1; private var id1 = -1
    private var s0x = 0f; private var s0y = 0f; private var s1x = 0f; private var s1y = 0f
    private var cx = 0f; private var cy = 0f; private var dist = 0f
    private var startDist = 0f; private var lastDist = 0f

    // スクロールの速さ (dp/ms) — 慣性スクロール用
    private var velX = 0f; private var velY = 0f; private var lastScrollTime = 0L

    private val dp = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = 0xFF5C6170.toInt() }
    private val area = RectF()

    init {
        isHapticFeedbackEnabled = true
    }

    // ------------------------------------------------------------------ ジェスチャー
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestUnbufferedDispatch(e) // 画面更新を待たずに毎回の動きを受け取る
                stopFling()                  // 慣性スクロール中に触れたら止める (本物と同じ)
                downTime = e.eventTime; lastTime = e.eventTime
                startX = e.x; startY = e.y; lastX = e.x; lastY = e.y
                remX = 0f; remY = 0f
                // 直前のタップのすぐ後・近くで触れた → タップ&ドラッグ (左ボタンを押す)
                mode = if (e.eventTime - lastTapUpTime < TAP_DRAG_MS &&
                    hypot(e.x - lastTapX, e.y - lastTapY) < TAP_DRAG_RADIUS_DP * dp) {
                    setLeft(true); Mode.DRAG_WAIT
                } else Mode.TAP1
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (e.pointerCount == 2 && (mode == Mode.TAP1 || mode == Mode.MOVE)) {
                    mode = Mode.TWO
                    id0 = e.getPointerId(0); id1 = e.getPointerId(1)
                    s0x = e.getX(0); s0y = e.getY(0); s1x = e.getX(1); s1y = e.getY(1)
                    twoFinger(e); startX = cx; startY = cy; lastX = cx; lastY = cy
                    startDist = dist; lastDist = dist
                    remWheelV = 0f; remWheelH = 0f; remZoom = 0f
                    velX = 0f; velY = 0f; lastScrollTime = e.eventTime
                } else if (mode != Mode.DRAG && mode != Mode.DRAG_WAIT) {
                    endTwoFinger(fling = false)
                    mode = Mode.DONE // 3 本指以上は何もしない
                }
            }
            MotionEvent.ACTION_MOVE -> when {
                e.pointerCount == 1 && mode in ONE_FINGER -> {
                    val x = e.getX(0); val y = e.getY(0)
                    if (hypot(x - startX, y - startY) > slop) {
                        if (mode == Mode.TAP1) mode = Mode.MOVE
                        if (mode == Mode.DRAG_WAIT) mode = Mode.DRAG
                    }
                    if (mode == Mode.MOVE || mode == Mode.DRAG) move(x - lastX, y - lastY, e.eventTime - lastTime)
                    lastX = x; lastY = y; lastTime = e.eventTime
                }
                e.pointerCount >= 2 && (mode == Mode.TWO || mode == Mode.SCROLL || mode == Mode.ZOOM) -> {
                    twoFinger(e)
                    if (mode == Mode.TWO) classifyTwoFinger(e)
                    when (mode) {
                        Mode.SCROLL -> scroll(cx - lastX, cy - lastY, e.eventTime)
                        Mode.ZOOM -> zoom(dist, lastDist)
                        else -> {}
                    }
                    lastX = cx; lastY = cy; lastDist = dist
                }
                else -> {}
            }
            MotionEvent.ACTION_POINTER_UP -> {
                when (mode) {
                    Mode.TWO -> if (e.eventTime - downTime < TWO_TAP_MS) click(BUTTON_RIGHT)
                    Mode.SCROLL -> endTwoFinger(fling = e.eventTime - lastScrollTime < FLING_IDLE_MS)
                    Mode.ZOOM -> endTwoFinger(fling = false)
                    else -> {}
                }
                // ドラッグ中に 2 本目を置いて離した場合はドラッグを続ける。それ以外は残った指で何もしない
                if (mode == Mode.DRAG || mode == Mode.DRAG_WAIT) {
                    val keep = if (e.actionIndex == 0) 1 else 0 // 残った指の位置から続ける (カーソルが飛ばないように)
                    lastX = e.getX(keep); lastY = e.getY(keep)
                } else mode = Mode.DONE
            }
            MotionEvent.ACTION_UP -> {
                when (mode) {
                    Mode.TAP1 -> if (e.eventTime - downTime < TAP_MS) {
                        click(BUTTON_LEFT)
                        lastTapUpTime = e.eventTime; lastTapX = e.x; lastTapY = e.y
                    }
                    Mode.DRAG_WAIT, Mode.DRAG -> {
                        setLeft(false) // 動かさずに離した場合はこれで 2 回目のクリック (= ダブルクリック) になる
                        lastTapUpTime = 0L
                    }
                    else -> {}
                }
                endTwoFinger(fling = false)
                mode = Mode.IDLE
            }
            MotionEvent.ACTION_CANCEL -> {
                setLeft(false); endTwoFinger(fling = false)
                mode = Mode.IDLE
            }
        }
        invalidate()
        return true
    }

    private fun twoFinger(e: MotionEvent) {
        val x0 = e.getX(0); val y0 = e.getY(0); val x1 = e.getX(1); val y1 = e.getY(1)
        cx = (x0 + x1) / 2; cy = (y0 + y1) / 2
        dist = hypot(x1 - x0, y1 - y0)
    }

    /** 2 本指: 同じ向きに動いたらスクロール、逆向きに動いて間隔がはっきり変わったらズーム */
    private fun classifyTwoFinger(e: MotionEvent) {
        val i0 = e.findPointerIndex(id0); val i1 = e.findPointerIndex(id1)
        if (i0 < 0 || i1 < 0) return
        val r = TwoFingerClassifier.classify(
            s0x / dp, s0y / dp, s1x / dp, s1y / dp,
            e.getX(i0) / dp, e.getY(i0) / dp, e.getX(i1) / dp, e.getY(i1) / dp,
            slop / dp,
        )
        when (r) {
            TwoFingerClassifier.Result.ZOOM -> {
                mode = Mode.ZOOM
                if (!ctrlHeld) { ctrlHeld = true; callbacks?.zoomModifier(true) }
            }
            TwoFingerClassifier.Result.SCROLL -> {
                mode = Mode.SCROLL
                // ほぼ真っすぐなら軸に沿わせる (縦スクロール中に横へずれない)。斜めは自由に
                val ax = abs(cx - startX); val ay = abs(cy - startY)
                axis = when {
                    ay > ax * AXIS_LOCK_RATIO -> Axis.VERTICAL
                    ax > ay * AXIS_LOCK_RATIO -> Axis.HORIZONTAL
                    else -> Axis.FREE
                }
            }
            TwoFingerClassifier.Result.UNDECIDED -> {}
        }
    }

    private fun endTwoFinger(fling: Boolean) {
        if (ctrlHeld) { ctrlHeld = false; callbacks?.zoomModifier(false) }
        if (fling && hypot(velX, velY) > FLING_MIN_SPEED) startFling()
    }

    private fun setLeft(down: Boolean) {
        if (leftHeld == down) return
        leftHeld = down
        callbacks?.mouseButton(BUTTON_LEFT, down)
    }

    /** 指の移動量 (px) → PC のカーソル移動量。速く動かすほど遠くまで動く (加速) */
    private fun move(dxPx: Float, dyPx: Float, dtMs: Long) {
        val dxDp = dxPx / dp; val dyDp = dyPx / dp
        val v = hypot(dxDp, dyDp) / max(dtMs, 1L) // dp/ms
        val gain = BASE_GAIN * speed * (1f + ACCEL * min(v, 2.5f))
        remX += dxDp * gain; remY += dyDp * gain
        val ox = remX.toInt(); val oy = remY.toInt()
        remX -= ox; remY -= oy
        if (ox != 0 || oy != 0) callbacks?.mouseMove(ox, oy)
    }

    /** 2 本指の移動 (px) → 縦横のホイール */
    private fun scroll(dxPx: Float, dyPx: Float, time: Long) {
        var dx = dxPx / dp; var dy = dyPx / dp
        if (axis == Axis.VERTICAL) dx = 0f
        if (axis == Axis.HORIZONTAL) dy = 0f
        val dt = max(time - lastScrollTime, 1L).toFloat()
        velX = velX * 0.5f + (dx / dt) * 0.5f // 直近の速さ (慣性スクロールの初速)
        velY = velY * 0.5f + (dy / dt) * 0.5f
        lastScrollTime = time
        emitScroll(dx, dy)
    }

    private fun emitScroll(dxDp: Float, dyDp: Float) {
        val sign = if (naturalScroll) 1f else -1f
        remWheelV += sign * dyDp / DP_PER_TICK   // 指が下へ = 上へスクロール (画面が指に付いてくる)
        remWheelH += -sign * dxDp / DP_PER_TICK  // 指が左へ = 右へスクロール
        val v = remWheelV.toInt(); val h = remWheelH.toInt()
        remWheelV -= v; remWheelH -= h
        if (v != 0) callbacks?.mouseWheel(v)
        if (h != 0) callbacks?.mouseHWheel(h)
    }

    /** 2 本指の間隔の変化 → Ctrl + ホイール (広げる = 拡大) */
    private fun zoom(now: Float, before: Float) {
        if (now <= 0f || before <= 0f) return
        remZoom += ln(now / before) * ZOOM_TICKS_PER_LN
        val t = remZoom.toInt()
        remZoom -= t
        if (t != 0) callbacks?.mouseWheel(t)
    }

    private fun click(button: Int) {
        callbacks?.mouseButton(button, true)
        callbacks?.mouseButton(button, false)
        if (haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    // ------------------------------------------------------------------ 慣性スクロール
    private var flinging = false
    private var flingLast = 0L
    private val flingFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!flinging) return
            val now = frameTimeNanos / 1_000_000
            val dt = (now - flingLast).coerceIn(1L, 50L).toFloat()
            flingLast = now
            emitScroll(velX * dt, velY * dt)
            val decay = exp(-dt / FLING_TIME_CONSTANT_MS)
            velX *= decay; velY *= decay
            if (hypot(velX, velY) < FLING_STOP_SPEED) flinging = false
            else Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun startFling() {
        flinging = true
        flingLast = System.nanoTime() / 1_000_000
        Choreographer.getInstance().postFrameCallback(flingFrame)
    }

    private fun stopFling() {
        flinging = false
        Choreographer.getInstance().removeFrameCallback(flingFrame)
    }

    /** 画面を離れるときなどに、押しっぱなしのボタン・Ctrl・慣性を全部止める */
    fun reset() {
        stopFling()
        setLeft(false)
        if (ctrlHeld) { ctrlHeld = false; callbacks?.zoomModifier(false) }
        mode = Mode.IDLE
    }

    // ------------------------------------------------------------------ 描画
    override fun onDraw(c: Canvas) {
        val m = 6 * dp
        area.set(m, m, width - m, height - m)
        fill.color = 0xFF1E2026.toInt()
        c.drawRoundRect(area, 14 * dp, 14 * dp, fill)

        // 説明文: 画面の幅に収まる大きさにする (縦画面でもはみ出さない)
        text.textSize = min(width, height) * 0.035f + 6 * dp
        val widest = HINTS.maxOf { text.measureText(it) }
        if (widest > area.width() * 0.9f) text.textSize *= area.width() * 0.9f / widest
        val lh = text.textSize * 1.6f
        val y0 = height / 2f - lh * (HINTS.size - 1) / 2
        HINTS.forEachIndexed { i, s -> c.drawText(s, width / 2f, y0 + lh * i, text) }

        // 触れている指の位置 (ドラッグ中は青)
        fill.color = when (mode) {
            Mode.DRAG, Mode.DRAG_WAIT -> 0x884A7CFF.toInt()
            Mode.SCROLL, Mode.ZOOM -> 0x664A7CFF
            else -> 0x55FFFFFF
        }
        val p = lastPointers
        for (i in 0 until p.size / 2) c.drawCircle(p[i * 2], p[i * 2 + 1], 28 * dp, fill)
    }

    private var lastPointers = FloatArray(0)

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        val act = e.actionMasked
        val pts = ArrayList<Float>(e.pointerCount * 2)
        if (act != MotionEvent.ACTION_UP && act != MotionEvent.ACTION_CANCEL) {
            for (i in 0 until e.pointerCount) {
                if (act == MotionEvent.ACTION_POINTER_UP && i == e.actionIndex) continue // 離した指は描かない
                pts += e.getX(i); pts += e.getY(i)
            }
        }
        lastPointers = pts.toFloatArray()
        return super.dispatchTouchEvent(e)
    }

    companion object {
        const val BUTTON_LEFT = 1
        const val BUTTON_RIGHT = 2
        private val HINTS = listOf(
            "1 本指: 移動 ・ タップでクリック ・ タップしてすぐドラッグで範囲選択",
            "2 本指: なぞってスクロール ・ タップで右クリック ・ 広げてズーム",
        )
        private val ONE_FINGER = setOf(Mode.TAP1, Mode.MOVE, Mode.DRAG_WAIT, Mode.DRAG)

        private const val TAP_MS = 220L               // これより短く触れて離したらタップ
        private const val TWO_TAP_MS = 300L           // 2 本指タップの許容時間
        private const val TAP_DRAG_MS = 300L          // タップのあと、この時間内に触れたらタップ&ドラッグ
        private const val TAP_DRAG_RADIUS_DP = 60f    // 直前のタップ位置からこの範囲内で触れたら
        private const val BASE_GAIN = 1.1f            // 1dp あたりのカーソル移動量
        private const val ACCEL = 0.9f                // 速く動かしたときの加速の強さ
        private const val DP_PER_TICK = 5f            // 何 dp 動かすと 1/8 ノッチ進むか
        private const val AXIS_LOCK_RATIO = 2.5f      // 縦横どちらかがこの倍以上なら軸に沿わせる
        private const val ZOOM_TICKS_PER_LN = 14f     // 間隔 2 倍で約 1.2 ノッチ分のズーム
        private const val FLING_MIN_SPEED = 0.25f     // 慣性スクロールを始める速さ (dp/ms)
        private const val FLING_STOP_SPEED = 0.02f    // これより遅くなったら止める
        private const val FLING_TIME_CONSTANT_MS = 325f
        private const val FLING_IDLE_MS = 60L         // 指を止めてから離した場合は慣性なし
    }
}

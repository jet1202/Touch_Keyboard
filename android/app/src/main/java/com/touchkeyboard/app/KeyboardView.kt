package com.touchkeyboard.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.SparseArray
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * キーボード本体。全キーを 1 つの View に描画し、マルチタッチを直接処理する。
 * 遅延を減らすため、指が触れた瞬間 (ACTION_DOWN) に送信する。
 */
class KeyboardView(context: Context) : View(context) {

    interface Callbacks {
        /** キーの押下/解放。出力先 (有線/無線) は MainActivity 側で切り替える */
        fun keys(codes: List<String>, down: Boolean)
        fun releaseAllKeys()
        fun editButton(b: CustomButton, isNew: Boolean)
        fun customChanged()
    }

    var callbacks: Callbacks? = null
    var jis = true
        set(v) { field = v; rebuild() }
    var haptics = true

    private var presetId = "tkl"
    private var custom: MutableList<CustomButton>? = null

    var editing = false
        set(v) { field = v; selected = null; drag = null; releaseAll(); invalidate() }
    private var selected: CustomButton? = null

    private class RKey(val rect: RectF, val codes: List<String>, val fn: String?, val label: String, val mod: Boolean, val src: CustomButton?) {
        /** 文字の配置は毎フレーム計算せず、通常時 / Fn 時それぞれ 1 回だけ計算して使い回す */
        var labelNormal: LabelLayout? = null
        var labelFn: LabelLayout? = null
    }

    private class LabelLayout(val lines: List<String>, val size: Float, val twoLegend: Boolean, val baselines: FloatArray)
    private val keys = ArrayList<RKey>()
    private var downCount = IntArray(0)

    private class Active(val idx: Int, val codes: List<String>, val isFn: Boolean)
    private val active = SparseArray<Active>()
    private var fnCount = 0

    private val dp = resources.displayMetrics.density
    private val gap = 3 * dp
    private val radius = 7 * dp
    private val edge = 3 * dp
    private val handle = 24 * dp
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1 * dp; color = 0x55FFFFFF
        pathEffect = DashPathEffect(floatArrayOf(6 * dp, 4 * dp), 0f)
    }
    private val selStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * dp; color = FN }
    private val grid = Paint().apply { color = 0x14FFFFFF; strokeWidth = 1f }
    private val tmp = RectF()

    init {
        isHapticFeedbackEnabled = true
    }

    // ------------------------------------------------------------------ レイアウト
    fun showPreset(id: String) { presetId = id; custom = null; rebuild() }
    fun showCustom(list: MutableList<CustomButton>) { custom = list; rebuild() }
    val isCustom get() = custom != null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = rebuild()

    fun rebuild() {
        while (active.size() > 0) release(active.keyAt(0)) // 押下中のキーは離してから作り直す
        fnCount = 0
        keys.clear()
        val w = width.toFloat(); val h = height.toFloat()
        if (w > 0 && h > 0) {
            val g = gap / 2
            val c = custom
            if (c != null) {
                for (b in c) keys += RKey(
                    RectF(b.x * w / 100 + g, b.y * h / 100 + g, (b.x + b.w) * w / 100 - g, (b.y + b.h) * h / 100 - g),
                    b.codes.toList(), null, b.label, b.codes.size == 1 && Keys.map[b.codes[0]]?.mod == true, b,
                )
            } else {
                val items = Layouts.build(presetId, jis)
                val x0 = items.minOf { it.x }; val y0 = items.minOf { it.y }
                val sx = w / (items.maxOf { it.x + it.w } - x0); val sy = h / (items.maxOf { it.y + it.h } - y0)
                for (it in items) keys += RKey(
                    RectF((it.x - x0) * sx + g, (it.y - y0) * sy + g, (it.x - x0 + it.w) * sx - g, (it.y - y0 + it.h) * sy - g),
                    listOf(it.code), it.fn, "", Keys.map[it.code]?.mod == true, null,
                )
            }
        }
        downCount = IntArray(keys.size)
        invalidate()
    }

    // ------------------------------------------------------------------ 入力
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (editing) { editTouch(e); return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestUnbufferedDispatch(e) // vsync 待ちのバッチ処理を避ける
                press(e.getPointerId(0), e.getX(0), e.getY(0))
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                press(e.getPointerId(i), e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> release(e.getPointerId(e.actionIndex))
            MotionEvent.ACTION_CANCEL -> releaseAll()
        }
        return true
    }

    private fun hit(x: Float, y: Float): Int {
        val g = gap / 2
        for (i in keys.indices.reversed()) { // 重なっている場合は上 (後) のボタンを優先
            val r = keys[i].rect
            if (x >= r.left - g && x < r.right + g && y >= r.top - g && y < r.bottom + g) return i
        }
        return -1
    }

    private fun press(pid: Int, x: Float, y: Float) {
        val idx = hit(x, y)
        if (idx < 0) return
        release(pid)
        val k = keys[idx]
        val isFn = "Fn" in k.codes
        val codes = when {
            isFn -> k.codes.filter { it != "Fn" }
            fnCount > 0 && k.fn != null -> listOf(k.fn)
            else -> k.codes
        }
        sendCodes(codes, true)
        active.put(pid, Active(idx, codes, isFn))
        downCount[idx]++
        if (isFn) fnCount++
        if (haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        invalidate()
    }

    private fun release(pid: Int) {
        val a = active.get(pid) ?: return
        active.remove(pid)
        sendCodes(a.codes.asReversed(), false)
        if (a.idx < downCount.size) downCount[a.idx]--
        if (a.isFn) fnCount = max(0, fnCount - 1)
        invalidate()
    }

    fun releaseAll() {
        while (active.size() > 0) release(active.keyAt(0))
        fnCount = 0
        callbacks?.releaseAllKeys()
    }

    private fun sendCodes(codes: List<String>, down: Boolean) {
        if (codes.isNotEmpty()) callbacks?.keys(codes, down)
    }

    // ------------------------------------------------------------------ 描画
    override fun onDraw(c: Canvas) {
        if (editing) {
            for (i in 1 until 20) {
                val x = width * i / 20f; val y = height * i / 20f
                c.drawLine(x, 0f, x, height.toFloat(), grid)
                c.drawLine(0f, y, width.toFloat(), y, grid)
            }
        }
        for (i in keys.indices) {
            val k = keys[i]
            val r = k.rect
            val down = downCount[i] > 0
            if (!down) {
                fill.color = EDGE
                c.drawRoundRect(r, radius, radius, fill)
                tmp.set(r.left, r.top, r.right, r.bottom - edge)
            } else {
                tmp.set(r)
            }
            fill.color = if (down) ACCENT else if (k.mod) KEY_MOD else KEY
            c.drawRoundRect(tmp, radius, radius, fill)
            drawLabel(c, k, tmp, down)

            if (editing) {
                val sel = k.src != null && k.src === selected
                c.drawRoundRect(r, radius, radius, if (sel) selStroke else dash)
                if (sel) {
                    fill.color = FN
                    val s = min(12 * dp, min(r.width(), r.height()) / 4f) // 見た目は小さく、つかめる範囲は handle
                    c.drawRect(r.left, r.top, r.left + s, r.top + s, fill)
                    c.drawRect(r.right - s, r.top, r.right, r.top + s, fill)
                    c.drawRect(r.left, r.bottom - s, r.left + s, r.bottom, fill)
                    c.drawRect(r.right - s, r.bottom - s, r.right, r.bottom, fill)
                }
            }
        }
        drag?.ghost?.let { g ->
            tmp.set(g.left * width / 100, g.top * height / 100, g.right * width / 100, g.bottom * height / 100)
            fill.color = 0x404A7CFF
            c.drawRoundRect(tmp, radius, radius, fill)
            c.drawRoundRect(tmp, radius, radius, selStroke)
        }
    }

    private fun labelOf(k: RKey, showFn: Boolean): String = when {
        showFn -> Keys.label(k.fn!!, jis)
        k.label.isNotEmpty() -> k.label
        k.codes.size == 1 -> Keys.label(k.codes[0], jis)
        else -> k.codes.joinToString("+") { Keys.label(it, jis).split('\n').last() }
    }

    private fun layoutLabel(k: RKey, showFn: Boolean): LabelLayout {
        // 押下時と非押下時で縦位置がずれないよう、非押下時の矩形 (下端の影を除いた範囲) で計算する
        val r = RectF(k.rect.left, k.rect.top, k.rect.right, k.rect.bottom - edge)
        val lines = labelOf(k, showFn).split('\n')
        val twoLegend = lines.size == 2 && k.codes.size == 1 && k.label.isEmpty() && !showFn
        var size = min(r.height() * (if (lines.size > 1) 0.30f else 0.42f), 34 * dp)
        text.textSize = size
        val widest = lines.maxOf { text.measureText(it) }
        if (widest > r.width() * 0.84f) size *= r.width() * 0.84f / widest
        val lineH = size * 1.15f
        var y = r.centerY() - lineH * lines.size / 2 + lineH / 2
        val baselines = FloatArray(lines.size)
        for (i in lines.indices) {
            text.textSize = if (twoLegend && i == 0) size * 0.78f else size
            baselines[i] = y - (text.ascent() + text.descent()) / 2
            y += lineH
        }
        return LabelLayout(lines, size, twoLegend, baselines)
    }

    private fun drawLabel(c: Canvas, k: RKey, r: RectF, down: Boolean) {
        val showFn = fnCount > 0 && k.fn != null
        val l = if (showFn) k.labelFn ?: layoutLabel(k, true).also { k.labelFn = it }
                else k.labelNormal ?: layoutLabel(k, false).also { k.labelNormal = it }
        val color = when {
            down -> 0xFFFFFFFF.toInt()
            showFn -> FN
            k.mod -> MOD_TEXT
            else -> TEXT
        }
        val dy = r.bottom - (k.rect.bottom - edge) // 押下中は影の分だけ下にずらす
        for (i in l.lines.indices) {
            val sub = l.twoLegend && i == 0
            text.textSize = if (sub) l.size * 0.78f else l.size
            text.color = if (sub && !down) SUB_TEXT else color
            c.drawText(l.lines[i], r.centerX(), l.baselines[i] + dy / 2, text)
        }
    }

    // ------------------------------------------------------------------ 編集 (カスタムのみ)
    private class Drag(
        val mode: Int, val b: CustomButton?, val sx: Float, val sy: Float,
        val x0: Float, val y0: Float, val w0: Float, val h0: Float, val dir: String = "",
    ) {
        var moved = false
        var ghost: RectF? = null
    }
    private var drag: Drag? = null

    private fun cornerAt(b: CustomButton, x: Float, y: Float): String? {
        val l = b.x * width / 100; val t = b.y * height / 100
        val r = (b.x + b.w) * width / 100; val btm = (b.y + b.h) * height / 100
        val s = max(handle, 0f)
        fun near(cx: Float, cy: Float) = abs(x - cx) < s && abs(y - cy) < s
        return when {
            near(l, t) -> "nw"; near(r, t) -> "ne"; near(l, btm) -> "sw"; near(r, btm) -> "se"; else -> null
        }
    }

    private fun editTouch(e: MotionEvent) {
        val list = custom ?: return
        val w = width.toFloat(); val h = height.toFloat()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val sel = selected
                val dir = sel?.let { cornerAt(it, e.x, e.y) }
                drag = if (sel != null && dir != null) {
                    Drag(RESIZE, sel, e.x, e.y, sel.x, sel.y, sel.w, sel.h, dir)
                } else {
                    val i = hit(e.x, e.y)
                    val b = if (i >= 0) keys[i].src else null
                    if (b != null) {
                        selected = b
                        Drag(MOVE, b, e.x, e.y, b.x, b.y, b.w, b.h)
                    } else {
                        selected = null
                        Drag(DRAW, null, e.x, e.y, e.x / w * 100, e.y / h * 100, 0f, 0f)
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val d = drag ?: return
                val dxPx = e.x - d.sx; val dyPx = e.y - d.sy
                if (!d.moved && hypot(dxPx, dyPx) < slop) return
                d.moved = true
                val dx = dxPx / w * 100; val dy = dyPx / h * 100
                when (d.mode) {
                    MOVE -> {
                        val b = d.b!!
                        b.x = (d.x0 + dx).coerceIn(0f, 100f - b.w)
                        b.y = (d.y0 + dy).coerceIn(0f, 100f - b.h)
                        rebuild()
                    }
                    RESIZE -> {
                        val b = d.b!!
                        var l = d.x0; var t = d.y0; var r = d.x0 + d.w0; var btm = d.y0 + d.h0
                        if ('w' in d.dir) l = (l + dx).coerceIn(0f, r - MIN_SIZE)
                        if ('e' in d.dir) r = (r + dx).coerceIn(l + MIN_SIZE, 100f)
                        if ('n' in d.dir) t = (t + dy).coerceIn(0f, btm - MIN_SIZE)
                        if ('s' in d.dir) btm = (btm + dy).coerceIn(t + MIN_SIZE, 100f)
                        b.x = l; b.y = t; b.w = r - l; b.h = btm - t
                        rebuild()
                    }
                    DRAW -> {
                        val cx = (e.x / w * 100).coerceIn(0f, 100f); val cy = (e.y / h * 100).coerceIn(0f, 100f)
                        d.ghost = RectF(min(d.x0, cx), min(d.y0, cy), max(d.x0, cx), max(d.y0, cy))
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                val d = drag ?: return
                drag = null
                when (d.mode) {
                    DRAW -> {
                        val g = d.ghost
                        if (g != null && g.width() >= MIN_SIZE && g.height() >= MIN_SIZE) {
                            val nb = CustomButton(g.left, g.top, g.width(), g.height(), mutableListOf("KeyA"))
                            list.add(nb)
                            selected = nb
                            rebuild()
                            callbacks?.customChanged()
                            callbacks?.editButton(nb, true)
                        }
                        invalidate()
                    }
                    else -> if (d.moved) callbacks?.customChanged() else if (d.mode == MOVE) callbacks?.editButton(d.b!!, false)
                }
            }
            MotionEvent.ACTION_CANCEL -> { drag = null; invalidate() }
        }
    }

    fun remove(b: CustomButton) {
        custom?.remove(b)
        if (selected === b) selected = null
        rebuild()
    }

    companion object {
        private const val MOVE = 0
        private const val RESIZE = 1
        private const val DRAW = 2
        private const val MIN_SIZE = 2f

        private const val KEY = 0xFF2C2E35.toInt()
        private const val KEY_MOD = 0xFF23252B.toInt()
        private const val EDGE = 0xFF121317.toInt()
        private const val TEXT = 0xFFE8E9EE.toInt()
        private const val MOD_TEXT = 0xFFC9CCD6.toInt()
        private const val SUB_TEXT = 0xFF9AA0AD.toInt()
        private const val ACCENT = 0xFF4A7CFF.toInt()
        private const val FN = 0xFFE0A43A.toInt()
    }
}

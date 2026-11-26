package com.touchkeyboard.app

/** プリセットのキー。座標は 1u = 標準キー 1 個分。fn = Fn 押下中に送るキー */
class KeyItem(val code: String, val x: Float, val y: Float, val w: Float, val h: Float, val fn: String? = null)

/** カスタムレイアウトのボタン。座標・大きさはキーボード領域に対する % */
class CustomButton(
    var x: Float, var y: Float, var w: Float, var h: Float,
    var codes: MutableList<String>, var label: String = "",
)

object Layouts {
    val PRESETS = linkedMapOf("full" to "100%", "tkl" to "テンキーレス", "compact" to "70%", "numpad" to "テンキー")

    private class K(val code: String, val w: Float = 1f, val h: Float = 1f, val fn: String? = null)

    /** items: String = 1u のキー, K = 大きさ指定キー, Number = 隙間 */
    private fun row(out: MutableList<KeyItem>, x0: Float, y: Float, vararg items: Any): Float {
        var x = x0
        for (it in items) {
            when (it) {
                is Number -> x += it.toFloat()
                is String -> { out += KeyItem(it, x, y, 1f, 1f); x += 1f }
                is K -> { out += KeyItem(it.code, x, y, it.w, it.h, it.fn); x += it.w }
                is List<*> -> for (c in it) { out += KeyItem(c as String, x, y, 1f, 1f); x += 1f }
            }
        }
        return x
    }

    private fun keys(s: String) = s.split(' ').map { "Key$it" }
    private val Q = keys("Q W E R T Y U I O P")
    private val A = keys("A S D F G H J K L")
    private val Z = keys("Z X C V B N M")
    private val DIGITS = (1..10).map { "Digit${it % 10}" }

    private fun fRow(o: MutableList<KeyItem>, y: Float) {
        row(o, 0f, y, "Escape", 1, "F1", "F2", "F3", "F4", 0.5, "F5", "F6", "F7", "F8", 0.5, "F9", "F10", "F11", "F12")
        row(o, 15.25f, y, "PrintScreen", "ScrollLock", "Pause")
    }

    private fun main(o: MutableList<KeyItem>, y: Float, jis: Boolean) {
        if (jis) {
            row(o, 0f, y, "Backquote", DIGITS, "Minus", "Equal", "IntlYen", "Backspace")
            row(o, 0f, y + 1, K("Tab", 1.5f), Q, "BracketLeft", "BracketRight", 0.25, K("Enter", 1.25f, 2f))
            row(o, 0f, y + 2, K("CapsLock", 1.75f), A, "Semicolon", "Quote", "Backslash")
            row(o, 0f, y + 3, K("ShiftLeft", 2.25f), Z, "Comma", "Period", "Slash", "IntlRo", K("ShiftRight", 1.75f))
            row(o, 0f, y + 4, K("ControlLeft", 1.5f), K("MetaLeft", 1.25f), K("AltLeft", 1.25f), K("NonConvert", 1.25f),
                K("Space", 4.5f), K("Convert", 1.25f), K("KanaMode", 1.25f), K("AltRight", 1.25f), K("ControlRight", 1.5f))
        } else {
            row(o, 0f, y, "Backquote", DIGITS, "Minus", "Equal", K("Backspace", 2f))
            row(o, 0f, y + 1, K("Tab", 1.5f), Q, "BracketLeft", "BracketRight", K("Backslash", 1.5f))
            row(o, 0f, y + 2, K("CapsLock", 1.75f), A, "Semicolon", "Quote", K("Enter", 2.25f))
            row(o, 0f, y + 3, K("ShiftLeft", 2.25f), Z, "Comma", "Period", "Slash", K("ShiftRight", 2.75f))
            row(o, 0f, y + 4, K("ControlLeft", 1.25f), K("MetaLeft", 1.25f), K("AltLeft", 1.25f), K("Space", 6.25f),
                K("AltRight", 1.25f), K("MetaRight", 1.25f), K("ContextMenu", 1.25f), K("ControlRight", 1.25f))
        }
    }

    private fun nav(o: MutableList<KeyItem>, y: Float) {
        row(o, 15.25f, y, "Insert", "Home", "PageUp")
        row(o, 15.25f, y + 1, "Delete", "End", "PageDown")
        row(o, 16.25f, y + 3, "ArrowUp")
        row(o, 15.25f, y + 4, "ArrowLeft", "ArrowDown", "ArrowRight")
    }

    private fun numpad(o: MutableList<KeyItem>, x: Float, y: Float) {
        row(o, x, y, "NumLock", "NumpadDivide", "NumpadMultiply", "NumpadSubtract")
        row(o, x, y + 1, "Numpad7", "Numpad8", "Numpad9", K("NumpadAdd", 1f, 2f))
        row(o, x, y + 2, "Numpad4", "Numpad5", "Numpad6")
        row(o, x, y + 3, "Numpad1", "Numpad2", "Numpad3", K("NumpadEnter", 1f, 2f))
        row(o, x, y + 4, K("Numpad0", 2f), "NumpadDecimal")
    }

    /** 70% (65〜68% 系): F 列なし・矢印あり。Fn+数字 = F1〜F12 など */
    private fun compact(o: MutableList<KeyItem>, jis: Boolean) {
        val fnDigits = DIGITS.mapIndexed { i, c -> K(c, fn = "F${i + 1}") }.toTypedArray()
        val fnQ = Q.map { if (it == "KeyP") K(it, fn = "PrintScreen") else K(it) }.toTypedArray()
        val esc = K("Escape", fn = "Backquote")
        val minus = K("Minus", fn = "F11")
        val equal = K("Equal", fn = "F12")
        val bs = { w: Float -> K("Backspace", w, fn = "Delete") }
        val del = K("Delete", fn = "Insert")
        val bl = K("BracketLeft", fn = "ScrollLock")
        val br = K("BracketRight", fn = "Pause")
        if (jis) {
            row(o, 0f, 0f, esc, *fnDigits, minus, equal, "IntlYen", bs(1f), del)
            row(o, 0f, 1f, K("Tab", 1.5f), *fnQ, bl, br, 0.25, K("Enter", 1.25f, 2f), "PageUp")
            row(o, 0f, 2f, K("CapsLock", 1.75f), A, "Semicolon", "Quote", "Backslash", 1.25, "PageDown")
            row(o, 0f, 3f, K("ShiftLeft", 1.75f), Z, "Comma", "Period", "Slash", "IntlRo", K("ShiftRight", 1.25f))
            row(o, 0f, 4f, K("ControlLeft", 1.25f), K("MetaLeft", 1.25f), K("AltLeft", 1.25f), "NonConvert",
                K("Space", 4.25f), "Convert", "KanaMode", "Fn", "ControlRight")
        } else {
            row(o, 0f, 0f, esc, *fnDigits, minus, equal, bs(2f), del)
            row(o, 0f, 1f, K("Tab", 1.5f), *fnQ, bl, br, K("Backslash", 1.5f), "PageUp")
            row(o, 0f, 2f, K("CapsLock", 1.75f), A, "Semicolon", "Quote", K("Enter", 2.25f), "PageDown")
            row(o, 0f, 3f, K("ShiftLeft", 2.25f), Z, "Comma", "Period", "Slash", K("ShiftRight", 1.75f))
            row(o, 0f, 4f, K("ControlLeft", 1.25f), K("MetaLeft", 1.25f), K("AltLeft", 1.25f), K("Space", 6.25f),
                "AltRight", "Fn", "ControlRight")
        }
        row(o, 14f, 3f, K("ArrowUp", fn = "PageUp"), K("End", fn = "Home"))
        row(o, 13f, 4f, K("ArrowLeft", fn = "Home"), K("ArrowDown", fn = "PageDown"), K("ArrowRight", fn = "End"))
    }

    fun build(id: String, jis: Boolean): List<KeyItem> {
        val o = ArrayList<KeyItem>()
        when (id) {
            "full" -> { fRow(o, 0f); main(o, 1.25f, jis); nav(o, 1.25f); numpad(o, 18.5f, 1.25f) }
            "compact" -> compact(o, jis)
            "numpad" -> { row(o, 0f, 0f, "Escape", "Tab", K("Backspace", 2f)); numpad(o, 0f, 1.25f) }
            else -> { fRow(o, 0f); main(o, 1.25f, jis); nav(o, 1.25f) }
        }
        return o
    }

    /** プリセット → カスタムボタン (%) */
    fun toCustom(id: String, jis: Boolean): MutableList<CustomButton> {
        val ks = build(id, jis)
        val x0 = ks.minOf { it.x }; val y0 = ks.minOf { it.y }
        val bw = ks.maxOf { it.x + it.w } - x0; val bh = ks.maxOf { it.y + it.h } - y0
        return ks.map {
            CustomButton((it.x - x0) / bw * 100f, (it.y - y0) / bh * 100f, it.w / bw * 100f, it.h / bh * 100f, mutableListOf(it.code))
        }.toMutableList()
    }

    /** 初期のカスタムレイアウト (自由配置のサンプル) */
    fun sample(): MutableList<CustomButton> {
        fun b(x: Number, y: Number, w: Number, h: Number, vararg codes: String, label: String = "") =
            CustomButton(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), codes.toMutableList(), label)
        return mutableListOf(
            b(2, 4, 11, 16, "Escape"),
            b(17, 26, 13, 20, "KeyW"),
            b(3, 48, 13, 20, "KeyA"), b(17, 48, 13, 20, "KeyS"), b(31, 48, 13, 20, "KeyD"),
            b(2, 74, 15, 22, "ShiftLeft"), b(19, 72, 34, 24, "Space"),
            b(37, 8, 9, 13, "KeyE"), b(48, 30, 9, 13, "KeyR"),
            b(62, 5, 16, 18, "ControlLeft", "KeyC", label = "コピー"), b(81, 5, 16, 18, "ControlLeft", "KeyV", label = "貼り付け"),
            b(64, 29, 14, 16, "ControlLeft", "KeyZ", label = "元に戻す"), b(80, 27, 17, 22, "ControlLeft", "KeyS", label = "保存"),
            b(66, 56, 10, 17, "ArrowLeft"), b(77, 52, 10, 17, "ArrowUp"), b(77, 75, 10, 17, "ArrowDown"),
            b(88, 56, 10, 17, "ArrowRight"), b(59, 77, 16, 19, "Enter"),
        )
    }
}

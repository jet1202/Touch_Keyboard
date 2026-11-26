package com.touchkeyboard.app

/**
 * キー定義: 名前 (KeyboardEvent.code 風) → PC に送るスキャンコード / 仮想キー と表示ラベル。
 * label の "\n" は「上段(Shift)\n下段」の 2 段表示。
 */
class KeyDef(
    val code: String,
    val sc: Int,
    val ext: Boolean,
    val vk: Int,
    val label: String,
    val jisLabel: String?,
    val group: String,
    val noRepeat: Boolean,
    val jisNoRepeat: Boolean,
    val mod: Boolean,
    val special: Boolean,
)

object Keys {
    val map = LinkedHashMap<String, KeyDef>()

    val GROUPS = listOf("文字", "数字", "記号", "修飾", "編集/制御", "ファンクション", "ナビゲーション", "テンキー", "日本語", "メディア")

    private fun def(
        code: String, sc: Int, label: String, group: String,
        ext: Boolean = false, vk: Int = 0, jis: String? = null,
        noRepeat: Boolean = false, jisNoRepeat: Boolean = false, mod: Boolean = false, special: Boolean = false,
    ) {
        map[code] = KeyDef(code, sc, ext, vk, label, jis, group, noRepeat, jisNoRepeat, mod, special)
    }

    init {
        // 文字
        val letters = mapOf(
            'Q' to 0x10, 'W' to 0x11, 'E' to 0x12, 'R' to 0x13, 'T' to 0x14, 'Y' to 0x15, 'U' to 0x16, 'I' to 0x17,
            'O' to 0x18, 'P' to 0x19, 'A' to 0x1e, 'S' to 0x1f, 'D' to 0x20, 'F' to 0x21, 'G' to 0x22, 'H' to 0x23,
            'J' to 0x24, 'K' to 0x25, 'L' to 0x26, 'Z' to 0x2c, 'X' to 0x2d, 'C' to 0x2e, 'V' to 0x2f, 'B' to 0x30,
            'N' to 0x31, 'M' to 0x32,
        )
        for (ch in 'A'..'Z') def("Key$ch", letters.getValue(ch), ch.toString(), "文字")

        // 数字
        val us = "!@#$%^&*()"
        val jp = listOf("!", "\"", "#", "$", "%", "&", "'", "(", ")", "")
        for (i in 0 until 10) {
            val n = (i + 1) % 10
            def("Digit$n", 0x02 + i, "${us[i]}\n$n", "数字", jis = if (jp[i].isEmpty()) "$n" else "${jp[i]}\n$n")
        }

        // 記号
        val s = "記号"
        def("Minus", 0x0c, "_\n-", s, jis = "=\n-")
        def("Equal", 0x0d, "+\n=", s, jis = "~\n^")
        def("BracketLeft", 0x1a, "{\n[", s, jis = "`\n@")
        def("BracketRight", 0x1b, "}\n]", s, jis = "{\n[")
        def("Backslash", 0x2b, "|\n\\", s, jis = "}\n]")
        def("Semicolon", 0x27, ":\n;", s, jis = "+\n;")
        def("Quote", 0x28, "\"\n'", s, jis = "*\n:")
        def("Backquote", 0x29, "~\n`", s, jis = "半角/\n全角", jisNoRepeat = true)
        def("Comma", 0x33, "<\n,", s)
        def("Period", 0x34, ">\n.", s)
        def("Slash", 0x35, "?\n/", s)
        def("IntlYen", 0x7d, "|\n¥", s)
        def("IntlRo", 0x73, "_\n\\", s)

        // 修飾
        val m = "修飾"
        def("ShiftLeft", 0x2a, "Shift", m, noRepeat = true, mod = true)
        def("ShiftRight", 0x36, "Shift", m, noRepeat = true, mod = true)
        def("ControlLeft", 0x1d, "Ctrl", m, noRepeat = true, mod = true)
        def("ControlRight", 0x1d, "Ctrl", m, ext = true, noRepeat = true, mod = true)
        def("AltLeft", 0x38, "Alt", m, noRepeat = true, mod = true)
        def("AltRight", 0x38, "Alt", m, ext = true, noRepeat = true, mod = true)
        def("MetaLeft", 0x5b, "Win", m, ext = true, noRepeat = true, mod = true)
        def("MetaRight", 0x5c, "Win", m, ext = true, noRepeat = true, mod = true)
        def("CapsLock", 0x3a, "Caps", m, jis = "英数", noRepeat = true, mod = true)

        // 編集・制御
        val e = "編集/制御"
        def("Escape", 0x01, "Esc", e, noRepeat = true, mod = true)
        def("Tab", 0x0f, "Tab", e, mod = true)
        def("Enter", 0x1c, "Enter", e, mod = true)
        def("Backspace", 0x0e, "Back\nspace", e, mod = true)
        def("Space", 0x39, "Space", e, jis = "スペース")
        def("ContextMenu", 0x5d, "Menu", e, ext = true, noRepeat = true, mod = true)
        def("PrintScreen", 0x37, "PrtSc", e, ext = true, noRepeat = true, mod = true)
        def("ScrollLock", 0x46, "ScrLk", e, noRepeat = true, mod = true)
        def("Pause", 0, "Pause", e, vk = 0x13, noRepeat = true, mod = true)

        // ファンクション
        for (i in 1..24) {
            val sc = when {
                i <= 10 -> 0x3a + i
                i == 11 -> 0x57
                i == 12 -> 0x58
                i <= 23 -> 0x64 + (i - 13)
                else -> 0x76
            }
            def("F$i", sc, "F$i", "ファンクション", mod = true)
        }

        // ナビゲーション
        val n = "ナビゲーション"
        def("Insert", 0x52, "Ins", n, ext = true, noRepeat = true, mod = true)
        def("Delete", 0x53, "Del", n, ext = true, mod = true)
        def("Home", 0x47, "Home", n, ext = true, mod = true)
        def("End", 0x4f, "End", n, ext = true, mod = true)
        def("PageUp", 0x49, "PgUp", n, ext = true, mod = true)
        def("PageDown", 0x51, "PgDn", n, ext = true, mod = true)
        def("ArrowUp", 0x48, "↑", n, ext = true)
        def("ArrowDown", 0x50, "↓", n, ext = true)
        def("ArrowLeft", 0x4b, "←", n, ext = true)
        def("ArrowRight", 0x4d, "→", n, ext = true)

        // テンキー
        val p = "テンキー"
        def("NumLock", 0x45, "Num\nLock", p, noRepeat = true, mod = true)
        def("NumpadDivide", 0x35, "/", p, ext = true)
        def("NumpadMultiply", 0x37, "*", p)
        def("NumpadSubtract", 0x4a, "-", p)
        def("NumpadAdd", 0x4e, "+", p)
        def("NumpadEnter", 0x1c, "Enter", p, ext = true, mod = true)
        def("NumpadDecimal", 0x53, ".", p)
        listOf(0x52, 0x4f, 0x50, 0x51, 0x4b, 0x4c, 0x4d, 0x47, 0x48, 0x49)
            .forEachIndexed { i, sc -> def("Numpad$i", sc, "$i", p) }

        // 日本語
        val j = "日本語"
        def("NonConvert", 0x7b, "無変換", j, noRepeat = true, mod = true)
        def("Convert", 0x79, "変換", j, noRepeat = true, mod = true)
        def("KanaMode", 0x70, "かな", j, noRepeat = true, mod = true)

        // メディア (仮想キーで送信)
        val md = "メディア"
        def("AudioVolumeMute", 0, "ミュート", md, vk = 0xad, noRepeat = true, mod = true)
        def("AudioVolumeDown", 0, "音量−", md, vk = 0xae, mod = true)
        def("AudioVolumeUp", 0, "音量＋", md, vk = 0xaf, mod = true)
        def("MediaPlayPause", 0, "再生/\n停止", md, vk = 0xb3, noRepeat = true, mod = true)
        def("MediaTrackNext", 0, "次へ", md, vk = 0xb0, noRepeat = true, mod = true)
        def("MediaTrackPrevious", 0, "前へ", md, vk = 0xb1, noRepeat = true, mod = true)

        // 特殊 (アプリ内で処理し PC には送らない)
        def("Fn", 0, "Fn", "特殊", mod = true, special = true)
    }

    fun label(code: String, jis: Boolean): String {
        val k = map[code] ?: return code
        return if (jis && k.jisLabel != null) k.jisLabel else k.label
    }

    /** 一覧表示用の 1 行名 */
    fun name(code: String, jis: Boolean): String {
        val k = map[code] ?: return code
        val l = label(code, jis).split('\n')
        val base = if (l.size == 2 && k.group in setOf("数字", "記号")) "${l[1]}  ${l[0]}" else l.joinToString("")
        return if (k.group == "テンキー" && code != "NumLock") "テンキー $base" else base
    }

    /** 3 バイトのコマンド (null = 送信不要) */
    fun encode(code: String, down: Boolean, jis: Boolean, repeat: Boolean): ByteArray? {
        val k = map[code] ?: return null
        if (k.special) return null
        val noRep = if (!repeat || k.noRepeat || (jis && k.jisNoRepeat)) 0x80 else 0
        return if (k.vk != 0) byteArrayOf(((if (down) 3 else 4) or noRep).toByte(), k.vk.toByte(), 0)
        else byteArrayOf(((if (down) 1 else 2) or noRep).toByte(), k.sc.toByte(), (if (k.ext) 1 else 0).toByte())
    }
}

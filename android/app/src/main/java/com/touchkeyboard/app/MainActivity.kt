package com.touchkeyboard.app

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Spinner
import android.widget.TextView

class MainActivity : Activity(), Connection.Listener, KeyboardView.Callbacks {

    private lateinit var store: Store
    private lateinit var keyboard: KeyboardView
    private lateinit var dot: View
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var action: TextView
    private lateinit var editMenu: TextView
    private var conn: Connection? = null
    private var profiles: MutableList<CustomLayout> = mutableListOf()
    private var connected = false
    private var rtt = ""

    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        profiles = store.loadProfiles()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        // 上部の細いバー: [●] レイアウト名 · 配列   遅延        ⋮   (バー全体をタップでメニュー)
        val pad = (10 * dp).toInt()
        dot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            layoutParams = LinearLayout.LayoutParams((9 * dp).toInt(), (9 * dp).toInt()).apply { marginEnd = pad }
        }
        title = barText(14f, 0xFFE8E9EE.toInt())
        status = barText(12f, 0xFF9AA0AD.toInt()).apply { setPadding(pad, 0, 0, 0) }
        action = barText(18f, 0xFFE8E9EE.toInt()).apply {
            setPadding(pad * 2, 0, pad, 0)
            setOnClickListener { if (keyboard.editing) setEditing(false) else showMenu() }
        }
        // 編集中だけ「完了」の左に出すメニューボタン
        editMenu = barText(18f, 0xFFE8E9EE.toInt()).apply {
            text = "⋮"; setPadding(pad * 2, 0, pad, 0); visibility = View.GONE
            setOnClickListener { showMenu() }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, 0, 0, 0)
            setBackgroundColor(0xFF1F2026.toInt())
            addView(dot); addView(title); addView(status)
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(editMenu, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            addView(action, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            setOnClickListener { showMenu() }
        }

        keyboard = KeyboardView(this).apply { callbacks = this@MainActivity }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF16171B.toInt())
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, (30 * dp).toInt()))
            addView(keyboard, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        })

        applySettings()
        hideSystemBars()
    }

    private fun barText(sp: Float, color: Int) = TextView(this).apply {
        textSize = sp; setTextColor(color); gravity = Gravity.CENTER_VERTICAL; isSingleLine = true
    }

    override fun onStart() {
        super.onStart()
        conn = Connection(PORT, this).also { it.start() }
    }

    override fun onPause() {
        super.onPause()
        keyboard.releaseAll()
    }

    override fun onStop() {
        super.onStop()
        conn?.stop()
        conn = null
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars() else keyboard.releaseAll()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }

    // ------------------------------------------------------------------ 状態表示
    private fun applySettings() {
        keyboard.repeat = store.repeat
        keyboard.haptics = store.haptics
        keyboard.jis = store.jis
        val cur = current()
        if (store.layout == "custom" && cur == null) store.layout = "tkl"
        if (store.layout == "custom") keyboard.showCustom(cur!!.buttons) else keyboard.showPreset(store.layout)
        // キーボード配列は横画面、テンキーは端末の向きに従う、カスタムはレイアウトごとの設定
        requestedOrientation = when (store.layout) {
            "numpad" -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            "custom" -> if (cur?.portrait == true) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        updateBar()
    }

    private fun updateBar() {
        (dot.background as GradientDrawable).setColor(if (connected) 0xFF2ECC71.toInt() else 0xFFE74C3C.toInt())
        if (keyboard.editing) {
            title.text = "編集中: ${current()?.name}"
            status.text = "空き場所をドラッグで追加 ／ ドラッグで移動 ／ 四隅で大きさ ／ タップでキー設定"
            editMenu.visibility = View.VISIBLE
            action.text = "完了"
            action.setTextColor(0xFF4A7CFF.toInt())
        } else {
            val name = if (store.layout == "custom") current()?.name else Layouts.PRESETS[store.layout]
            title.text = "$name · ${if (store.jis) "JIS" else "US"}"
            status.text = if (connected) rtt else "未接続 — USB で PC につなぎ、PC でサーバーを起動してください"
            editMenu.visibility = View.GONE
            action.text = "⋮"
            action.setTextColor(0xFFE8E9EE.toInt())
        }
    }

    override fun onConnectionChanged(connected: Boolean) {
        this.connected = connected
        if (!connected) rtt = ""
        updateBar()
    }

    override fun onRtt(ms: Double) {
        rtt = String.format("%.1f ms", ms)
        if (!keyboard.editing) status.text = rtt
    }

    // ------------------------------------------------------------------ メニュー (UI はこれだけ)
    private fun showMenu() {
        val themed = ContextThemeWrapper(this, android.R.style.Theme_Material)
        val pm = PopupMenu(themed, if (keyboard.editing) editMenu else action, Gravity.END)
        val m = pm.menu
        if (Build.VERSION.SDK_INT >= 28) m.setGroupDividerEnabled(true)

        if (keyboard.editing) {
            val cur = current() ?: return
            m.add(0, 1, 0, "編集を終了")
            m.add(1, 5, 1, "名前を変更…")
            m.add(1, 6, 2, "複製")
            val sub = m.addSubMenu(1, 0, 3, "プリセットから作り直す")
            Layouts.PRESETS.entries.forEachIndexed { i, (id, name) ->
                sub.add(0, 100 + i, i, name).setOnMenuItemClickListener {
                    confirm("「${cur.name}」のボタンを「$name」で置き換えますか？") {
                        cur.buttons.clear(); cur.buttons.addAll(Layouts.toCustom(id, store.jis))
                        cur.portrait = id == "numpad"
                        customChanged(); applySettings()
                    }
                    true
                }
            }
            m.add(1, 4, 4, if (cur.portrait) "横画面に切り替え" else "縦画面に切り替え")
            m.add(2, 2, 5, "ボタンをすべて削除")
            m.add(2, 7, 6, "このレイアウトを削除")
            pm.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> setEditing(false)
                    5 -> askName("名前を変更", cur.name) { cur.name = it; customChanged(); updateBar() }
                    6 -> addProfile(cur.copy(cur.name + " のコピー"))
                    4 -> { cur.portrait = !cur.portrait; customChanged(); applySettings() }
                    2 -> confirm("ボタンをすべて削除しますか？") { cur.buttons.clear(); customChanged(); keyboard.rebuild() }
                    7 -> confirm("「${cur.name}」を削除しますか？（元に戻せません）") {
                        profiles.remove(cur); customChanged()
                        setEditing(false)
                        profiles.firstOrNull()?.let { store.customId = it.id } ?: run { store.layout = "tkl" }
                        applySettings()
                    }
                }
                true
            }
        } else {
            // レイアウト一覧: プリセット + 保存したカスタム
            val presets = Layouts.PRESETS.keys.toList()
            presets.forEachIndexed { i, id -> m.add(G_LAYOUT, 10 + i, i, Layouts.PRESETS[id]).isChecked = store.layout == id }
            val inCustom = store.layout == "custom"
            profiles.forEachIndexed { i, p ->
                m.add(G_LAYOUT, 200 + i, 5 + i, p.name).isChecked = inCustom && p === current()
            }
            m.setGroupCheckable(G_LAYOUT, true, true)
            m.add(G_KB, 20, 500, "JIS 配列").isChecked = store.jis
            m.add(G_KB, 21, 501, "US 配列").isChecked = !store.jis
            m.setGroupCheckable(G_KB, true, true)
            if (inCustom) m.add(G_OPT, 3, 600, "「${current()?.name}」を編集…")
            m.add(G_OPT, 40, 601, "＋ 新しいカスタムを作成…")
            m.add(G_OPT, 30, 602, "キーリピート").apply { isCheckable = true; isChecked = store.repeat }
            m.add(G_OPT, 31, 603, "振動").apply { isCheckable = true; isChecked = store.haptics }
            pm.setOnMenuItemClickListener { item ->
                when (val id = item.itemId) {
                    in 10..13 -> { store.layout = presets[id - 10]; applySettings() }
                    in 200 until 200 + profiles.size -> { store.layout = "custom"; store.customId = profiles[id - 200].id; applySettings() }
                    20, 21 -> { store.jis = id == 20; applySettings() }
                    3 -> setEditing(true)
                    40 -> askName("新しいカスタム", "カスタム${profiles.size + 1}") {
                        addProfile(CustomLayout(CustomLayout.newId(), it, false, mutableListOf()))
                    }
                    30 -> { store.repeat = !store.repeat; applySettings() }
                    31 -> { store.haptics = !store.haptics; applySettings() }
                }
                true
            }
        }
        pm.show()
    }

    private fun current(): CustomLayout? = profiles.find { it.id == store.customId } ?: profiles.firstOrNull()

    /** レイアウトを追加して、それを開いて編集モードにする */
    private fun addProfile(p: CustomLayout) {
        profiles.add(p)
        customChanged()
        store.layout = "custom"
        store.customId = p.id
        applySettings()
        setEditing(true)
    }

    private fun askName(title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply { setText(initial); isSingleLine = true; setSelectAllOnFocus(true); requestFocus() }
        val pad = (20 * dp).toInt()
        val box = LinearLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun setEditing(on: Boolean) {
        keyboard.editing = on
        updateBar()
    }

    private fun confirm(msg: String, onYes: () -> Unit) {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setMessage(msg)
            .setPositiveButton("OK") { _, _ -> onYes() }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    // ------------------------------------------------------------------ KeyboardView.Callbacks
    override fun send(bytes: ByteArray) {
        conn?.send(bytes)
    }

    override fun customChanged() {
        store.saveProfiles(profiles)
    }

    /** ボタンのキー設定ダイアログ: キー 1 つ + 修飾キー + 表示名 */
    override fun editButton(b: CustomButton, isNew: Boolean) {
        val codes = Keys.map.values.filter { !it.special }.map { it.code }
        val names = codes.map { "${Keys.map[it]!!.group} · ${Keys.name(it, store.jis)}" }
        val main = b.codes.last()
        val mods = b.codes.dropLast(1).toSet()

        val pad = (20 * dp).toInt()
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, names)
            setSelection(codes.indexOf(main).coerceAtLeast(0))
        }
        val modCodes = listOf("ControlLeft", "ShiftLeft", "AltLeft", "MetaLeft")
        val checks = modCodes.map { code ->
            CheckBox(this).apply { text = Keys.label(code, store.jis); isChecked = code in mods }
        }
        val label = EditText(this).apply {
            hint = "表示名（空欄で自動）"
            setText(b.label)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(context).apply { text = "キー" })
            addView(spinner)
            addView(TextView(context).apply { text = "一緒に押す修飾キー"; setPadding(0, pad / 2, 0, 0) })
            addView(LinearLayout(context).apply { checks.forEach { addView(it) } })
            addView(label)
        }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (isNew) "新しいボタン" else "ボタンの設定")
            .setView(view)
            .setPositiveButton("OK") { _, _ ->
                val m = codes[spinner.selectedItemPosition]
                b.codes = (modCodes.filterIndexed { i, c -> checks[i].isChecked && c != m } + m).toMutableList()
                b.label = label.text.toString().trim()
                customChanged(); keyboard.rebuild()
            }
            .setNeutralButton("削除") { _, _ -> keyboard.remove(b); customChanged() }
            .setNegativeButton("キャンセル") { _, _ -> if (isNew) { keyboard.remove(b); customChanged() } }
            .create()
        dlg.setOnCancelListener { if (isNew) { keyboard.remove(b); customChanged() } }
        dlg.show()
    }

    companion object {
        const val PORT = 8765
        private const val G_LAYOUT = 1
        private const val G_KB = 2
        private const val G_OPT = 3
    }
}

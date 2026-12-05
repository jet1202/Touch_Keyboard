package com.touchkeyboard.app

import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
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

class MainActivity : Activity(), OutputListener, KeyboardView.Callbacks, TouchpadView.Callbacks {

    private lateinit var store: Store
    private lateinit var keyboard: KeyboardView
    private lateinit var touchpad: TouchpadView
    private lateinit var dot: View
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var action: TextView
    private lateinit var editMenu: TextView
    private var output: KeyOutput? = null
    private var profiles: MutableList<CustomLayout> = mutableListOf()
    private var connected = false
    private var detail = ""
    private var askedEnableBt = false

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
        touchpad = TouchpadView(this).apply { callbacks = this@MainActivity; visibility = View.GONE }
        // キーボードとタッチパッドは同じ場所に重ね、どちらか一方だけを表示する
        val content = android.widget.FrameLayout(this).apply {
            addView(keyboard, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(touchpad, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF16171B.toInt())
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, (30 * dp).toInt()))
            addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        })

        applySettings()
        hideSystemBars()
    }

    private fun barText(sp: Float, color: Int) = TextView(this).apply {
        textSize = sp; setTextColor(color); gravity = Gravity.CENTER_VERTICAL; isSingleLine = true
    }

    override fun onStart() {
        super.onStart()
        startOutput()
    }

    override fun onPause() {
        super.onPause()
        touchpad.reset()
        keyboard.releaseAll()
    }

    override fun onStop() {
        super.onStop()
        stopOutput()
    }

    // ------------------------------------------------------------------ 出力 (有線 / 無線 はどちらか一方だけ動かす)
    private val wireless get() = store.mode == "wireless"

    private fun startOutput() {
        stopOutput()
        if (!wireless) {
            output = WiredOutput(this, { store.jis }, { store.repeat }).also { it.start() }
            return
        }
        if (Build.VERSION.SDK_INT < 28) return onOutputState(false, "無線モードは Android 9 以上が必要です")
        val perms = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT, android.Manifest.permission.BLUETOOTH_ADVERTISE) else emptyArray()
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            onOutputState(false, "Bluetooth の権限を許可してください")
            requestPermissions(missing.toTypedArray(), REQ_BT_PERMISSION)
            return
        }
        val bt = BluetoothOutput(this, this, { store.btHost }, { store.btHost = it })
        output = bt
        if (!bt.isBluetoothOn && !askedEnableBt) {
            askedEnableBt = true
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT_ENABLE)
        }
        bt.start()
    }

    private fun stopOutput() {
        touchpad.reset()
        keyboard.releaseAll()
        output?.stop()
        output = null
        connected = false
    }

    private fun setMode(mode: String) {
        if (store.mode == mode) return
        stopOutput()
        store.mode = mode
        askedEnableBt = false
        startOutput()
        applySettings()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_BT_PERMISSION) return
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) startOutput()
        else onOutputState(false, "Bluetooth の権限がないため無線モードを使えません")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_BT_ENABLE && wireless) startOutput()
    }

    override fun onOutputState(connected: Boolean, detail: String) {
        this.connected = connected
        this.detail = detail
        updateBar()
    }

    /** 無線: 接続先の PC を選ぶ (ペアリング済み一覧 + 新規ペアリング) */
    private fun showConnectDialog() {
        val bt = output as? BluetoothOutput ?: return
        if (!bt.isBluetoothOn) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT_ENABLE)
            return
        }
        val devices = bt.bondedDevices
        val names = devices.map { (it.name ?: it.address) + if (it == bt.host) "（接続中）" else "" } + "＋ 新しい PC とペアリング…"
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("接続する PC")
            .setItems(names.toTypedArray()) { _, i ->
                if (i < devices.size) bt.connect(devices[i]) else startPairing(bt)
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun startPairing(bt: BluetoothOutput) {
        startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
            .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 180))
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("PC とペアリング")
            .setMessage("3 分間、このスマホが PC から見えるようになります。\n\n" +
                "PC で「設定 → Bluetooth とデバイス → デバイスの追加 → Bluetooth」を開き、" +
                "「${bt.adapterName}」を選んでください。\n\n" +
                "スマホと PC に確認画面が出たら、両方で許可してください。ペアリングが終わると自動で接続されます。")
            .setPositiveButton("OK", null)
            .show()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars() else { keyboard.releaseAll(); touchpad.reset() }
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
        keyboard.haptics = store.haptics
        keyboard.jis = store.jis
        touchpad.haptics = store.haptics
        touchpad.speed = store.tpSpeed
        touchpad.naturalScroll = store.tpNaturalScroll
        val cur = current()
        if (store.layout == "custom" && cur == null) store.layout = "tkl"
        val isPad = store.layout == TOUCHPAD
        if (isPad) keyboard.releaseAll() else touchpad.reset()
        keyboard.visibility = if (isPad) View.GONE else View.VISIBLE
        touchpad.visibility = if (isPad) View.VISIBLE else View.GONE
        if (store.layout == "custom") keyboard.showCustom(cur!!.buttons)
        else if (!isPad) keyboard.showPreset(store.layout)
        // キーボード配列は横画面、テンキーは端末の向きに従う、カスタムはレイアウトごとの設定
        requestedOrientation = when (store.layout) {
            "numpad", TOUCHPAD -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            "custom" -> if (cur?.portrait == true) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        updateBar()
    }

    private fun updateBar() {
        (dot.background as GradientDrawable).setColor(if (connected) 0xFF2ECC71.toInt() else 0xFFE74C3C.toInt())
        val modeName = if (wireless) "無線" else "有線"
        if (keyboard.editing) {
            title.text = "編集中: ${current()?.name}"
            status.text = "空き場所をドラッグで追加 ／ ドラッグで移動 ／ 四隅で大きさ ／ タップでキー設定"
            editMenu.visibility = View.VISIBLE
            action.text = "完了"
            action.setTextColor(0xFF4A7CFF.toInt())
        } else {
            title.text = when (store.layout) {
                TOUCHPAD -> "$modeName │ タッチパッド"
                "custom" -> "$modeName │ ${current()?.name} · ${if (store.jis) "JIS" else "US"}"
                else -> "$modeName │ ${Layouts.PRESETS[store.layout]} · ${if (store.jis) "JIS" else "US"}"
            }
            status.text = detail
            editMenu.visibility = View.GONE
            action.text = "⋮"
            action.setTextColor(0xFFE8E9EE.toInt())
        }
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
            // 接続方式 (有線 / 無線)
            m.add(G_MODE, 50, 0, "有線（USB）").isChecked = !wireless
            m.add(G_MODE, 51, 1, "無線（Bluetooth）").isChecked = wireless
            m.setGroupCheckable(G_MODE, true, true)
            if (wireless) {
                m.add(G_MODE_OPT, 60, 2, "接続する PC を選ぶ…")
                if (connected) m.add(G_MODE_OPT, 61, 3, "切断")
            }
            // レイアウト一覧: プリセット + 保存したカスタム
            val presets = Layouts.PRESETS.keys.toList()
            presets.forEachIndexed { i, id -> m.add(G_LAYOUT, 10 + i, 100 + i, Layouts.PRESETS[id]).isChecked = store.layout == id }
            m.add(G_LAYOUT, 15, 104, "タッチパッド").isChecked = store.layout == TOUCHPAD
            val inCustom = store.layout == "custom"
            profiles.forEachIndexed { i, p ->
                m.add(G_LAYOUT, 200 + i, 110 + i, p.name).isChecked = inCustom && p === current()
            }
            m.setGroupCheckable(G_LAYOUT, true, true)
            m.add(G_KB, 20, 500, "JIS 配列").isChecked = store.jis
            m.add(G_KB, 21, 501, "US 配列").isChecked = !store.jis
            m.setGroupCheckable(G_KB, true, true)
            if (inCustom) m.add(G_OPT, 3, 600, "「${current()?.name}」を編集…")
            m.add(G_OPT, 40, 601, "＋ 新しいカスタムを作成…")
            // 無線では PC 側 (Windows) がキーリピートを行うので、この設定は有線だけ
            if (store.layout == TOUCHPAD) {
                val sp = m.addSubMenu(G_OPT, 0, 590, "ポインターの速さ…")
                SPEEDS.forEachIndexed { i, (v, label) -> sp.add(9, 70 + i, i, label).isChecked = store.tpSpeed == v }
                sp.setGroupCheckable(9, true, true)
                m.add(G_OPT, 75, 591, "スクロール方向を反転").apply { isCheckable = true; isChecked = !store.tpNaturalScroll }
            }
            if (!wireless) m.add(G_OPT, 30, 602, "キーリピート").apply { isCheckable = true; isChecked = store.repeat }
            m.add(G_OPT, 31, 603, "振動").apply { isCheckable = true; isChecked = store.haptics }
            pm.setOnMenuItemClickListener { item ->
                when (val id = item.itemId) {
                    50 -> setMode("wired")
                    51 -> setMode("wireless")
                    60 -> showConnectDialog()
                    61 -> (output as? BluetoothOutput)?.disconnect()
                    in 10..13 -> { store.layout = presets[id - 10]; applySettings() }
                    15 -> { store.layout = TOUCHPAD; applySettings() }
                    in 70 until 70 + SPEEDS.size -> { store.tpSpeed = SPEEDS[id - 70].first; applySettings() }
                    75 -> { store.tpNaturalScroll = !store.tpNaturalScroll; applySettings() }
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
    override fun keys(codes: List<String>, down: Boolean) {
        output?.keys(codes, down)
    }

    override fun releaseAllKeys() {
        output?.releaseAll()
    }

    override fun mouseMove(dx: Int, dy: Int) {
        output?.mouseMove(dx, dy)
    }

    override fun mouseButton(button: Int, down: Boolean) {
        output?.mouseButton(button, down)
    }

    override fun mouseWheel(ticks: Int) {
        output?.mouseWheel(ticks)
    }

    override fun mouseHWheel(ticks: Int) {
        output?.mouseHWheel(ticks)
    }

    /** ピンチでズームする間は Ctrl を押したままにする (Ctrl + ホイール = ズーム) */
    override fun zoomModifier(down: Boolean) {
        output?.keys(listOf("ControlLeft"), down)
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
        private const val TOUCHPAD = "touchpad"
        private val SPEEDS = listOf(0.6f to "遅い", 1f to "普通", 1.6f to "速い")
        private const val G_LAYOUT = 1
        private const val G_KB = 2
        private const val G_OPT = 3
        private const val G_MODE = 4
        private const val G_MODE_OPT = 5
        private const val REQ_BT_PERMISSION = 1
        private const val REQ_BT_ENABLE = 2
    }
}

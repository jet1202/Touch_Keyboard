package com.touchkeyboard.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 設定とカスタムレイアウトの保存 (端末内) */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("touch_keyboard", Context.MODE_PRIVATE)

    var layout: String
        get() = prefs.getString("layout", "tkl")!!
        set(v) = prefs.edit().putString("layout", v).apply()
    /** 接続方式: "wired" (USB) または "wireless" (Bluetooth) */
    var mode: String
        get() = prefs.getString("mode", "wired")!!
        set(v) = prefs.edit().putString("mode", v).apply()
    /** 無線モードで最後に接続した PC の Bluetooth アドレス */
    var btHost: String
        get() = prefs.getString("btHost", "")!!
        set(v) = prefs.edit().putString("btHost", v).apply()
    var jis: Boolean
        get() = prefs.getBoolean("jis", true)
        set(v) = prefs.edit().putBoolean("jis", v).apply()
    var repeat: Boolean
        get() = prefs.getBoolean("repeat", true)
        set(v) = prefs.edit().putBoolean("repeat", v).apply()
    /** カスタムレイアウトを縦画面で使うか (既定は横画面) */
    var customPortrait: Boolean
        get() = prefs.getBoolean("customPortrait", false)
        set(v) = prefs.edit().putBoolean("customPortrait", v).apply()
    /** タッチパッドのポインターの速さ (0.6 / 1.0 / 1.6) */
    var tpSpeed: Float
        get() = prefs.getFloat("tpSpeed", 1f)
        set(v) = prefs.edit().putFloat("tpSpeed", v).apply()
    /** タッチパッドのスクロール方向 (true = 指の動きに合わせて画面が動く) */
    var tpNaturalScroll: Boolean
        get() = prefs.getBoolean("tpNaturalScroll", true)
        set(v) = prefs.edit().putBoolean("tpNaturalScroll", v).apply()
    var haptics: Boolean
        get() = prefs.getBoolean("haptics", true)
        set(v) = prefs.edit().putBoolean("haptics", v).apply()

    /** 選択中のカスタムレイアウトの id */
    var customId: String
        get() = prefs.getString("customId", "") ?: ""
        set(v) = prefs.edit().putString("customId", v).apply()

    /** 保存済みのカスタムレイアウト一覧。旧形式 (1 つだけ) のデータは自動で引き継ぐ */
    fun loadProfiles(): MutableList<CustomLayout> {
        prefs.getString("profiles", null)?.let { s ->
            try {
                val a = JSONArray(s)
                return MutableList(a.length()) { i ->
                    val o = a.getJSONObject(i)
                    CustomLayout(o.getString("id"), o.getString("name"), o.optBoolean("portrait"), parseButtons(o.getJSONArray("buttons")))
                }
            } catch (_: Exception) { }
        }
        val old = prefs.getString("custom", null)
        val buttons = old?.let { try { parseButtons(JSONArray(it)) } catch (_: Exception) { null } } ?: Layouts.sample()
        return mutableListOf(CustomLayout(CustomLayout.newId(), "カスタム1", customPortrait, buttons))
    }

    fun saveProfiles(list: List<CustomLayout>) {
        val a = JSONArray()
        for (p in list) a.put(JSONObject().apply {
            put("id", p.id); put("name", p.name); put("portrait", p.portrait)
            val bs = JSONArray()
            for (b in p.buttons) bs.put(JSONObject().apply {
                put("x", b.x.toDouble()); put("y", b.y.toDouble()); put("w", b.w.toDouble()); put("h", b.h.toDouble())
                put("codes", JSONArray(b.codes)); put("label", b.label)
            })
            put("buttons", bs)
        })
        prefs.edit().putString("profiles", a.toString()).remove("custom").apply()
    }

    private fun parseButtons(a: JSONArray): MutableList<CustomButton> =
        MutableList(a.length()) { i ->
            val o = a.getJSONObject(i)
            val c = o.getJSONArray("codes")
            CustomButton(
                o.getDouble("x").toFloat(), o.getDouble("y").toFloat(),
                o.getDouble("w").toFloat(), o.getDouble("h").toFloat(),
                MutableList(c.length()) { c.getString(it) }.filter { Keys.map.containsKey(it) }.toMutableList(),
                o.optString("label"),
            )
        }.filter { it.codes.isNotEmpty() }.toMutableList()
}

/** 名前付きのカスタムレイアウト 1 つぶん */
class CustomLayout(val id: String, var name: String, var portrait: Boolean, val buttons: MutableList<CustomButton>) {
    fun copy(newName: String) = CustomLayout(newId(), newName, portrait,
        buttons.map { CustomButton(it.x, it.y, it.w, it.h, it.codes.toMutableList(), it.label) }.toMutableList())

    companion object {
        fun newId() = java.util.UUID.randomUUID().toString()
    }
}

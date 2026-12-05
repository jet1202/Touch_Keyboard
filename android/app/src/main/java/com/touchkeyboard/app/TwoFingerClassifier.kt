package com.touchkeyboard.app

import kotlin.math.abs
import kotlin.math.hypot

/**
 * 2 本指の動きが「スクロール」か「ズーム (ピンチ)」かを判定する。
 * Android に依存しない純粋な計算なので、PC 上の単体テストで確かめられる。
 *
 * 考え方 (本物のタッチパッドと同じ):
 *  - 2 本の指が同じ向きに動いている → スクロール (指の間隔が多少変わってもズームにしない)
 *  - 2 本の指が逆向きに動き、間隔がはっきり変わった → ズーム
 *  - どちらとも言えないときは、まだ決めずに待つ (迷ったらスクロール寄り)
 */
object TwoFingerClassifier {
    enum class Result { UNDECIDED, SCROLL, ZOOM }

    /** これ以上同じ向きなら (cos) スクロール */
    const val SAME_DIRECTION_COS = 0.2f
    /** ズームにするには、指の間隔がこれ以上 (dp) 変わること */
    const val ZOOM_MIN_SPREAD_DP = 28f
    /** ズームにするには、間隔の変化が 2 本の中心の移動のこの倍以上あること */
    const val ZOOM_SPREAD_RATIO = 1.8f

    /**
     * 座標はすべて dp。s0/s1 = 触れたときの位置、p0/p1 = 今の位置。slopDp = 「動いた」とみなす距離。
     */
    fun classify(
        s0x: Float, s0y: Float, s1x: Float, s1y: Float,
        p0x: Float, p0y: Float, p1x: Float, p1y: Float,
        slopDp: Float,
    ): Result {
        val d0x = p0x - s0x; val d0y = p0y - s0y
        val d1x = p1x - s1x; val d1y = p1y - s1y
        val l0 = hypot(d0x, d0y); val l1 = hypot(d1x, d1y)
        if (maxOf(l0, l1) < slopDp) return Result.UNDECIDED

        // 2 本の中心の移動量と、指の間隔の変化
        val moved = hypot((d0x + d1x) / 2, (d0y + d1y) / 2)
        val spread = abs(hypot(p1x - p0x, p1y - p0y) - hypot(s1x - s0x, s1y - s0y))

        // 両方の指が動いていて、同じ向きならスクロール
        if (l0 > slopDp / 2 && l1 > slopDp / 2) {
            val cos = (d0x * d1x + d0y * d1y) / (l0 * l1)
            if (cos > SAME_DIRECTION_COS) return Result.SCROLL
        }
        // 間隔がはっきり変わり、それが中心の移動より大きいときだけズーム
        if (spread > ZOOM_MIN_SPREAD_DP && spread > moved * ZOOM_SPREAD_RATIO) return Result.ZOOM
        // 中心が動いているならスクロール。そうでなければもう少し様子を見る
        if (moved > slopDp) return Result.SCROLL
        return Result.UNDECIDED
    }
}

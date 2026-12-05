package com.touchkeyboard.app

import com.touchkeyboard.app.TwoFingerClassifier.Result
import org.junit.Assert.assertEquals
import org.junit.Test

/** 2 本指の判定のテスト。座標は dp、2 本の指は最初 100dp 離れて横に並んでいる */
class TwoFingerClassifierTest {
    private val slop = 8f

    /** 指 0 を (dx0, dy0)、指 1 を (dx1, dy1) 動かしたときの判定 */
    private fun c(dx0: Float, dy0: Float, dx1: Float, dy1: Float) =
        TwoFingerClassifier.classify(0f, 0f, 100f, 0f, dx0, dy0, 100f + dx1, dy1, slop)

    @Test fun `parallel move up is scroll`() = assertEquals(Result.SCROLL, c(0f, -60f, 0f, -60f))
    @Test fun `parallel move sideways is scroll`() = assertEquals(Result.SCROLL, c(-60f, 0f, -60f, 0f))
    @Test fun `diagonal scroll is scroll`() = assertEquals(Result.SCROLL, c(-40f, -40f, -40f, -40f))

    // スクロール中に指の間隔が広がってしまう (以前はこれがズームになっていた)
    @Test fun `scroll up while fingers drift apart is scroll`() = assertEquals(Result.SCROLL, c(-15f, -60f, 15f, -60f))
    @Test fun `scroll up while fingers drift together is scroll`() = assertEquals(Result.SCROLL, c(12f, -50f, -12f, -50f))
    @Test fun `scroll with uneven fingers is scroll`() = assertEquals(Result.SCROLL, c(0f, -30f, 10f, -60f))
    @Test fun `scroll with one finger lagging is scroll`() = assertEquals(Result.SCROLL, c(0f, -3f, 0f, -40f))

    // 以前の判定では、スクロールの出だしで指が少し開くとズームになっていた
    @Test fun `start of scroll with fingers opening slightly is scroll`() = assertEquals(Result.SCROLL, c(-10f, -9f, 10f, -9f))

    // 本当のピンチはズーム
    @Test fun `pinch out is zoom`() = assertEquals(Result.ZOOM, c(-20f, 0f, 20f, 0f))
    @Test fun `pinch in is zoom`() = assertEquals(Result.ZOOM, c(18f, 0f, -18f, 0f))
    @Test fun `diagonal pinch is zoom`() = assertEquals(Result.ZOOM, c(-16f, 12f, 16f, -12f))
    @Test fun `pinch with one finger is zoom`() = assertEquals(Result.ZOOM, c(0f, 0f, 40f, 0f))

    // まだ決めない
    @Test fun `tiny movement is undecided`() = assertEquals(Result.UNDECIDED, c(3f, -3f, 3f, -3f))
    @Test fun `small pinch is undecided`() = assertEquals(Result.UNDECIDED, c(-9f, 0f, 9f, 0f))
}

package com.example

import android.graphics.Bitmap
import android.graphics.Color
import com.example.model.BallKind
import com.example.model.FeltPreset
import com.example.model.NormalizedRect
import com.example.model.TurnOwner
import com.example.vision.PoolVisionAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PoolVisionAnalyzerRobolectricTest {

    @Test
    fun `analyzer classifies cue solid stripe 8-ball HUD turn ring and ball-in-hand halo on bitmap`() {
        val w = 640
        val h = 360
        val pixels = IntArray(w * h) { Color.rgb(18, 22, 26) }

        fun setPx(x: Int, y: Int, color: Int) {
            if (x in 0 until w && y in 0 until h) {
                pixels[y * w + x] = color
            }
        }

        fun fillRect(x0: Int, y0: Int, x1: Int, y1: Int, color: Int) {
            for (y in y0.coerceIn(0, h - 1)..y1.coerceIn(0, h - 1)) {
                for (x in x0.coerceIn(0, w - 1)..x1.coerceIn(0, w - 1)) {
                    pixels[y * w + x] = color
                }
            }
        }

        fun strokeRing(cx: Float, cy: Float, radius: Float, halfStroke: Float, color: Int) {
            val rMax = radius + halfStroke
            val rMin = radius - halfStroke
            for (y in (cy - rMax - 1).toInt()..(cy + rMax + 1).toInt()) {
                for (x in (cx - rMax - 1).toInt()..(cx + rMax + 1).toInt()) {
                    val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy))
                    if (d in rMin..rMax) setPx(x, y, color)
                }
            }
        }

        fun fillCircle(cx: Float, cy: Float, radius: Float, color: Int) {
            val rSq = radius * radius
            for (y in (cy - radius - 1).toInt()..(cy + radius + 1).toInt()) {
                for (x in (cx - radius - 1).toInt()..(cx + radius + 1).toInt()) {
                    val dx = x - cx
                    val dy = y - cy
                    if (dx * dx + dy * dy <= rSq) setPx(x, y, color)
                }
            }
        }

        fun fillStripedCircle(cx: Float, cy: Float, radius: Float, whiteColor: Int, bandColor: Int) {
            val rSq = radius * radius
            val halfBand = radius * 0.48f
            for (y in (cy - radius - 1).toInt()..(cy + radius + 1).toInt()) {
                for (x in (cx - radius - 1).toInt()..(cx + radius + 1).toInt()) {
                    val dx = x - cx
                    val dy = y - cy
                    if (dx * dx + dy * dy <= rSq) {
                        val c = if (abs(dy) <= halfBand) bandColor else whiteColor
                        setPx(x, y, c)
                    }
                }
            }
        }

        // Left HUD active bright green timer ring
        strokeRing(cx = 90f, cy = 26f, radius = 16f, halfStroke = 3.5f, color = Color.rgb(30, 235, 110))

        // Playable table felt inside [0.08..0.92, 0.18..0.88]
        val tLeft = (w * 0.08f).toInt()
        val tTop = (h * 0.18f).toInt()
        val tRight = (w * 0.92f).toInt()
        val tBottom = (h * 0.88f).toInt()
        val tWidth = (tRight - tLeft).toFloat()
        val tCenterY = (tTop + tBottom) * 0.5f
        fillRect(tLeft, tTop, tRight, tBottom, Color.rgb(14, 108, 66))

        val r = 11f

        // 1) Cue ball at left-mid with pulsing cyan Ball-in-Hand halo ring
        val cueX = tLeft + tWidth * 0.22f
        val cueY = tCenterY
        strokeRing(cueX, cueY, radius = r * 1.65f, halfStroke = 2.0f, color = Color.rgb(80, 240, 255))
        fillCircle(cueX, cueY, r, Color.rgb(245, 247, 246))

        // 2) Solid blue ball (#2)
        fillCircle(tLeft + tWidth * 0.45f, tCenterY - 32f, r, Color.rgb(22, 110, 245))

        // 3) Striped red ball (#11): white caps + vivid red center band
        fillStripedCircle(
            cx = tLeft + tWidth * 0.62f,
            cy = tCenterY + 28f,
            radius = r,
            whiteColor = Color.rgb(248, 248, 248),
            bandColor = Color.rgb(228, 38, 48),
        )

        // 4) 8-Ball (black)
        fillCircle(tLeft + tWidth * 0.78f, tCenterY - 12f, r, Color.rgb(18, 20, 22))

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)

        val res = PoolVisionAnalyzer.analyzeBitmap(
            bitmap = bmp,
            feltPreset = FeltPreset.EMERALD,
            sensitivity = 0.65f,
            includeCushions = true,
            includeCombos = false,
            matchPreExistingLine = false,
            customBounds = NormalizedRect(0.08f, 0.18f, 0.92f, 0.88f),
        )

        assertTrue("Expected >= 4 balls detected, got ${res.balls.size}: ${res.balls.map { it.kind }}", res.balls.size >= 4)
        assertTrue("Expected CUE, got ${res.balls.map { it.kind }}", res.balls.any { it.kind == BallKind.CUE })
        assertTrue("Expected SOLID, got ${res.balls.map { it.kind }}", res.balls.any { it.kind == BallKind.SOLID })
        assertTrue("Expected STRIPE, got ${res.balls.map { it.kind }}", res.balls.any { it.kind == BallKind.STRIPE })
        assertTrue("Expected EIGHT, got ${res.balls.map { it.kind }}", res.balls.any { it.kind == BallKind.EIGHT })
        assertEquals(TurnOwner.MY_TURN, res.hudTurnOwner)
        assertTrue("Expected Ball-in-Hand halo hint true", res.ballInHandHint)
    }
}

package com.deepugupta.wispr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View.MeasureSpec
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws the Vani 3D Fibonacci Ripple Orb in IDLE and REC modes with Android's graphics engine. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "xxhdpi")
class BubbleViewTest {

    private fun centerOrbHeight(name: String, levels: List<Float>): Int {
        val v = BubbleView(RuntimeEnvironment.getApplication())
        v.setMode(BubbleView.Mode.REC)
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        v.measure(any, any)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        levels.forEach { v.pushLevel(it) }
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val dir = File("build/wave").apply { mkdirs() }
        val shown = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        Canvas(shown).apply { drawColor(Color.parseColor("#35383F")); drawBitmap(b, 0f, 0f, null) }
        File(dir, "$name.png").outputStream().use { shown.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val middle = v.width * 3 / 10 until v.width * 7 / 10
        return (0 until v.height).count { y -> middle.any { x -> Color.alpha(b.getPixel(x, y)) > 40 } }
    }

    @Test
    fun orbHasNoHalo() {
        val v = BubbleView(RuntimeEnvironment.getApplication())
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        v.measure(any, any)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File("build/wave").mkdirs()
        File("build/wave/orb.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("halo around the orb", Color.alpha(b.getPixel(v.width / 20, v.height / 2)) == 0)
    }

    @Test
    fun recOrbIsDrawn() {
        val room = List(20) { 0.004f }
        val silent = centerOrbHeight("silent", listOf(0f) + room)
        val voice = centerOrbHeight("voice", room + List(12) { 0.15f })
        val result = "silent $silent, voice $voice"
        println(result)
        assertTrue(result, silent > 30 && voice > 30)
    }
}

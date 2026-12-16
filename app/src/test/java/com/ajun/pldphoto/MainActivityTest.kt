package com.ajun.pldphoto

import android.view.View
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import com.ajun.pldphoto.core.Adjust
import com.ajun.pldphoto.core.CanvasSpec
import com.ajun.pldphoto.core.FrameGeometry
import com.ajun.pldphoto.core.FrameStyle
import com.ajun.pldphoto.core.ParamKey
import com.ajun.pldphoto.core.PolaroidRenderer
import com.ajun.pldphoto.core.Presets
import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MainActivityTest {

    @Test
    fun activity_launches_and_builds_controls() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertNotNull(activity)

        val root = activity.findViewById<View>(R.id.root)
        assertNotNull(root)

        // 分区标签 + 4 个画框 chip + 分隔线 + 日期戳 chip
        val rowFrame = activity.findViewById<LinearLayout>(R.id.rowFrame)
        assertEquals(7, rowFrame.childCount)

        // 分区标签 + 机型按钮 + 「共 N 种」提示
        val rowPresets = activity.findViewById<LinearLayout>(R.id.rowPresets)
        assertEquals(3, rowPresets.childCount)

        // 3 个分组 Tab
        val rowTabs = activity.findViewById<LinearLayout>(R.id.rowTabs)
        assertEquals(3, rowTabs.childCount)

        // 11 个参数滑块，默认只显示「光效」组的 4 个
        val sliderBox = activity.findViewById<LinearLayout>(R.id.sliderBox)
        assertEquals(ParamKey.entries.size, sliderBox.childCount)
        val visible = (0 until sliderBox.childCount).count {
            sliderBox.getChildAt(it).visibility == View.VISIBLE
        }
        assertEquals(4, visible)

        controller.pause().stop().destroy()
    }

    @Test
    fun renderer_outputs_printer_canvas_for_every_style() {
        val renderer = PolaroidRenderer()
        val src = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(180, 140, 110))
        }

        for (style in FrameStyle.entries) {
            val adj = Presets.build(1)
            val out = renderer.render(src, adj, style, "2026.12.11")
            assertEquals(CanvasSpec.WIDTH, out.width)
            assertEquals(CanvasSpec.HEIGHT, out.height)
            // 四角必须是白框（满幅样式除外）
            if (style != FrameStyle.FULL) {
                assertEquals("$style 左上角应为白色", Color.WHITE, out.getPixel(2, 2))
            }
            out.recycle()
        }
        renderer.release()
    }

    @Test
    fun strength_zero_keeps_original_pixels() {
        val renderer = PolaroidRenderer()
        val src = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(90, 160, 200))
        }
        val plain = Adjust().apply { this[ParamKey.STRENGTH] = 0f }
        val out = renderer.render(src, plain, FrameStyle.FULL, null)

        val p = out.getPixel(CanvasSpec.WIDTH / 2, CanvasSpec.HEIGHT / 2)
        assertEquals(90, Color.red(p))
        assertEquals(160, Color.green(p))
        assertEquals(200, Color.blue(p))

        out.recycle()
        renderer.release()
    }

    @Test
    fun frame_geometry_is_inside_canvas() {
        for (style in FrameStyle.entries) {
            val r = FrameGeometry.imageRect(style)
            assertTrue("$style 越界", r.left >= 0 && r.top >= 0)
            assertTrue("$style 越界", r.right <= CanvasSpec.WIDTH)
            assertTrue("$style 越界", r.bottom <= CanvasSpec.HEIGHT)
            assertTrue("$style 宽高异常", r.width() > 100 && r.height() > 100)
        }
    }

    /**
     * 默认参数下必须带输出锐化：这是"细腻"和"糊"的分界线。
     * 用细棋盘格测，默认（DETAIL=0）的边缘对比要明显高于柔化（DETAIL=-100）。
     */
    @Test
    fun default_output_sharpening_beats_softened() {
        val renderer = PolaroidRenderer()
        val w = 534
        val h = 720
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) {
                src.setPixel(
                    x, y,
                    if (((x / 3) + (y / 3)) % 2 == 0) 0xFF2A2A2A.toInt()
                    else 0xFFD6D6D6.toInt()
                )
            }
        }

        val base = Adjust().apply { this[ParamKey.STRENGTH] = 0f }
        val soft = base.copy().apply { this[ParamKey.DETAIL] = -100f }

        val a = renderer.render(src, base, FrameStyle.FULL, null)
        val c = renderer.render(src, soft, FrameStyle.FULL, null)

        val gDefault = gradient(a)
        val gSoft = gradient(c)
        assertTrue(
            "默认锐化($gDefault) 应明显高于柔化($gSoft)",
            gDefault > gSoft * 1.15f
        )

        a.recycle()
        c.recycle()
        src.recycle()
        renderer.release()
    }

    /** 中央区域的平均梯度（局部对比度） */
    private fun gradient(bmp: Bitmap): Float {
        var sum = 0.0
        var n = 0
        for (y in 200 until 500) {
            for (x in 100 until 500) {
                val p = bmp.getPixel(x, y)
                val q = bmp.getPixel(x + 1, y)
                val l1 = Color.red(p) + Color.green(p) + Color.blue(p)
                val l2 = Color.red(q) + Color.green(q) + Color.blue(q)
                sum += kotlin.math.abs(l1 - l2)
                n++
            }
        }
        return (sum / n).toFloat()
    }
}

package com.ajun.pldphoto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.View
import com.ajun.pldphoto.core.Adjust
import com.ajun.pldphoto.core.FrameStyle
import com.ajun.pldphoto.core.ParamKey
import com.ajun.pldphoto.core.PolaroidRenderer
import com.ajun.pldphoto.core.Presets
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * 不是断言型测试，而是把「真实界面」和「真实渲染管线」的结果导出成 PNG，
 * 用于在没有真机的情况下目视验收。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VisualDumpTest {

    private val outDir = File("build/visual").apply { mkdirs() }

    private val photoPath = "C:/Users/AJun/Documents/leidian9/Pictures/CoolMarket/c2778a281d0cda7d0c21af17f47fa14d.jpeg"

    @Test
    fun dump_ui_screenshot() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        val w = 1080
        val h = 2340
        val decor: View = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, w, h)

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        FileOutputStream(File(outDir, "ui_editor.png")).use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bmp.recycle()
        controller.pause().stop().destroy()
    }

    @Test
    fun dump_real_renderer_output() {
        val src = BitmapFactory.decodeFile(photoPath) ?: return
        val renderer = PolaroidRenderer()

        // 单个机型，最接近实拍效果
        run {
            val out = renderer.render(src, Presets.build(1), FrameStyle.INSTANT, "2026.12.11")
            FileOutputStream(File(outDir, "render_single.png")).use {
                out.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            out.recycle()
        }

        // 各预设横向对比（拍立得画框）
        val tiles = Presets.list.indices.map { i ->
            renderer.render(src, Presets.build(i), FrameStyle.INSTANT, null)
        }
        val sheet = Bitmap.createBitmap(626 * tiles.size, 938, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(0xFF121214.toInt())
        tiles.forEachIndexed { i, t ->
            c.drawBitmap(t, (i * 626).toFloat(), 0f, null)
            t.recycle()
        }
        FileOutputStream(File(outDir, "sheet_models.png")).use {
            sheet.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        sheet.recycle()

        // 强度 60 / 满幅，检查滑块微调的效果
        val adj = Presets.build(1).apply {
            this[ParamKey.STRENGTH] = 60f
            this[ParamKey.TEMPERATURE] = 30f
            this[ParamKey.FADE] = 40f
        }
        val custom = renderer.render(src, adj, FrameStyle.FULL, null)
        FileOutputStream(File(outDir, "render_自定义_满幅.png")).use {
            custom.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        custom.recycle()

        renderer.release()
        src.recycle()
    }

    @Test
    fun dump_ui_with_photo() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val src = BitmapFactory.decodeFile(photoPath) ?: return

        val renderer = PolaroidRenderer()
        val preview = renderer.render(src, Presets.build(1), FrameStyle.INSTANT, "2026.12.11")
        activity.findViewById<android.widget.ImageView>(R.id.imgPreview).setImageBitmap(preview)
        activity.findViewById<View>(R.id.hintBox).visibility = View.GONE

        val w = 1080
        val h = 2340
        val decor: View = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, w, h)

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bmp))
        FileOutputStream(File(outDir, "ui_with_photo.png")).use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bmp.recycle()
        preview.recycle()
        src.recycle()
        renderer.release()
        controller.pause().stop().destroy()
    }

    @Test
    fun dump_model_picker() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        val content = activity.buildModelPickerContent { }
        val w = 1080
        content.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST)
        )
        content.layout(0, 0, w, content.measuredHeight)

        val bmp = Bitmap.createBitmap(w, content.measuredHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFF1B1B20.toInt())
        content.draw(canvas)
        FileOutputStream(File(outDir, "ui_model_picker.png")).use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bmp.recycle()
        controller.pause().stop().destroy()
    }

    @Test
    fun dump_symptom_picker() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        val picker = activity.buildSymptomPicker()
        val w = 1080
        picker.root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(3000, View.MeasureSpec.AT_MOST)
        )
        picker.root.layout(0, 0, w, picker.root.measuredHeight)

        val bmp = Bitmap.createBitmap(w, picker.root.measuredHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFF1B1B20.toInt())
        picker.root.draw(canvas)
        FileOutputStream(File(outDir, "ui_ai_dialog.png")).use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bmp.recycle()
        controller.pause().stop().destroy()
    }
}

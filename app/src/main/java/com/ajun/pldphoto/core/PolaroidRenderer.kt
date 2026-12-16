package com.ajun.pldphoto.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 拍立得风格渲染引擎（非线程安全，单线程串行调用）。
 *
 * 管线顺序对应真实一次成像胶片的成像规律：
 *  1. 裁切 + 逐级减半缩放 —— 结果被缓存，拖滑块不重复缩放
 *  2. 自动白平衡     —— 灰世界估计光源色偏（室内荧光/白炽），按机型强度中和
 *  3. 机型传递函数   —— 黑位→gamma→S曲线→柔性肩部漂白（亮部到达纸白）
 *  4. 色相工程       —— 色相旋转 + 色相相关饱和 + 高光漂白 + 高光/阴影分离色调 + 片基色偏
 *  5. 高光溢出       —— halation：乳剂层内散射形成的暖色光晕（半径要小）
 *  6. 输出锐化       —— USM，补回缩放与打印损失的边缘锐度（"细腻"的关键）
 *  7. 颗粒 + 暗角    —— 1px 细颗粒，量很小
 *  8. 相框合成
 *
 * 关于清晰度：打印尺寸下画面只有 534×720，这已是 313dpi 的物理上限，
 * 不可能再提高分辨率。观感上的"细腻"靠的是三件事 ——
 * 降采样不能丢细节、光晕半径不能大、输出端必须补锐化。
 *
 * 与 tools/film_model.py 是同一套数学，改参数先在电脑上校色再搬进来。
 */
class PolaroidRenderer {

    private var baseBmp: Bitmap? = null
    private var baseKey: String? = null

    fun release() {
        baseBmp?.recycle()
        baseBmp = null
        baseKey = null
    }

    fun render(
        src: Bitmap,
        adj: Adjust,
        style: FrameStyle,
        dateText: String? = null
    ): Bitmap {
        val rect = FrameGeometry.imageRect(style)

        val out = Bitmap.createBitmap(CanvasSpec.WIDTH, CanvasSpec.HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)

        val base = baseFor(src, rect)
        val img = base.copy(Bitmap.Config.ARGB_8888, true)

        colorPass(img, adj)
        halationPass(img, adj)
        sharpenPass(img, adj)
        texturePass(img, adj)

        canvas.drawBitmap(img, null, RectF(rect), Paint(Paint.FILTER_BITMAP_FLAG))
        img.recycle()

        if (dateText != null && FrameGeometry.hasBottomMargin(style)) {
            drawDate(canvas, rect, dateText)
        }
        return out
    }

    // ---------------------------------------------------------------- 基图缓存

    private fun baseFor(src: Bitmap, rect: Rect): Bitmap {
        val key = System.identityHashCode(src).toString() + "|" + rect.flattenToString() +
                "|" + src.width + "x" + src.height

        val cached = baseBmp
        if (cached != null && baseKey == key && !cached.isRecycled) return cached

        val img = centerCrop(src, rect.width(), rect.height())
        cached?.recycle()
        baseBmp = img
        baseKey = key
        return img
    }

    // ---------------------------------------------------------------- 裁切

    /**
     * 居中裁切到目标画幅，然后**逐级减半**缩到目标尺寸。
     *
     * 单步双线性在 5~8 倍缩小时只采样 2×2 邻域，大量原始像素被直接丢掉：
     * 细密纹理（头发、织物、树叶）会碎成噪点，边缘会发虚 —— 这是之前"糊"的首因。
     * 每次减半等于做一次 2×2 平均，累积下来接近面积平均，细节保留明显更好。
     */
    private fun centerCrop(src: Bitmap, w: Int, h: Int): Bitmap {
        val srcAspect = src.width.toFloat() / src.height
        val dstAspect = w.toFloat() / h
        val cw: Int
        val ch: Int
        if (srcAspect > dstAspect) {
            ch = src.height
            cw = (src.height * dstAspect).toInt().coerceAtLeast(1)
        } else {
            cw = src.width
            ch = (src.width / dstAspect).toInt().coerceAtLeast(1)
        }
        val left = (src.width - cw) / 2
        val top = (src.height - ch) / 2

        var cur: Bitmap = if (left == 0 && top == 0 && cw == src.width && ch == src.height) {
            src
        } else {
            Bitmap.createBitmap(src, left, top, cw, ch)
        }
        var owned = cur !== src

        while (cur.width / 2 >= w && cur.height / 2 >= h) {
            val nw = max(1, cur.width / 2)
            val nh = max(1, cur.height / 2)
            val next = Bitmap.createScaledBitmap(cur, nw, nh, true)
            if (owned) cur.recycle()
            cur = next
            owned = true
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            cur,
            Rect(0, 0, cur.width, cur.height),
            Rect(0, 0, w, h),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        )
        if (owned) cur.recycle()
        return out
    }

    // ---------------------------------------------------------------- 自动白平衡

    /**
     * 灰世界白平衡：取低饱和、中间亮度的像素求平均，当作"应该是中性灰"的参考。
     * 室内荧光灯/白炽灯造成的整片偏色主要靠这一步中和，
     * 之后再由机型叠上它自己的偏色。
     */
    private fun wbGains(px: IntArray, strength: Float): FloatArray {
        if (strength <= 0.001f) return NEUTRAL
        var sr = 0.0
        var sg = 0.0
        var sb = 0.0
        var n = 0
        var i = 0
        val step = 3
        while (i < px.size) {
            val p = px[i]
            val r = ((p ushr 16) and 0xFF) / 255f
            val g = ((p ushr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            val mx = max(max(r, g), b)
            val mn = min(min(r, g), b)
            val sat = if (mx > 1e-4f) (mx - mn) / mx else 0f
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            if (sat < 0.12f && lum > 0.18f && lum < 0.88f) {
                sr += r; sg += g; sb += b; n++
            }
            i += step
        }
        if (n < 200) return NEUTRAL
        val mr = max((sr / n).toFloat(), 1e-3f)
        val mg = max((sg / n).toFloat(), 1e-3f)
        val mb = max((sb / n).toFloat(), 1e-3f)
        val mean = (mr + mg + mb) / 3f
        return floatArrayOf(
            1f + (mean / mr - 1f) * strength,
            1f + (mean / mg - 1f) * strength,
            1f + (mean / mb - 1f) * strength
        )
    }

    // ---------------------------------------------------------------- 通道 LUT

    private fun buildLuts(
        adj: Adjust,
        stock: FilmStock,
        wb: FloatArray,
        lr: IntArray,
        lg: IntArray,
        lb: IntArray
    ) {
        val ev = adj[ParamKey.EXPOSURE] / 100f * 0.9f
        val gain = 2f.pow(ev)

        val t = adj[ParamKey.TEMPERATURE] / 100f
        val m = adj[ParamKey.TINT] / 100f
        var rGain = 1f + 0.20f * t
        var bGain = 1f - 0.20f * t
        val gGain = 1f - 0.10f * m
        rGain *= (1f + 0.05f * m)
        bGain *= (1f + 0.05f * m)

        val contrast = adj[ParamKey.CONTRAST] / 100f * 0.35f
        val fade = adj[ParamKey.FADE] / 100f * 0.92f

        for (i in 0..255) {
            val base = i / 255f
            lr[i] = encode(filmCurve(base * gain * rGain * wb[0], stock, contrast, fade))
            lg[i] = encode(filmCurve(base * gain * gGain * wb[1], stock, contrast, fade))
            lb[i] = encode(filmCurve(base * gain * bGain * wb[2], stock, contrast, fade))
        }
    }

    /**
     * 机型传递函数：黑位 → gamma → S 曲线 → 柔性肩部。
     *
     * 关键在于肩部**真的到达 1.0**：染料在高密度区饱和失效，
     * 亮部是纯纸白。旧版用 `v - 0.115v⁴` 压顶，最高只到 0.88，
     * 于是整张图顶着一层灰 —— 那是"没曝光够"，不是拍立得。
     */
    private fun filmCurve(v0: Float, stock: FilmStock, contrast: Float, fade: Float): Float {
        val bp = stock.blackPoint
        val wp = stock.whitePoint
        val span = if (wp - bp < 1e-4f) 1e-4f else wp - bp

        var x = (v0 - bp) / span
        x = x.coerceIn(0f, stock.peak)

        var y = x.pow(stock.gamma)
        y = 0.5f + (y - 0.5f) * (1f + stock.sCurve + contrast)

        val knee = stock.knee
        if (y > knee && stock.peak > knee) {
            val o = ((y - knee) / (stock.peak - knee)).coerceIn(0f, 1f)
            y = knee + (1f - knee) * (o * o * (3f - 2f * o))
        }

        if (fade > 0f) {
            y = y * (1f - fade) + fade * (0.085f + y * 0.86f)
        }
        return y.coerceIn(0f, 1f)
    }

    private fun encode(v: Float): Int = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()

    // ---------------------------------------------------------------- 色彩

    private fun colorPass(bmp: Bitmap, adj: Adjust) {
        val strength = (adj[ParamKey.STRENGTH] / 100f).coerceIn(0f, 1f)
        if (strength < 0.001f) return

        val stock = adj.stock
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        val lr = IntArray(256)
        val lg = IntArray(256)
        val lb = IntArray(256)
        buildLuts(adj, stock, wbGains(px, stock.wb), lr, lg, lb)

        // 色相 → 饱和度倍数 / 旋转矩阵（361 项表，按色相角直接索引）
        val satLut = FloatArray(361)
        val cosLut = FloatArray(361)
        val sinLut = FloatArray(361)
        buildHueLut(stock, satLut, cosLut, sinLut)

        val userSat = 1f + adj[ParamKey.SATURATION] / 100f * 0.85f
        val bleach = stock.bleach
        val bleachStart = stock.bleachStart
        val bleachSpan = max(1e-4f, 1f - bleachStart)
        val shT = stock.shadowTint
        val hiT = stock.highlightTint
        val cast = stock.cast
        val inv = 1f - strength

        parallel(h) { y0, y1 ->
            for (y in y0 until y1) {
                var i = y * w
                for (x in 0 until w) {
                    val p = px[i]
                    val oR = (p ushr 16) and 0xFF
                    val oG = (p ushr 8) and 0xFF
                    val oB = p and 0xFF

                    val r0 = lr[oR] / 255f
                    val g0 = lg[oG] / 255f
                    val b0 = lb[oB] / 255f

                    val luma = 0.2126f * r0 + 0.7152f * g0 + 0.0722f * b0
                    val cr = r0 - luma
                    val cb = b0 - luma

                    // 色相角 0~360
                    val mx = max(max(r0, g0), b0)
                    val mn = min(min(r0, g0), b0)
                    val ch = mx - mn
                    var hue = 0f
                    if (ch > 1e-5f) {
                        hue = when {
                            mx == r0 -> 60f * (((g0 - b0) / ch) % 6f)
                            mx == g0 -> 60f * (((b0 - r0) / ch) + 2f)
                            else -> 60f * (((r0 - g0) / ch) + 4f)
                        }
                        if (hue < 0f) hue += 360f
                    }
                    val k = (hue + 0.5f).toInt().coerceIn(0, 360)

                    var s = satLut[k] * userSat
                    if (bleach > 0f) {
                        // 高光漂白：越亮越去饱和（bl^1.25，两次 sqrt 比 pow 快）
                        val bl = ((luma - bleachStart) / bleachSpan).coerceIn(0f, 1f)
                        if (bl > 0f) s *= 1f - bleach * bl * sqrt(sqrt(bl))
                    }

                    val c0 = cosLut[k]
                    val s0 = sinLut[k]
                    val cr2 = (cr * c0 - cb * s0) * s
                    val cb2 = (cr * s0 + cb * c0) * s

                    var r = luma + cr2
                    var g = luma - 0.2973f * cr2 - 0.1010f * cb2
                    var b = luma + cb2

                    // 分离色调：高光偏暖、阴影偏青（染料层串色）
                    val hi0 = ((luma - 0.55f) / 0.45f).coerceIn(0f, 1f)
                    val hi = hi0 * sqrt(hi0)
                    val sh0 = ((0.45f - luma) / 0.42f).coerceIn(0f, 1f)
                    val sh = sh0 * sqrt(sh0)
                    r += hi * hiT[0] + sh * shT[0]
                    g += hi * hiT[1] + sh * shT[1]
                    b += hi * hiT[2] + sh * shT[2]

                    // 片基色偏：整体偏移，白点会被染成暖白/冷白
                    r += cast[0]
                    g += cast[1]
                    b += cast[2]

                    if (strength < 1f) {
                        r = r * strength + (oR / 255f) * inv
                        g = g * strength + (oG / 255f) * inv
                        b = b * strength + (oB / 255f) * inv
                    }

                    px[i] = pack(r, g, b)
                    i++
                }
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    /**
     * 13 节点（每 30°）插值成 361 项查表。
     * 注意：在 (Cr,Cb) 平面正向旋转是往洋红走，故取负号，
     * 让"正角度 = 色相角增大 = 红→橙→黄→绿→青→蓝"符合直觉。
     */
    private fun buildHueLut(stock: FilmStock, sat: FloatArray, cosLut: FloatArray, sinLut: FloatArray) {
        for (k in 0..360) {
            val f = k / 30f
            val i0 = f.toInt().coerceIn(0, 11)
            val fr = f - i0
            val i1 = min(i0 + 1, 12)
            val s0 = stock.satByHue[i0]
            val s1 = stock.satByHue[i1]
            sat[k] = (s0 + (s1 - s0) * fr) * stock.sat
            val d0 = stock.rotByHue[i0]
            val d1 = stock.rotByHue[i1]
            val rad = Math.toRadians(-((d0 + (d1 - d0) * fr) * stock.rotScale).toDouble())
            cosLut[k] = cos(rad).toFloat()
            sinLut[k] = sin(rad).toFloat()
        }
    }

    // ---------------------------------------------------------------- 高光溢出

    private fun halationPass(bmp: Bitmap, adj: Adjust) {
        val stock = adj.stock
        val s = (adj[ParamKey.STRENGTH] / 100f).coerceIn(0f, 1f)
        val soft = (adj[ParamKey.SOFTNESS] / 100f).coerceIn(0f, 1f)
        val amt = (stock.halation + soft * 0.45f) * s
        if (amt < 0.01f) return

        val w = bmp.width
        val h = bmp.height
        val thr = (stock.halationThreshold - soft * 0.22f).coerceIn(0.35f, 0.95f)
        val span = max(1e-3f, 1f - thr)

        // 1) 高光阈值遮罩
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val p = px[i]
            val r = ((p ushr 16) and 0xFF) / 255f
            val g = ((p ushr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val m = ((luma - thr) / span).coerceIn(0f, 1f)
            val v = (m * 255f + 0.5f).toInt()
            px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        mask.setPixels(px, 0, w, 0, 0, w, h)

        // 2) 两级模糊：近距的锐光晕 + 稍远的弥散辉光。
        // 半径必须小 —— 之前用 div=40（约 13px）会在 5cm 的相纸上糊出 1mm 的光斑，
        // 整张图被罩上一层雾，这就是"不清晰"的第二大来源。
        val near = blurBack(mask, w, h, 10)
        val far = blurBack(mask, w, h, 18)
        mask.recycle()

        val np = IntArray(w * h)
        val fp = IntArray(w * h)
        near.getPixels(np, 0, w, 0, 0, w, h)
        far.getPixels(fp, 0, w, 0, 0, w, h)
        near.recycle()
        far.recycle()

        val tint = stock.halationTint
        val k = amt * 0.45f
        val k0 = k * tint[0]
        val k1 = k * tint[1]
        val k2 = k * tint[2]

        bmp.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val m = ((((np[i] ushr 16) and 0xFF) * 0.70f) + (((fp[i] ushr 16) and 0xFF) * 0.30f)) / 255f
            if (m < 0.002f) continue
            val p = px[i]
            val r = ((p ushr 16) and 0xFF) / 255f + m * k0
            val g = ((p ushr 8) and 0xFF) / 255f + m * k1
            val b = (p and 0xFF) / 255f + m * k2
            px[i] = pack(r, g, b)
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    /** 先缩小再放大回来，等价于一次低成本模糊 */
    private fun blurBack(src: Bitmap, w: Int, h: Int, div: Int): Bitmap {
        val sw = max(1, w / div)
        val sh = max(1, h / div)
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val back = Bitmap.createScaledBitmap(small, w, h, true)
        small.recycle()
        return back
    }

    // ---------------------------------------------------------------- 输出锐化

    /**
     * 输出级锐化，两个尺度叠加 —— 这是"细腻"和"糊"之间最关键的一步。
     *
     * 画面只有 534×720，缩小时边缘必然被平均掉一层，热升华打印又会再糊一层。
     * 单尺度的 USM 只能补微对比，印出来还是"软"；冲印流程的标准做法是两层：
     *  · 细尺度（1px 半径）补边缘锐度，让细节"咬住"
     *  · 粗尺度（约 2.5px 半径）补局部对比，让整体不发闷
     * 两者都控制在不会出白边的强度内。
     *
     * 模糊核用 3×3 二项式（近似 sigma 0.85 的高斯），而不是四点十字核：
     * 十字核只取上下左右，会在斜边上产生方向性锯齿。
     */
    private fun sharpenPass(bmp: Bitmap, adj: Adjust) {
        val d = adj[ParamKey.DETAIL] / 100f
        if (d < -0.5f) {
            softenInPlace(bmp, (-d) * 0.8f)
            return
        }
        val fine = (0.55f + d * 0.55f).coerceIn(0f, 1.4f)
        val coarse = (0.28f + d * 0.30f).coerceIn(0f, 0.9f)
        if (fine > 0.02f) unsharpInPlace(bmp, fine, 1)
        if (coarse > 0.02f) unsharpInPlace(bmp, coarse, 2)
    }

    /** out = src + amount * (src - blur(src))，blur 为 passes 次 3×3 二项式模糊 */
    private fun unsharpInPlace(bmp: Bitmap, amount: Float, passes: Int) {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val blur = blurArray(px, w, h, passes)

        parallel(h) { y0, y1 ->
            var i = y0 * w
            val end = y1 * w
            while (i < end) {
                val p = px[i]
                val q = blur[i]
                val r = ((p ushr 16) and 0xFF) + amount * (((p ushr 16) and 0xFF) - ((q ushr 16) and 0xFF))
                val g = ((p ushr 8) and 0xFF) + amount * (((p ushr 8) and 0xFF) - ((q ushr 8) and 0xFF))
                val b = (p and 0xFF) + amount * ((p and 0xFF) - (q and 0xFF))
                px[i] = packInt(r, g, b)
                i++
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    private fun blurArray(src: IntArray, w: Int, h: Int, passes: Int): IntArray {
        var a = src
        repeat(passes) { a = blurOnce(a, w, h) }
        return a
    }

    private fun blurOnce(src: IntArray, w: Int, h: Int): IntArray {
        val out = IntArray(src.size)
        parallel(h) { y0, y1 ->
            for (y in y0 until y1) {
                val up = (if (y > 0) y - 1 else 0) * w
                val dn = (if (y < h - 1) y + 1 else h - 1) * w
                val cur = y * w
                for (x in 0 until w) {
                    val l = if (x > 0) x - 1 else 0
                    val r = if (x < w - 1) x + 1 else w - 1
                    val tl = src[up + l]; val tc = src[up + x]; val tr = src[up + r]
                    val ml = src[cur + l]; val mc = src[cur + x]; val mr = src[cur + r]
                    val bl = src[dn + l]; val bc = src[dn + x]; val br = src[dn + r]

                    val a0 = (tl ushr 16 and 0xFF) + 2 * (tc ushr 16 and 0xFF) + (tr ushr 16 and 0xFF) +
                            2 * (ml ushr 16 and 0xFF) + 4 * (mc ushr 16 and 0xFF) + 2 * (mr ushr 16 and 0xFF) +
                            (bl ushr 16 and 0xFF) + 2 * (bc ushr 16 and 0xFF) + (br ushr 16 and 0xFF)
                    val a1 = (tl ushr 8 and 0xFF) + 2 * (tc ushr 8 and 0xFF) + (tr ushr 8 and 0xFF) +
                            2 * (ml ushr 8 and 0xFF) + 4 * (mc ushr 8 and 0xFF) + 2 * (mr ushr 8 and 0xFF) +
                            (bl ushr 8 and 0xFF) + 2 * (bc ushr 8 and 0xFF) + (br ushr 8 and 0xFF)
                    val a2 = (tl and 0xFF) + 2 * (tc and 0xFF) + (tr and 0xFF) +
                            2 * (ml and 0xFF) + 4 * (mc and 0xFF) + 2 * (mr and 0xFF) +
                            (bl and 0xFF) + 2 * (bc and 0xFF) + (br and 0xFF)

                    val rr = (a0 + 8) shr 4
                    val gg = (a1 + 8) shr 4
                    val bb = (a2 + 8) shr 4
                    out[cur + x] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }
        return out
    }

    private fun softenInPlace(bmp: Bitmap, amount: Float) {
        val w = bmp.width
        val h = bmp.height
        val small = Bitmap.createScaledBitmap(bmp, max(1, w / 3), max(1, h / 3), true)
        val blur = Bitmap.createScaledBitmap(small, w, h, true)
        small.recycle()

        val bp = IntArray(w * h)
        blur.getPixels(bp, 0, w, 0, 0, w, h)
        blur.recycle()

        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val a = amount.coerceIn(0f, 1f)
        val inv = 1f - a

        parallel(h) { y0, y1 ->
            var i = y0 * w
            val end = y1 * w
            while (i < end) {
                val p = px[i]
                val q = bp[i]
                val r = ((p ushr 16) and 0xFF) * inv + ((q ushr 16) and 0xFF) * a
                val g = ((p ushr 8) and 0xFF) * inv + ((q ushr 8) and 0xFF) * a
                val bl = (p and 0xFF) * inv + (q and 0xFF) * a
                px[i] = packInt(r, g, bl)
                i++
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    // ---------------------------------------------------------------- 颗粒 + 暗角

    private fun texturePass(bmp: Bitmap, adj: Adjust) {
        val s = (adj[ParamKey.STRENGTH] / 100f).coerceIn(0f, 1f)
        val grain = ((adj.stock.grainBase + adj[ParamKey.GRAIN]) / 100f).coerceIn(0f, 1.5f) * s
        val vig = ((adj.stock.vignetteBase + adj[ParamKey.VIGNETTE]) / 100f).coerceIn(0f, 1.5f) * s
        if (grain < 0.005f && vig < 0.005f) return

        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        val cx = w / 2f
        val cy = h / 2f
        val maxD = sqrt(cx * cx + cy * cy).coerceAtLeast(1f)
        val useGrain = grain >= 0.005f
        val useVig = vig >= 0.005f

        parallel(h) { y0, y1 ->
            for (y in y0 until y1) {
                val dy = (y - cy) / maxD
                val dy2 = dy * dy
                // 1px 细颗粒：313dpi 下只有 0.08mm，肉眼几乎看不出颗粒本身，
                // 只在上色阶时提供一点"非数码"的微抖动 —— 拍立得显影本来就是细腻的。
                val gy = (y and 255) shl 8
                var i = y * w
                for (x in 0 until w) {
                    val p = px[i]
                    var r = ((p ushr 16) and 0xFF) / 255f
                    var g = ((p ushr 8) and 0xFF) / 255f
                    var b = (p and 0xFF) / 255f

                    if (useVig) {
                        val dx = (x - cx) / maxD
                        val d = sqrt(dx * dx + dy2)
                        val f = smoothstep(0.40f, 1.04f, d)
                        val mul = 1f - f * vig * 0.62f
                        r *= mul
                        g *= mul
                        b *= mul
                    }

                    if (useGrain) {
                        val n = NOISE[gy or (x and 255)]
                        // 暗部颗粒更明显、亮部更干净，符合胶片特性
                        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                        val amp = n * grain * 0.10f * (1f - 0.55f * luma)
                        r += amp
                        g += amp
                        b += amp
                    }

                    px[i] = pack(r, g, b)
                    i++
                }
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    // ---------------------------------------------------------------- 相框文字

    private fun drawDate(canvas: Canvas, imageRect: Rect, text: String) {
        val marginTop = imageRect.bottom.toFloat()
        val marginH = CanvasSpec.HEIGHT - marginTop
        val size = (marginH * 0.155f).coerceIn(22f, 32f)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9A8A74")
            textSize = size
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            letterSpacing = 0.14f
        }
        val baseline = marginTop + marginH * 0.44f + size * 0.35f
        val tw = paint.measureText(text)
        canvas.drawText(text, (CanvasSpec.WIDTH - tw) / 2f, baseline, paint)
    }

    // ---------------------------------------------------------------- 工具

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun pack(r: Float, g: Float, b: Float): Int {
        val ri = (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val gi = (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val bi = (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    private fun packInt(r: Float, g: Float, b: Float): Int {
        val ri = r.coerceIn(0f, 255f).toInt()
        val gi = g.coerceIn(0f, 255f).toInt()
        val bi = b.coerceIn(0f, 255f).toInt()
        return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    private inline fun parallel(h: Int, crossinline action: (Int, Int) -> Unit) {
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 6)
        if (h < 80 || cores == 1) {
            action(0, h)
            return
        }
        val band = (h + cores - 1) / cores
        val threads = ArrayList<Thread>(cores)
        for (t in 0 until cores) {
            val y0 = t * band
            val y1 = min(h, y0 + band)
            if (y0 >= y1) continue
            val th = Thread { action(y0, y1) }
            th.priority = Thread.NORM_PRIORITY
            th.start()
            threads.add(th)
        }
        for (th in threads) {
            try {
                th.join()
            } catch (_: InterruptedException) {
            }
        }
    }

    companion object {
        private val NEUTRAL = floatArrayOf(1f, 1f, 1f)

        /** 256×256 单色噪声，平铺使用，模拟胶片颗粒 */
        private val NOISE: FloatArray by lazy {
            val rnd = java.util.Random(20261211L)
            FloatArray(256 * 256) { rnd.nextFloat() * 2f - 1f }
        }
    }
}

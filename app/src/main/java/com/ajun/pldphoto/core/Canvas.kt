package com.ajun.pldphoto.core

import android.graphics.Rect

/**
 * 输出画布规格。
 *
 * 米家口袋照片打印机 Pro：热升华，313×313 dpi，相纸 2×3 英寸（50×76mm）。
 * 313dpi × 2in = 626px，313dpi × 3in = 938px
 * 所以按 626×938 出图，打印时正好 1:1 映射，不经二次缩放，边缘最清晰。
 */
object CanvasSpec {
    const val WIDTH = 626
    const val HEIGHT = 938
    const val DPI = 313
    const val PAPER_MM = "50 × 76 mm"
    const val SUMMARY = "626 × 938 px · 313dpi · 2×3 英寸相纸"
}

/** 相框样式 */
enum class FrameStyle(val label: String) {
    /**
     * 竖幅 + 大留白底边。
     * 画面 534×720（比例 0.742），与富士 Instax mini 的 46×62mm 画幅几乎一致，
     * 是最贴合 2:3 相纸、纸面利用率最高的拍立得比例。
     */
    INSTANT("拍立得"),

    /**
     * 正方形画面 + 超大底边，经典宝丽来 Polaroid 观感（可手写）。
     */
    SQUARE("方框"),

    /** 四边等宽细白边 */
    THIN("细边"),

    /** 满幅铺满，不留白 */
    FULL("满幅")
}

object FrameGeometry {

    fun imageRect(style: FrameStyle): Rect = when (style) {
        // 左右 46，上 46，下 172
        FrameStyle.INSTANT -> Rect(46, 46, 580, 766)

        // 左右 34，上 56，下 324
        FrameStyle.SQUARE -> Rect(34, 56, 592, 614)

        FrameStyle.THIN -> {
            val m = 26
            Rect(m, m, CanvasSpec.WIDTH - m, CanvasSpec.HEIGHT - m)
        }

        FrameStyle.FULL -> Rect(0, 0, CanvasSpec.WIDTH, CanvasSpec.HEIGHT)
    }

    /** 底部留白是否足够写日期 */
    fun hasBottomMargin(style: FrameStyle): Boolean =
        style == FrameStyle.INSTANT || style == FrameStyle.SQUARE
}

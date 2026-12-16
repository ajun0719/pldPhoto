package com.ajun.pldphoto.core

/**
 * 机型色彩：一套"这台相机 + 这种相纸"的固有色响应。
 *
 * 设计要点：胶片的色彩特征是**机型固有的**，不该做成滑块让用户从零拼出来；
 * 滑块只做在此基础上的人为微调（曝光、色温、饱和……）。
 * 所以选机型 = 选一个 [FilmStock]，其余参数全 0 就是该机型的标准表现。
 *
 * 真实一次成像胶片的三个关键特征：
 *  1. 亮部漂白 —— 染料在高密度区饱和失效，高光是纯纸白，不是灰
 *  2. 中间调陡 —— 反差来自 S 曲线，不是拉黑位
 *  3. 色相扭动 —— 绿往橄榄/黄跑、蓝往青跑、肤色往桃橙跑；饱和度随色相变化
 *
 * 机型之间的差异主要落在四处，这也是现实中肉眼最容易分辨的地方：
 *  · cast（整体色偏）：富士干净偏中性，宝丽来暖黄、暗部泛金
 *  · 反差与肩部：富士亮部切得干脆，宝丽来肩部更软、更容易"糊白"
 *  · 饱和与色相：富士整体更艳、绿更翠；宝丽来更闷、绿更橄榄
 *  · 颗粒与暗角：老机型/方形相纸暗角明显，新机型几乎看不出
 *
 * 参考实现：tools/film_model.py（同一套数学，先在电脑上校色再搬进来）
 */
class FilmStock(
    val id: String,
    /** 显示名，例如 "Instax Mini 13" */
    val name: String,
    /** 分组，用于选择面板 */
    val brand: String,
    /** 一句话性格描述 */
    val note: String,
    /** 自动白平衡强度 0~1（室内荧光/白炽下把光源色偏中和掉，再叠机型自身的偏色） */
    val wb: Float = 0f,
    val blackPoint: Float = 0.02f,
    val whitePoint: Float = 0.98f,
    val gamma: Float = 1.12f,
    /** S 曲线强度，越大中间调越陡 */
    val sCurve: Float = 0.20f,
    /** 高光肩部起点 */
    val knee: Float = 0.80f,
    /** 输入到这个值以上完全漂白为纸白 */
    val peak: Float = 1.05f,
    val sat: Float = 1f,
    /** 13 个色相节点（0,30,…,360°）对应的饱和度倍数 */
    val satByHue: FloatArray = ONES13,
    /** 13 个色相节点对应的色相旋转角度（正 = 红→橙→黄→绿→青→蓝） */
    val rotByHue: FloatArray = ZEROS13,
    /** 色相旋转整体强度 */
    val rotScale: Float = 1f,
    /** 阴影附加色（加到 RGB 上） */
    val shadowTint: FloatArray = ZERO3,
    /** 高光附加色 */
    val highlightTint: FloatArray = ZERO3,
    /**
     * 整体色偏：直接加到每个像素的 RGB 上。
     * 相当于相纸片基的固有染色 —— 暗部抬起来的同时整体偏过去，
     * 这是"宝丽来暖黄"和"富士干净"最直观的区别。
     */
    val cast: FloatArray = ZERO3,
    /** 高光去饱和量（染料漂白） */
    val bleach: Float = 0f,
    val bleachStart: Float = 0.72f,
    /** 高光溢出（乳剂层内散射）强度 */
    val halation: Float = 0f,
    val halationThreshold: Float = 0.80f,
    val halationTint: FloatArray = WARM3,
    /** 颗粒基准量（0~100 量纲，与滑块相加） */
    val grainBase: Float = 0f,
    val vignetteBase: Float = 0f
) {
    val isNone: Boolean get() = id == "none"

    companion object {
        private val ONES13 = FloatArray(13) { 1f }
        private val ZEROS13 = FloatArray(13) { 0f }
        private val ZERO3 = floatArrayOf(0f, 0f, 0f)
        private val WARM3 = floatArrayOf(1f, 0.52f, 0.28f)

        // ------------------------------------------------------------ 色相响应原型

        /** 富士系：整体偏艳，绿更翠、蓝更青，肤色略偏品红 */
        private val FUJI_SAT = floatArrayOf(
            1.16f, 1.20f, 1.14f, 1.06f, 1.10f, 1.04f, 1.00f, 1.00f,
            0.98f, 1.02f, 1.10f, 1.16f, 1.16f
        )
        private val FUJI_ROT = floatArrayOf(
            -3f, 0f, 2f, -4f, -6f, -5f, 0f, 0f, -8f, -6f, 2f, 0f, -3f
        )

        /** 宝丽来系：红橙更浓，绿压成橄榄，蓝压成青，整体更闷 */
        private val POLA_SAT = floatArrayOf(
            1.10f, 1.14f, 1.08f, 1.00f, 0.92f, 0.88f, 0.86f, 0.88f,
            0.84f, 0.90f, 0.98f, 1.04f, 1.10f
        )
        private val POLA_ROT = floatArrayOf(
            8f, 5f, 0f, -8f, -15f, -13f, -6f, -8f, -15f, -12f, 0f, 5f, 8f
        )

        /** 柔和系（SX-70）：几乎不扭，只是轻压饱和 */
        private val SOFT_SAT = floatArrayOf(
            1.02f, 1.04f, 1.02f, 0.98f, 0.94f, 0.92f, 0.92f, 0.94f,
            0.92f, 0.96f, 1.00f, 1.02f, 1.02f
        )
        private val SOFT_ROT = floatArrayOf(
            4f, 2f, 0f, -4f, -8f, -6f, -2f, -4f, -8f, -6f, 0f, 2f, 4f
        )

        /** 浓艳系（Lomo）：红黄绿都推高，青蓝略压 */
        private val PUNCH_SAT = floatArrayOf(
            1.20f, 1.24f, 1.20f, 1.14f, 1.12f, 1.08f, 1.06f, 1.08f,
            1.06f, 1.08f, 1.14f, 1.18f, 1.20f
        )
        private val PUNCH_ROT = floatArrayOf(
            -2f, -2f, 0f, -2f, -4f, -6f, -4f, -6f, -6f, -2f, 0f, 0f, -2f
        )

        /**
         * 恒等：所有参数都是中性值，逐像素原样通过。
         * "原片"用它，这样用户在原片上直接拖滑块也能生效。
         */
        val NONE = FilmStock(
            id = "none", name = "原片", brand = "基础",
            note = "不做任何调色，滑块仍可叠加",
            blackPoint = 0f, whitePoint = 1f,
            gamma = 1f, sCurve = 0f, knee = 1f, peak = 1f,
            sat = 1f
        )

        // ============================================================ 富士 Instax

        /**
         * Instax Mini 13（2026 年 mini 12 的后续机型，同镜头同相纸）：
         * 官方说法是"肤色更通透、阴影更柔"，实测偏复古暖调而非纯中性。
         */
        val MINI13 = FilmStock(
            id = "mini13", name = "Instax Mini 13", brand = "富士 Instax",
            note = "暖调、肤色通透、阴影柔和",
            wb = 0.55f,
            blackPoint = 0.015f, whitePoint = 0.965f,
            gamma = 1.10f, sCurve = 0.20f, knee = 0.82f, peak = 1.02f,
            sat = 1.05f,
            satByHue = FUJI_SAT, rotByHue = FUJI_ROT,
            shadowTint = floatArrayOf(0f, 0.004f, 0.006f),
            highlightTint = floatArrayOf(0.008f, 0.005f, -0.007f),
            cast = floatArrayOf(0.006f, 0.002f, -0.008f),
            bleach = 0.44f, bleachStart = 0.60f,
            halation = 0.14f, halationThreshold = 0.84f,
            halationTint = floatArrayOf(1f, 0.58f, 0.36f),
            grainBase = 4f, vignetteBase = 5f
        )

        /** Instax Mini 12：明亮中性，青橙过渡最平滑，最"不挑片"的一台 */
        val MINI12 = FilmStock(
            id = "mini12", name = "Instax Mini 12", brand = "富士 Instax",
            note = "明亮中性、青橙过渡平滑",
            wb = 0.62f,
            blackPoint = 0.010f, whitePoint = 0.972f,
            gamma = 1.12f, sCurve = 0.24f, knee = 0.85f, peak = 1.00f,
            sat = 1.03f,
            satByHue = FUJI_SAT, rotByHue = FUJI_ROT,
            shadowTint = floatArrayOf(0f, 0.003f, 0.006f),
            highlightTint = floatArrayOf(0.006f, 0.004f, -0.005f),
            cast = floatArrayOf(0f, 0.002f, -0.004f),
            bleach = 0.46f, bleachStart = 0.60f,
            halation = 0.12f, halationThreshold = 0.85f,
            halationTint = floatArrayOf(1f, 0.58f, 0.36f),
            grainBase = 3f, vignetteBase = 4f
        )

        /** Instax Mini 11：反差更硬、暗角更明显，出片更"冲" */
        val MINI11 = FilmStock(
            id = "mini11", name = "Instax Mini 11", brand = "富士 Instax",
            note = "反差更硬、暗角明显",
            wb = 0.55f,
            blackPoint = 0.008f, whitePoint = 0.968f,
            gamma = 1.15f, sCurve = 0.30f, knee = 0.86f, peak = 1.00f,
            sat = 1.10f,
            satByHue = FUJI_SAT, rotByHue = FUJI_ROT,
            shadowTint = floatArrayOf(0f, 0.002f, 0.005f),
            highlightTint = floatArrayOf(0.005f, 0.003f, -0.004f),
            cast = floatArrayOf(0.004f, 0f, -0.006f),
            bleach = 0.48f, bleachStart = 0.62f,
            halation = 0.10f, halationThreshold = 0.86f,
            halationTint = floatArrayOf(1f, 0.58f, 0.36f),
            grainBase = 6f, vignetteBase = 13f
        )

        /** Instax Mini 99：复古暖调、低反差、暗角重，最"胶片"的一台 */
        val MINI99 = FilmStock(
            id = "mini99", name = "Instax Mini 99", brand = "富士 Instax",
            note = "复古暖调、低反差、暗角重",
            wb = 0.35f,
            blackPoint = 0.030f, whitePoint = 0.940f,
            gamma = 1.06f, sCurve = 0.14f, knee = 0.78f, peak = 1.06f,
            sat = 1.00f,
            satByHue = FUJI_SAT, rotByHue = floatArrayOf(
                2f, 3f, 2f, -3f, -7f, -6f, -2f, -2f, -8f, -6f, 1f, 2f, 2f
            ),
            shadowTint = floatArrayOf(0.004f, 0.008f, -0.002f),
            highlightTint = floatArrayOf(0.014f, 0.006f, -0.012f),
            cast = floatArrayOf(0.014f, 0.004f, -0.016f),
            bleach = 0.38f, bleachStart = 0.56f,
            halation = 0.22f, halationThreshold = 0.78f,
            halationTint = floatArrayOf(1f, 0.54f, 0.30f),
            grainBase = 9f, vignetteBase = 15f
        )

        /** Instax Wide：画幅大、宽容度高，观感最"平"最干净 */
        val WIDE = FilmStock(
            id = "wide", name = "Instax Wide", brand = "富士 Instax",
            note = "宽容度高、干净通透",
            wb = 0.60f,
            blackPoint = 0.012f, whitePoint = 0.975f,
            gamma = 1.10f, sCurve = 0.18f, knee = 0.85f, peak = 1.01f,
            sat = 1.02f,
            satByHue = FUJI_SAT, rotByHue = FUJI_ROT,
            shadowTint = floatArrayOf(0f, 0.003f, 0.005f),
            highlightTint = floatArrayOf(0.005f, 0.004f, -0.004f),
            cast = floatArrayOf(0f, 0.002f, -0.003f),
            bleach = 0.44f, bleachStart = 0.62f,
            halation = 0.10f, halationThreshold = 0.86f,
            halationTint = floatArrayOf(1f, 0.60f, 0.38f),
            grainBase = 3f, vignetteBase = 3f
        )

        // ============================================================ 宝丽来

        /** Polaroid Now+：浓郁暖调、暗部泛金、高光肩部偏软 */
        val NOW = FilmStock(
            id = "now", name = "Polaroid Now+", brand = "宝丽来",
            note = "浓郁暖调、暗部泛金",
            wb = 0.30f,
            blackPoint = 0.034f, whitePoint = 0.945f,
            gamma = 1.07f, sCurve = 0.15f, knee = 0.78f, peak = 1.04f,
            sat = 0.98f,
            satByHue = POLA_SAT, rotByHue = POLA_ROT,
            shadowTint = floatArrayOf(0.006f, 0.008f, -0.004f),
            highlightTint = floatArrayOf(0.016f, 0.008f, -0.018f),
            cast = floatArrayOf(0.020f, 0.007f, -0.024f),
            bleach = 0.40f, bleachStart = 0.58f,
            halation = 0.28f, halationThreshold = 0.80f,
            halationTint = floatArrayOf(1f, 0.50f, 0.26f),
            grainBase = 8f, vignetteBase = 9f
        )

        /** Polaroid Go：动态范围窄，暗部容易压死、亮部容易糊白 */
        val GO = FilmStock(
            id = "go", name = "Polaroid Go", brand = "宝丽来",
            note = "动态范围窄、暗部易压死",
            wb = 0.25f,
            blackPoint = 0.050f, whitePoint = 0.930f,
            gamma = 1.04f, sCurve = 0.10f, knee = 0.75f, peak = 1.10f,
            sat = 0.94f,
            satByHue = POLA_SAT, rotByHue = POLA_ROT,
            shadowTint = floatArrayOf(0.008f, 0.006f, -0.002f),
            highlightTint = floatArrayOf(0.014f, 0.006f, -0.014f),
            cast = floatArrayOf(0.016f, 0.005f, -0.018f),
            bleach = 0.34f, bleachStart = 0.56f,
            halation = 0.24f, halationThreshold = 0.76f,
            halationTint = floatArrayOf(1f, 0.50f, 0.28f),
            grainBase = 10f, vignetteBase = 14f
        )

        /** Polaroid 600：经典暖黄、反差高、暗角明显 */
        val P600 = FilmStock(
            id = "p600", name = "Polaroid 600", brand = "宝丽来",
            note = "经典暖黄、高反差",
            wb = 0.20f,
            blackPoint = 0.040f, whitePoint = 0.935f,
            gamma = 1.08f, sCurve = 0.20f, knee = 0.76f, peak = 1.06f,
            sat = 1.02f,
            satByHue = POLA_SAT, rotByHue = POLA_ROT,
            shadowTint = floatArrayOf(0.008f, 0.010f, -0.006f),
            highlightTint = floatArrayOf(0.018f, 0.008f, -0.020f),
            cast = floatArrayOf(0.024f, 0.008f, -0.028f),
            bleach = 0.38f, bleachStart = 0.56f,
            halation = 0.32f, halationThreshold = 0.78f,
            halationTint = floatArrayOf(1f, 0.50f, 0.24f),
            grainBase = 11f, vignetteBase = 17f
        )

        /** Polaroid SX-70：低反差、柔和、颗粒细，最"文艺"的一台 */
        val SX70 = FilmStock(
            id = "sx70", name = "Polaroid SX-70", brand = "宝丽来",
            note = "柔和低反差、颗粒细腻",
            wb = 0.25f,
            blackPoint = 0.048f, whitePoint = 0.920f,
            gamma = 1.00f, sCurve = 0.06f, knee = 0.72f, peak = 1.12f,
            sat = 0.92f,
            satByHue = SOFT_SAT, rotByHue = SOFT_ROT,
            shadowTint = floatArrayOf(0.006f, 0.006f, -0.002f),
            highlightTint = floatArrayOf(0.014f, 0.008f, -0.014f),
            cast = floatArrayOf(0.018f, 0.006f, -0.020f),
            bleach = 0.30f, bleachStart = 0.58f,
            halation = 0.26f, halationThreshold = 0.74f,
            halationTint = floatArrayOf(1f, 0.56f, 0.34f),
            grainBase = 6f, vignetteBase = 10f
        )

        // ============================================================ 其他

        /** Lomo'Instant：高饱和、重暗角、整体偏青 */
        val LOMO = FilmStock(
            id = "lomo", name = "Lomo'Instant", brand = "其他",
            note = "高饱和、重暗角、偏青",
            wb = 0.30f,
            blackPoint = 0.020f, whitePoint = 0.960f,
            gamma = 1.14f, sCurve = 0.28f, knee = 0.82f, peak = 1.02f,
            sat = 1.12f,
            satByHue = PUNCH_SAT, rotByHue = PUNCH_ROT,
            shadowTint = floatArrayOf(-0.004f, 0.004f, 0.010f),
            highlightTint = floatArrayOf(0.004f, 0.006f, -0.002f),
            cast = floatArrayOf(-0.004f, 0.005f, 0.004f),
            bleach = 0.34f, bleachStart = 0.60f,
            halation = 0.16f, halationThreshold = 0.82f,
            halationTint = floatArrayOf(1f, 0.60f, 0.40f),
            grainBase = 9f, vignetteBase = 22f
        )

        /** 黑白（暖调银盐） */
        val MONO = FilmStock(
            id = "mono", name = "黑白", brand = "其他",
            note = "暖调银盐、高反差",
            wb = 0.20f,
            blackPoint = 0.020f, whitePoint = 0.975f,
            gamma = 1.16f, sCurve = 0.30f, knee = 0.86f, peak = 1.02f,
            sat = 0f,
            shadowTint = floatArrayOf(0.006f, 0.004f, 0f),
            highlightTint = floatArrayOf(0.010f, 0.006f, -0.002f),
            cast = floatArrayOf(0.004f, 0.002f, -0.002f),
            halation = 0.22f, halationThreshold = 0.82f,
            halationTint = floatArrayOf(1f, 0.72f, 0.52f),
            grainBase = 16f, vignetteBase = 13f
        )

        /** 全部机型，按展示顺序 */
        val ALL: List<FilmStock> = listOf(
            NONE,
            MINI13, MINI12, MINI11, MINI99, WIDE,
            NOW, GO, P600, SX70,
            LOMO, MONO
        )

        fun byId(id: String): FilmStock = ALL.firstOrNull { it.id == id } ?: NONE
    }
}

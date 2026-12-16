package com.ajun.pldphoto.core

import kotlin.math.abs

/** 参数分组，对应底部三个 Tab */
enum class ParamGroup(val label: String) {
    LIGHT("光效"),
    COLOR("色彩"),
    TEXTURE("质感")
}

/**
 * 所有可调参数。
 * min/max 用于滑块范围，def 为"原片"默认值。
 */
enum class ParamKey(
    val label: String,
    val min: Float,
    val max: Float,
    val def: Float,
    val group: ParamGroup
) {
    EXPOSURE("亮度", -100f, 100f, 0f, ParamGroup.LIGHT),
    CONTRAST("对比", -100f, 100f, 0f, ParamGroup.LIGHT),
    FADE("褪色", 0f, 100f, 0f, ParamGroup.LIGHT),
    SOFTNESS("柔光", 0f, 100f, 0f, ParamGroup.LIGHT),

    TEMPERATURE("色温", -100f, 100f, 0f, ParamGroup.COLOR),
    TINT("色调", -100f, 100f, 0f, ParamGroup.COLOR),
    SATURATION("饱和", -100f, 100f, 0f, ParamGroup.COLOR),
    STRENGTH("强度", 0f, 100f, 100f, ParamGroup.COLOR),

    GRAIN("颗粒", 0f, 100f, 0f, ParamGroup.TEXTURE),
    VIGNETTE("暗角", 0f, 100f, 0f, ParamGroup.TEXTURE),
    DETAIL("锐度", -100f, 100f, 0f, ParamGroup.TEXTURE)
}

/**
 * 调色状态 = 胶片型号（[FilmStock]，决定基本影调与偏色）+ 11 个微调参数。
 *
 * 预设本身就是"选一个胶片型号"，滑块在此基础上做人为微调；
 * 这样既不会出现"从零拼滤镜"的随意感，也保留了按打印机反调的自由度。
 */
class Adjust(vals: FloatArray? = null, var stock: FilmStock = FilmStock.NONE) {

    val values: FloatArray =
        vals?.copyOf() ?: FloatArray(ParamKey.entries.size) { ParamKey.entries[it].def }

    operator fun get(key: ParamKey): Float = values[key.ordinal]

    operator fun set(key: ParamKey, value: Float) {
        values[key.ordinal] = value.coerceIn(key.min, key.max)
    }

    fun copy(): Adjust = Adjust(values, stock)

    fun copyFrom(other: Adjust) {
        other.values.copyInto(values)
        stock = other.stock
    }

    fun reset() {
        ParamKey.entries.forEach { values[it.ordinal] = it.def }
        stock = FilmStock.NONE
    }

    fun isDefault(): Boolean =
        stock.isNone && ParamKey.entries.all { abs(values[it.ordinal] - it.def) < 0.01f }
}

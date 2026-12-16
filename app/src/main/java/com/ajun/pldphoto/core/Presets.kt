package com.ajun.pldphoto.core

/**
 * 预设 = 一个机型（[FilmStock]）。
 *
 * 以前是"从零拼一组滑块"，现在是"选一台相机"：
 * 滑块全部归零就是这台机器的标称色彩，用户想微调再动滑块。
 * 这样"选 Mini 13 就是 Mini 13 修出来的效果"这件事才成立。
 */
class Preset(val stock: FilmStock) {
    val name: String get() = stock.name
    val note: String get() = stock.note
    val brand: String get() = stock.brand
    val id: String get() = stock.id
}

object Presets {

    val list: List<Preset> = FilmStock.ALL.map { Preset(it) }

    fun build(index: Int): Adjust = build(list[index.coerceIn(0, list.lastIndex)].stock)

    fun build(stock: FilmStock): Adjust = Adjust(stock = stock)

    fun indexOf(adjust: Adjust): Int =
        list.indexOfFirst { it.stock.id == adjust.stock.id }

    /** 按品牌分组，供选择面板使用；保持 [list] 的原始顺序 */
    fun grouped(): List<Pair<String, List<Preset>>> {
        val order = LinkedHashMap<String, MutableList<Preset>>()
        for (p in list) order.getOrPut(p.brand) { ArrayList() }.add(p)
        return order.map { it.key to it.value.toList() }
    }
}

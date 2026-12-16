package com.ajun.pldphoto.core

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * AI 打印诊断。
 *
 * 为什么是"诊断"而不是"自动调色"：
 * DeepSeek 的公开 API 是纯文本模型（deepseek-chat / deepseek-reasoner），
 * **没有视觉输入**，它看不到你的照片。所以让它"看图调色"是不可能的，
 * 硬做只会得到一段编造的话。
 *
 * 但有一件它真的很擅长、而且恰好是最难的部分：
 * 你打完一张相纸，盯着实物说"偏蓝、发闷、皮肤脏" —— 从这些症状反推该动哪几个参数、
 * 动多少。这是纯文本推理，模型完全能胜任，而且它比人更不容易漏项。
 *
 * 输出被约束成 JSON，参数名与 [ParamKey] 一一对应，解析后直接叠加到当前状态上。
 */
data class Advice(
    /** 建议换的机型 id；null 表示保持当前 */
    val stockId: String?,
    /** 参数调整量（增量，不是绝对值） */
    val deltas: Map<ParamKey, Float>,
    /** 为什么这么调 */
    val reason: String,
    /** 下一张该怎么试 */
    val next: String
) {
    val noChange: Boolean get() = stockId == null && deltas.isEmpty()
}

object AiAdvisor {

    private const val TIMEOUT_CONNECT = 15_000
    private const val TIMEOUT_READ = 60_000

    /** 常见症状，UI 上做成可多选的 chip，同时也会拼进提示词 */
    val SYMPTOMS = listOf(
        "整体偏蓝/发冷",
        "整体偏黄/发暖",
        "发闷、像蒙了一层雾",
        "对比不足、没精神",
        "亮部糊白、没细节",
        "暗部死黑、没细节",
        "肤色偏红",
        "肤色偏黄、发脏",
        "颜色太艳、失真",
        "颜色太淡、发灰",
        "不够锐、发虚",
        "颗粒太粗",
        "暗角太重"
    )

    /**
     * 调一次诊断。必须在后台线程调用（内部是阻塞 IO）。
     * 失败抛 [IOException]，message 直接可以给用户看。
     */
    fun diagnose(
        apiKey: String,
        model: String,
        adj: Adjust,
        symptoms: List<String>,
        extra: String
    ): Advice {
        if (apiKey.isBlank()) throw IOException("还没填 API Key")

        val body = JSONObject().apply {
            put("model", model.ifBlank { Settings.DEFAULT_MODEL })
            put("temperature", 0.2)
            put("max_tokens", 700)
            put("response_format", JSONObject().put("type", "json_object"))
            put(
                "messages",
                org.json.JSONArray()
                    .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                    .put(JSONObject().put("role", "user").put("content", userPrompt(adj, symptoms, extra)))
            )
        }.toString()

        val raw = post("${Settings.BASE_URL}/chat/completions", apiKey, body)
        val content = JSONObject(raw)
            .optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content")
            ?.trim()
            .orEmpty()

        if (content.isBlank()) throw IOException("模型没有返回内容，稍后再试")
        return parse(content)
    }

    /** 拉一次模型列表，用来验证 Key 是否可用 */
    fun ping(apiKey: String): Int {
        if (apiKey.isBlank()) throw IOException("还没填 API Key")
        val conn = open("${Settings.BASE_URL}/models", apiKey, "GET")
        val code = conn.responseCode
        conn.disconnect()
        if (code !in 200..299) throw IOException("Key 校验失败（HTTP $code）")
        return code
    }

    // ------------------------------------------------------------------ 提示词

    private val SYSTEM_PROMPT = """
        你是拍立得冲印调色师。用户把照片用热升华打印机打到 5×7.6cm 相纸上，
        现在描述成片哪里不对，你要给出【参数调整量】，而不是绝对值。

        可用参数（键名 / 范围 / 正方向效果）：
        EXPOSURE 亮度 -100..100 正=更亮
        CONTRAST 对比 -100..100 正=反差更大、更"精神"
        FADE 褪色 0..100 正=黑位抬起、发灰
        SOFTNESS 柔光 0..100 正=高光更弥散
        TEMPERATURE 色温 -100..100 正=更暖（偏黄红），负=更冷（偏蓝）
        TINT 色调 -100..100 正=偏品红，负=偏绿
        SATURATION 饱和 -100..100 正=更艳
        STRENGTH 强度 0..100 整体效果强度
        GRAIN 颗粒 0..100 正=更粗
        VIGNETTE 暗角 0..100 正=更暗
        DETAIL 锐度 -100..100 正=更锐，负=更柔

        可用机型 id：
        none 原片 / mini13 Instax Mini 13 暖调、肤色通透 / mini12 Instax Mini 12 明亮中性 /
        mini11 Instax Mini 11 反差硬、暗角明显 / mini99 Instax Mini 99 复古暖、低反差 /
        wide Instax Wide 宽容度高 / now Polaroid Now+ 浓郁暖调、暗部泛金 /
        go Polaroid Go 动态范围窄 / p600 Polaroid 600 暖黄、高反差 /
        sx70 Polaroid SX-70 柔和低反差 / lomo Lomo'Instant 高饱和、重暗角 / mono 黑白

        判断规则：
        1. 只在必要时给 deltas，单项幅度一般 5~25，不要超过 40。
        2. 热升华打印普遍"发闷、偏冷、黑位抬亮"：发闷优先加 CONTRAST，不要靠加 SATURATION。
        3. 亮部糊白要降 EXPOSURE 或加 CONTRAST，不要降 SATURATION。
        4. 如果当前机型本身就不合适（比如要富士的干净却选了宝丽来），给 stock。
        5. 参数已经接近极限时，改机型比继续推参数更有效。
        6. 不要给和症状无关的参数。

        只输出一个 JSON 对象，不要 markdown 代码块，不要多余文字：
        {"stock":"机型id或null","deltas":{"参数键":数值},"why":"40字内说清原因","next":"下一张怎么试，30字内"}
    """.trimIndent()

    private fun userPrompt(adj: Adjust, symptoms: List<String>, extra: String): String {
        val nonZero = ParamKey.entries
            .filter { adj[it] != it.def }
            .joinToString("，") { "${it.label}=${adj[it].toInt()}" }
            .ifBlank { "全部默认" }

        return buildString {
            appendLine("当前机型：${adj.stock.name}（id=${adj.stock.id}）")
            appendLine("当前参数：$nonZero")
            appendLine("成片症状：${symptoms.joinToString("、").ifBlank { "未选择" }}")
            if (extra.isNotBlank()) appendLine("补充：$extra")
            append("请给出调整建议。")
        }
    }

    // ------------------------------------------------------------------ 解析

    internal fun parse(content: String): Advice {
        val json = stripFence(content)
        val root = runCatching { JSONObject(json) }
            .getOrElse { throw IOException("模型返回的不是合法 JSON，再试一次") }

        val stockId = root.optString("stock", "")
            .takeIf { it.isNotBlank() && it != "null" }

        val deltas = LinkedHashMap<ParamKey, Float>()
        root.optJSONObject("deltas")?.let { d ->
            for (key in d.keys()) {
                val pk = runCatching { ParamKey.valueOf(key.trim().uppercase()) }.getOrNull() ?: continue
                val v = d.optDouble(key, 0.0).toFloat()
                if (v.isFinite() && kotlin.math.abs(v) >= 0.5f) deltas[pk] = v
            }
        }

        return Advice(
            stockId = stockId,
            deltas = deltas,
            reason = root.optString("why", "").ifBlank { "已按症状调整" },
            next = root.optString("next", "")
        )
    }

    private fun stripFence(s: String): String {
        var t = s.trim()
        if (t.startsWith("```")) {
            t = t.removePrefix("```")
            t = t.removePrefix("json").removePrefix("JSON")
            val end = t.lastIndexOf("```")
            if (end >= 0) t = t.substring(0, end)
        }
        val a = t.indexOf('{')
        val b = t.lastIndexOf('}')
        return if (a in 0 until b) t.substring(a, b + 1) else t
    }

    // ------------------------------------------------------------------ HTTP

    private fun post(url: String, key: String, body: String): String {
        val conn = open(url, key, "POST")
        try {
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException(explain(code, text))
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, key: String, method: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT_CONNECT
            readTimeout = TIMEOUT_READ
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("Accept", "application/json")
        }

    private fun explain(code: Int, body: String): String {
        val detail = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("")
        return when (code) {
            401 -> "Key 无效或已过期，去设置里重新填一次"
            402 -> "账户余额不足"
            429 -> "请求太频繁，等几秒再试"
            in 500..599 -> "DeepSeek 服务暂时不可用（HTTP $code）"
            else -> "请求失败（HTTP $code）${if (detail.isNotBlank()) "：$detail" else ""}"
        }
    }
}

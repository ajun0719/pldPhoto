package com.ajun.pldphoto

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.ajun.pldphoto.core.Adjust
import com.ajun.pldphoto.core.Advice
import com.ajun.pldphoto.core.AiAdvisor
import com.ajun.pldphoto.core.CanvasSpec
import com.ajun.pldphoto.core.FilmStock
import com.ajun.pldphoto.core.FrameGeometry
import com.ajun.pldphoto.core.FrameStyle
import com.ajun.pldphoto.core.ParamGroup
import com.ajun.pldphoto.core.ParamKey
import com.ajun.pldphoto.core.PhotoStore
import com.ajun.pldphoto.core.PolaroidRenderer
import com.ajun.pldphoto.core.Preset
import com.ajun.pldphoto.core.Presets
import com.ajun.pldphoto.core.Settings
import com.ajun.pldphoto.databinding.ActivityMainBinding
import com.google.android.material.slider.Slider
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var settings: Settings

    private val adjust = Adjust()
    private var style = FrameStyle.INSTANT
    private var showDate = false

    private var source: Bitmap? = null
    private var rendered: Bitmap? = null
    private var compareBmp: Bitmap? = null
    private var compareForStyle: FrameStyle? = null
    private var comparing = false

    private val renderer = PolaroidRenderer()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var renderToken = 0
    private var suppress = false

    private class Row(
        val key: ParamKey,
        val root: View,
        val slider: Slider,
        val value: TextView
    )

    private val rows = LinkedHashMap<ParamKey, Row>()
    private val frameChips = LinkedHashMap<FrameStyle, TextView>()
    private val tabViews = LinkedHashMap<ParamGroup, Pair<TextView, View>>()
    private var dateChip: TextView? = null
    private var modelChip: TextView? = null
    private var currentGroup = ParamGroup.LIGHT

    // ------------------------------------------------------------------ 选图

    private val pickMedia =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
            if (uri != null) loadPhoto(uri)
        }

    private val requestWrite =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) saveToGallery() else toast("没有存储权限，无法保存")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        applyInsets()
        buildFrameChips()
        buildModelRow()
        buildTabs()
        buildSliders()
        selectGroup(currentGroup)
        bindActions()
        setupCompare()

        b.btnSave.isEnabled = false
        b.btnShare.isEnabled = false
    }

    private fun applyInsets() {
        val headerTop = b.header.paddingTop
        val actionBottom = b.actionRow.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            b.header.setPadding(
                b.header.paddingLeft,
                headerTop + bars.top,
                b.header.paddingRight,
                b.header.paddingBottom
            )
            b.actionRow.setPadding(
                b.actionRow.paddingLeft,
                b.actionRow.paddingTop,
                b.actionRow.paddingRight,
                actionBottom + bars.bottom
            )
            insets
        }
    }

    // ------------------------------------------------------------------ 构建 UI

    private fun makeChip(label: String, small: Boolean): TextView = TextView(this).apply {
        setText(label)
        textSize = if (small) 11f else 12f
        gravity = Gravity.CENTER
        setTextColor(ContextCompat.getColorStateList(this@MainActivity, R.color.chip_text))
        setBackgroundResource(R.drawable.bg_chip)
        val ph = dp(if (small) 10 else 11)
        val pv = dp(if (small) 5 else 6)
        setPadding(ph, pv, ph, pv)
        maxLines = 1
        isClickable = true
        isFocusable = true
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) }
    }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 10.5f
        setTextColor(0xFF6E695F.toInt())
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(9) }
    }

    private fun buildFrameChips() {
        b.rowFrame.addView(sectionLabel("画框"))
        for (fs in FrameStyle.entries) {
            val chip = makeChip(fs.label, true)
            chip.isSelected = fs == style
            chip.setOnClickListener {
                style = fs
                frameChips.forEach { (k, v) -> v.isSelected = k == fs }
                invalidateCompare()
                if (showDate && !FrameGeometry.hasBottomMargin(fs)) {
                    showDate = false
                    dateChip?.isSelected = false
                }
                requestRender(immediate = true)
            }
            frameChips[fs] = chip
            b.rowFrame.addView(chip)
        }

        val divider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(16)).apply {
                marginEnd = dp(10)
                marginStart = dp(2)
            }
            setBackgroundColor(0x22FFFFFF)
        }
        b.rowFrame.addView(divider)

        val chip = makeChip("日期戳", true)
        chip.setOnClickListener {
            showDate = !showDate
            chip.isSelected = showDate
            if (showDate && !FrameGeometry.hasBottomMargin(style)) {
                style = FrameStyle.INSTANT
                frameChips.forEach { (k, v) -> v.isSelected = k == style }
            }
            requestRender(immediate = true)
        }
        dateChip = chip
        b.rowFrame.addView(chip)
    }

    /**
     * 机型行：一个按钮显示当前机型，点开是完整机型列表。
     * 12 个机型塞不进一行 chip，而且用户需要看到每个机型的性格描述才能选。
     */
    private fun buildModelRow() {
        b.rowPresets.addView(sectionLabel("机型"))
        val chip = makeChip(modelLabel(), false).apply {
            setOnClickListener { showModelPicker() }
        }
        modelChip = chip
        b.rowPresets.addView(chip)

        b.rowPresets.addView(TextView(this).apply {
            text = "共 ${Presets.list.size} 种，点此切换"
            textSize = 10.5f
            setTextColor(0xFF6E695F.toInt())
            gravity = Gravity.CENTER_VERTICAL
        })
    }

    private fun modelLabel(): String = "${adjust.stock.name} ▾"

    private fun refreshModelChip() {
        modelChip?.text = modelLabel()
    }

    private fun buildTabs() {
        for (g in ParamGroup.entries) {
            val holder = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    dp(50),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                setOnClickListener { selectGroup(g) }
            }
            val tv = TextView(this).apply {
                text = g.label
                textSize = 13f
                setTextColor(ContextCompat.getColorStateList(context, R.color.tab_text))
                isSelected = g == currentGroup
            }
            val line = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(2)).apply { topMargin = dp(4) }
                setBackgroundColor(if (g == currentGroup) 0xFFE9C46A.toInt() else Color.TRANSPARENT)
            }
            holder.addView(tv)
            holder.addView(line)
            b.rowTabs.addView(holder)
            tabViews[g] = tv to line
        }
    }

    private fun selectGroup(g: ParamGroup) {
        currentGroup = g
        tabViews.forEach { (key, pair) ->
            val on = key == g
            pair.first.isSelected = on
            pair.second.setBackgroundColor(if (on) 0xFFE9C46A.toInt() else Color.TRANSPARENT)
        }
        rows.forEach { (key, row) ->
            row.root.visibility = if (key.group == g) View.VISIBLE else View.GONE
        }
    }

    private fun buildSliders() {
        for (key in ParamKey.entries) {
            val root = layoutInflater.inflate(R.layout.item_slider, b.sliderBox, false)
            val label = root.findViewById<TextView>(R.id.label)
            val slider = root.findViewById<Slider>(R.id.slider)
            val valueView = root.findViewById<TextView>(R.id.value)

            label.text = key.label
            slider.isTickVisible = false
            slider.valueFrom = key.min
            slider.valueTo = key.max
            slider.value = adjust[key]
            valueView.text = formatValue(key, adjust[key])

            slider.addOnChangeListener { _, v, fromUser ->
                if (!fromUser || suppress) return@addOnChangeListener
                adjust[key] = v
                valueView.text = formatValue(key, v)
                requestRender()
            }

            // 长按名称恢复该项默认值
            label.setOnLongClickListener {
                adjust[key] = key.def
                slider.value = key.def
                valueView.text = formatValue(key, key.def)
                requestRender()
                toast("${key.label} 已恢复默认")
                true
            }

            b.sliderBox.addView(root)
            rows[key] = Row(key, root, slider, valueView)
        }
    }

    private fun bindActions() {
        b.btnPick.setOnClickListener {
            pickMedia.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
        b.btnSave.setOnClickListener { saveToGallery() }
        b.btnShare.setOnClickListener { shareImage() }
        b.btnReset.setOnClickListener {
            adjust.reset()
            refreshModelChip()
            syncSliders()
            requestRender(immediate = true)
            toast("已重置为原片")
        }
        b.btnTip.setOnClickListener { showTips() }
        b.btnAi.setOnClickListener { showAiEntry() }
        b.btnFold.setOnClickListener {
            val collapse = b.sliderBox.visibility == View.VISIBLE
            b.sliderBox.visibility = if (collapse) View.GONE else View.VISIBLE
            b.btnFold.text = if (collapse) "▴" else "▾"
        }
    }

    private fun setupCompare() {
        b.imgPreview.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    comparing = true
                    showCompare(true)
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (comparing) {
                        comparing = false
                        showCompare(false)
                    }
                }
            }
            false
        }
    }

    // ------------------------------------------------------------------ 机型选择

    private fun showModelPicker() {
        var dialog: AlertDialog? = null
        val content = buildModelPickerContent { dialog?.dismiss() }

        val scroll = ScrollView(this).apply { addView(content) }

        dialog = AlertDialog.Builder(this)
            .setTitle("选择机型色彩")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .create()
        dialog.show()
    }

    /** 机型列表内容。抽出来是为了能在测试里直接栅格化验收 */
    internal fun buildModelPickerContent(onPicked: () -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }

        for ((brand, items) in Presets.grouped()) {
            box.addView(TextView(this).apply {
                text = brand
                textSize = 10.5f
                letterSpacing = 0.08f
                setTextColor(0xFF6E695F.toInt())
                setPadding(dp(20), dp(12), dp(20), dp(4))
            })
            for (p in items) {
                box.addView(modelRow(p, onPicked))
            }
        }
        return box
    }

    private fun modelRow(p: Preset, onPicked: () -> Unit): View {
        val selected = p.stock.id == adjust.stock.id
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(9), dp(18), dp(9))
            isClickable = true
            isFocusable = true
            if (selected) setBackgroundColor(0x1FE9C46A)

            val texts = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
            }
            texts.addView(TextView(this@MainActivity).apply {
                text = p.name
                textSize = 14f
                setTextColor(if (selected) 0xFFE9C46A.toInt() else 0xFFF1ECE3.toInt())
            })
            texts.addView(TextView(this@MainActivity).apply {
                text = p.note
                textSize = 11f
                setTextColor(0xFF7C776D.toInt())
                setPadding(0, dp(2), 0, 0)
            })
            addView(
                texts,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )

            if (selected) {
                addView(TextView(this@MainActivity).apply {
                    text = "✓"
                    textSize = 15f
                    setTextColor(0xFFE9C46A.toInt())
                })
            }

            setOnClickListener {
                applyModel(p.stock)
                onPicked()
            }
        }
    }

    private fun applyModel(stock: FilmStock) {
        adjust.stock = stock
        refreshModelChip()
        requestRender(immediate = true)
    }

    // ------------------------------------------------------------------ AI 诊断

    private fun showAiEntry() {
        if (!settings.hasKey) {
            AlertDialog.Builder(this)
                .setTitle("AI 诊断")
                .setMessage(
                    "这里用一个外部 AI（DeepSeek）帮你从打印效果反推参数。\n\n" +
                            "需要先在设置里填入你自己的 DeepSeek API Key —— Key 只保存在本机，" +
                            "不会上传到别处。\n\n" +
                            "说明：DeepSeek 是文本模型，看不到你的照片。它做的是" +
                            "「你说哪里不对 → 它给参数调整量」，不是自动看图调色。"
                )
                .setPositiveButton("去设置") { _, _ -> showKeyDialog() }
                .setNegativeButton("以后再说", null)
                .show()
            return
        }
        showSymptomDialog()
    }

    private fun showKeyDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }

        val input = EditText(this).apply {
            hint = "sk-..."
            setText(settings.apiKey)
            setSelection(text.length)
            textSize = 13f
            setTextColor(0xFFF1ECE3.toInt())
            setHintTextColor(0xFF6E695F.toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setBackgroundColor(0x14FFFFFF)
            setPadding(dp(10), dp(9), dp(10), dp(9))
        }
        box.addView(input)

        box.addView(TextView(this).apply {
            text = "在 platform.deepseek.com 的「API keys」里创建。\n" +
                    "模型：${settings.model}\n" +
                    "Key 存在应用私有目录，卸载即清除。"
            textSize = 10.5f
            setTextColor(0xFF7C776D.toInt())
            setPadding(0, dp(8), 0, 0)
            setLineSpacing(dp(3).toFloat(), 1f)
        })

        AlertDialog.Builder(this)
            .setTitle("DeepSeek API Key")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                settings.apiKey = input.text.toString()
                if (settings.hasKey) {
                    toast("已保存")
                    verifyKey()
                } else {
                    toast("已清空")
                }
            }
            .setNeutralButton("清除") { _, _ ->
                settings.apiKey = ""
                toast("已清除")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun verifyKey() {
        val key = settings.apiKey
        val model = settings.model
        io.execute {
            val result = runCatching { AiAdvisor.ping(key) }
            main.post {
                result.onSuccess { toast("Key 可用") }
                    .onFailure { toast(it.message ?: "Key 校验失败") }
            }
        }
    }

    /** 症状选择面板的内容与状态，抽出来以便在测试里直接栅格化验收 */
    internal class SymptomPicker(
        val root: View,
        val input: EditText,
        val picked: MutableSet<String>
    )

    internal fun buildSymptomPicker(): SymptomPicker {
        val picked = LinkedHashSet<String>()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), 0)
        }

        box.addView(TextView(this).apply {
            text = "打印出来哪里不对？可多选"
            textSize = 12f
            setTextColor(0xFFB9B3A7.toInt())
            setPadding(0, 0, 0, dp(8))
        })

        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (pair in AiAdvisor.SYMPTOMS.chunked(2)) {
            // 必须显式给 MATCH_PARENT：子项是 width=0 + weight=1，
            // 父容器若按 WRAP_CONTENT 测量，权重没有可分配的空间，宽度会算成 0
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            for (sym in pair) {
                val chip = TextView(this)
                chip.text = sym
                chip.textSize = 11f
                chip.gravity = Gravity.CENTER
                chip.maxLines = 1
                chip.setTextColor(ContextCompat.getColorStateList(chip.context, R.color.chip_text))
                chip.setBackgroundResource(R.drawable.bg_chip)
                chip.setPadding(dp(8), dp(9), dp(8), dp(9))
                chip.isClickable = true
                chip.isFocusable = true
                chip.isSelected = false
                chip.setOnClickListener {
                    if (picked.contains(sym)) picked.remove(sym) else picked.add(sym)
                    chip.isSelected = picked.contains(sym)
                }
                line.addView(
                    chip,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = if (pair.size == 2 && sym == pair[0]) dp(6) else 0
                    }
                )
            }
            if (pair.size == 1) {
                line.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            }
            grid.addView(line)
        }
        box.addView(
            grid,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val input = EditText(this).apply {
            hint = "补充一句（可不填）：比如「脸偏红，但墙是白的」"
            textSize = 12f
            setTextColor(0xFFF1ECE3.toInt())
            setHintTextColor(0xFF6E695F.toInt())
            inputType = InputType.TYPE_CLASS_TEXT
            setBackgroundColor(0x14FFFFFF)
            setPadding(dp(10), dp(9), dp(10), dp(9))
        }
        box.addView(
            input,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        )

        box.addView(TextView(this).apply {
            text = "当前机型：${adjust.stock.name}"
            textSize = 10.5f
            setTextColor(0xFF6E695F.toInt())
            setPadding(0, dp(8), 0, 0)
        })

        return SymptomPicker(box, input, picked)
    }

    private fun showSymptomDialog() {
        val picker = buildSymptomPicker()
        AlertDialog.Builder(this)
            .setTitle("AI 诊断")
            .setView(ScrollView(this).apply { addView(picker.root) })
            .setPositiveButton("开始诊断") { _, _ ->
                runDiagnosis(picker.picked.toList(), picker.input.text.toString())
            }
            .setNeutralButton("设置") { _, _ -> showKeyDialog() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun runDiagnosis(symptoms: List<String>, extra: String) {
        if (symptoms.isEmpty() && extra.isBlank()) {
            toast("至少选一个症状，或者写一句描述")
            return
        }
        val key = settings.apiKey
        val model = settings.model
        val snapshot = adjust.copy()

        toast("正在诊断…")
        io.execute {
            val result = runCatching {
                AiAdvisor.diagnose(key, model, snapshot, symptoms, extra)
            }
            main.post {
                result.onSuccess { advice ->
                    if (advice.noChange) {
                        AlertDialog.Builder(this)
                            .setTitle("AI 的建议")
                            .setMessage(advice.reason + "\n\n当前参数已经比较合适，不用再动。")
                            .setPositiveButton("好", null)
                            .show()
                    } else {
                        showAdviceDialog(advice)
                    }
                }.onFailure {
                    AlertDialog.Builder(this)
                        .setTitle("诊断失败")
                        .setMessage(it.message ?: "网络异常，稍后再试")
                        .setPositiveButton("知道了", null)
                        .setNegativeButton("检查 Key") { _, _ -> showKeyDialog() }
                        .show()
                }
            }
        }
    }

    private fun showAdviceDialog(advice: Advice) {
        val lines = ArrayList<String>()
        advice.stockId?.let { id ->
            val s = FilmStock.byId(id)
            if (s.id != adjust.stock.id) lines.add("换机型：${adjust.stock.name} → ${s.name}")
        }
        for ((k, v) in advice.deltas) {
            lines.add(
                "${k.label}：${formatValue(k, adjust[k])} → " +
                        formatValue(k, (adjust[k] + v).coerceIn(k.min, k.max))
            )
        }

        val msg = buildString {
            if (lines.isNotEmpty()) {
                appendLine(lines.joinToString("\n"))
                appendLine()
            }
            appendLine(advice.reason)
            if (advice.next.isNotBlank()) {
                appendLine()
                append("下一张：${advice.next}")
            }
        }

        AlertDialog.Builder(this)
            .setTitle("AI 建议")
            .setMessage(msg.trim())
            .setPositiveButton("应用") { _, _ -> applyAdvice(advice) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun applyAdvice(advice: Advice) {
        advice.stockId?.let { adjust.stock = FilmStock.byId(it) }
        for ((k, v) in advice.deltas) {
            adjust[k] = adjust[k] + v
        }
        refreshModelChip()
        syncSliders()
        requestRender(immediate = true)
        toast("已应用 AI 建议，打一张看看")
    }

    // ------------------------------------------------------------------ 渲染

    private fun requestRender(immediate: Boolean = false) {
        if (source == null) return
        main.removeCallbacks(renderTask)
        if (immediate) main.post(renderTask) else main.postDelayed(renderTask, 45)
    }

    private val renderTask = Runnable { doRender() }

    private fun doRender() {
        val src = source ?: return
        val token = ++renderToken
        val adj = adjust.copy()
        val styleSnap = style
        val date = dateText()

        io.execute {
            val out = runCatching { renderer.render(src, adj, styleSnap, date) }.getOrNull()
            main.post {
                if (token != renderToken) {
                    out?.recycle()
                    return@post
                }
                if (out != null) {
                    val old = rendered
                    rendered = out
                    if (!comparing) b.imgPreview.setImageBitmap(out)
                    old?.recycle()
                }
            }
        }
    }

    private fun invalidateCompare() {
        compareBmp?.recycle()
        compareBmp = null
        compareForStyle = null
    }

    private fun showCompare(showOriginal: Boolean) {
        if (!showOriginal) {
            rendered?.let { b.imgPreview.setImageBitmap(it) }
            return
        }
        val cached = compareBmp
        if (cached != null && compareForStyle == style) {
            b.imgPreview.setImageBitmap(cached)
            return
        }
        val src = source ?: return
        val plain = adjust.copy().apply { this[ParamKey.STRENGTH] = 0f }
        val styleSnap = style
        io.execute {
            val out = runCatching { renderer.render(src, plain, styleSnap, null) }.getOrNull()
            main.post {
                if (out != null) {
                    invalidateCompare()
                    compareBmp = out
                    compareForStyle = styleSnap
                    if (comparing && styleSnap == style) b.imgPreview.setImageBitmap(out)
                }
            }
        }
    }

    private fun dateText(): String? = if (showDate) PhotoStore.todayStamp() else null

    // ------------------------------------------------------------------ 图片加载

    private fun loadPhoto(uri: Uri) {
        toast("正在读取照片…")
        io.execute {
            val bmp = runCatching { PhotoStore.load(this, uri) }.getOrNull()
            main.post {
                if (bmp == null) {
                    toast("这张照片读不出来，换一张试试")
                    return@post
                }
                val old = source
                source = bmp
                old?.recycle()
                invalidateCompare()
                b.hintBox.visibility = View.GONE
                b.btnSave.isEnabled = true
                b.btnShare.isEnabled = true
                doRender()
            }
        }
    }

    // ------------------------------------------------------------------ 保存 / 分享

    private fun saveToGallery() {
        if (source == null) {
            toast("先选一张照片吧")
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestWrite.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }

        b.btnSave.isEnabled = false
        b.btnSave.text = "导出中…"
        val src = source!!
        val adj = adjust.copy()
        val styleSnap = style
        val date = dateText()

        io.execute {
            val out = runCatching { renderer.render(src, adj, styleSnap, date) }.getOrNull()
            val uri = out?.let { PhotoStore.saveToGallery(this, it) }
            out?.recycle()
            main.post {
                b.btnSave.isEnabled = true
                b.btnSave.text = "保存到相册"
                if (uri != null) showSavedDialog() else toast("保存失败，检查一下存储空间")
            }
        }
    }

    private fun shareImage() {
        if (source == null) {
            toast("先选一张照片吧")
            return
        }
        val src = source!!
        val adj = adjust.copy()
        val styleSnap = style
        val date = dateText()
        io.execute {
            val out = runCatching { renderer.render(src, adj, styleSnap, date) }.getOrNull()
            val uri = out?.let { PhotoStore.prepareShareFile(this, it) }
            out?.recycle()
            main.post {
                if (uri != null) {
                    PhotoStore.launchShare(this, uri)
                } else {
                    toast("分享失败")
                }
            }
        }
    }

    private fun showSavedDialog() {
        AlertDialog.Builder(this)
            .setTitle("已保存到相册")
            .setMessage(
                "位置：相册 → Pictures/PolaroidLab\n\n" +
                        "打印方法：打开米家 App → 选择「米家口袋照片打印机 Pro」→ 打印照片 → " +
                        "从相册选这张图。\n\n" +
                        "小提示：若打印出来边缘被裁掉，把画框换成「细边」或「满幅」再导出。"
            )
            .setPositiveButton("去分享") { _, _ -> shareImage() }
            .setNegativeButton("知道了", null)
            .show()
    }

    private fun showTips() {
        AlertDialog.Builder(this)
            .setTitle("打印贴士")
            .setMessage(
                "· 出图规格 ${CanvasSpec.SUMMARY}\n" +
                        "· 相纸 ${CanvasSpec.PAPER_MM}，热升华 16.7 万色，输出 1:1 不缩放最清晰\n\n" +
                        "为什么不能直接打印？\n" +
                        "米家口袋打印机 Pro 走蓝牙私有协议，只允许米家 App 调用，第三方应用无法直接驱动。" +
                        "所以流程是：本应用出图 → 保存到相册 → 米家 App 里选这张图打印。\n\n" +
                        "选机型\n" +
                        "点「机型」选一台真实相机，滑块归零就是它的标称色彩：" +
                        "富士 Instax 干净通透，宝丽来暖黄浓郁，SX-70 柔和低反差。\n\n" +
                        "按打印效果反调\n" +
                        "· 偏色 → 调「色温 / 色调」\n" +
                        "· 发闷发灰 → 加「对比」，不要加「饱和」\n" +
                        "· 太艳失真 → 降「饱和」\n" +
                        "· 糊 → 加「锐度」、降「柔光」\n" +
                        "热升华打印本身会把黑位抬亮一点、颜色略发闷，属于正常现象。\n\n" +
                        "长按预览可以随时对比原图。"
            )
            .setPositiveButton("好", null)
            .show()
    }

    // ------------------------------------------------------------------ 其它

    private fun syncSliders() {
        suppress = true
        rows.forEach { (key, row) ->
            row.slider.value = adjust[key]
            row.value.text = formatValue(key, adjust[key])
        }
        suppress = false
    }

    private fun formatValue(key: ParamKey, v: Float): String {
        val i = v.roundToInt()
        return if (key.min < 0f) {
            if (i > 0) "+$i" else "$i"
        } else {
            "$i"
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacks(renderTask)
        // 不在此处 recycle：渲染可能仍在后台线程进行，交给 GC 回收更安全
        io.shutdownNow()
    }
}

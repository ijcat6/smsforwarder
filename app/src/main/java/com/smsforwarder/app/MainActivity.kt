package com.smsforwarder.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.chip.Chip
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import com.smsforwarder.app.databinding.ActivityMainBinding
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val testExecutor = Executors.newSingleThreadExecutor()

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshOverview() }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 适配 Edge-to-Edge 系统栏与软键盘弹出高度
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        setupTabs()
        loadUiFromConfig()
        bindActions()
    }

    override fun onResume() {
        super.onResume()
        refreshOverview()
        renderLogs()
    }

    private fun setupTabs() {
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                val showOverview = tab.position == 0
                binding.scrollOverview.visibility = if (showOverview) View.VISIBLE else View.GONE
                binding.layoutChannels.visibility = if (showOverview) View.GONE else View.VISIBLE
                if (showOverview) {
                    refreshOverview()
                    renderLogs()
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    private fun loadUiFromConfig() {
        val cfg = ConfigManager.load(this)

        binding.etSim1Name.setText(cfg.sim1Name)
        binding.etSim2Name.setText(cfg.sim2Name)
        binding.etTitleTemplate.setText(cfg.titleTemplate)
        updateTitlePreview()

        binding.switchGotify.isChecked = cfg.gotifyEnabled
        binding.etGotifyUrl.setText(cfg.gotifyUrl)
        binding.etGotifyToken.setText(cfg.gotifyToken)
        binding.layoutGotifyFields.visibility = if (cfg.gotifyEnabled) View.VISIBLE else View.GONE

        binding.switchNtfy.isChecked = cfg.ntfyEnabled
        binding.etNtfyUrl.setText(cfg.ntfyUrl)
        binding.etNtfyToken.setText(cfg.ntfyToken)
        binding.layoutNtfyFields.visibility = if (cfg.ntfyEnabled) View.VISIBLE else View.GONE

        binding.switchFeishu.isChecked = cfg.feishuEnabled
        binding.etFeishuUrl.setText(cfg.feishuUrl)
        binding.etFeishuSecret.setText(cfg.feishuSecret)
        binding.layoutFeishuFields.visibility = if (cfg.feishuEnabled) View.VISIBLE else View.GONE
    }

    private fun readConfigFromUi(): ForwardConfig {
        return ForwardConfig(
            sim1Name = binding.etSim1Name.text?.toString().orEmpty(),
            sim2Name = binding.etSim2Name.text?.toString().orEmpty(),
            titleTemplate = binding.etTitleTemplate.text?.toString().orEmpty(),
            gotifyEnabled = binding.switchGotify.isChecked,
            gotifyUrl = binding.etGotifyUrl.text?.toString().orEmpty(),
            gotifyToken = binding.etGotifyToken.text?.toString().orEmpty(),
            ntfyEnabled = binding.switchNtfy.isChecked,
            ntfyUrl = binding.etNtfyUrl.text?.toString().orEmpty(),
            ntfyToken = binding.etNtfyToken.text?.toString().orEmpty(),
            feishuEnabled = binding.switchFeishu.isChecked,
            feishuUrl = binding.etFeishuUrl.text?.toString().orEmpty(),
            feishuSecret = binding.etFeishuSecret.text?.toString().orEmpty()
        )
    }

    private fun bindActions() {
        // SIM 卡名与标题模板实时预览
        binding.etSim1Name.doAfterTextChanged { updateTitlePreview() }
        binding.etSim2Name.doAfterTextChanged { updateTitlePreview() }
        binding.etTitleTemplate.doAfterTextChanged { updateTitlePreview() }

        // 通道开关联动折叠动画
        binding.switchGotify.setOnCheckedChangeListener { _, isChecked ->
            toggleChannelSection(binding.layoutGotifyFields, isChecked)
        }
        binding.switchNtfy.setOnCheckedChangeListener { _, isChecked ->
            toggleChannelSection(binding.layoutNtfyFields, isChecked)
        }
        binding.switchFeishu.setOnCheckedChangeListener { _, isChecked ->
            toggleChannelSection(binding.layoutFeishuFields, isChecked)
        }

        // 点击概览页通道标签直接跳转到通道设置 Tab
        val jumpToChannels = View.OnClickListener {
            binding.tabLayout.getTabAt(1)?.select()
        }
        binding.chipGotify.setOnClickListener(jumpToChannels)
        binding.chipNtfy.setOnClickListener(jumpToChannels)
        binding.chipFeishu.setOnClickListener(jumpToChannels)

        binding.btnGrantSms.setOnClickListener {
            smsPermissionLauncher.launch(Manifest.permission.RECEIVE_SMS)
        }

        binding.btnIgnoreBattery.setOnClickListener {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }

        binding.btnSave.setOnClickListener {
            val cfg = readConfigFromUi()
            ConfigManager.save(this, cfg)
            refreshOverview()
            showHint("配置已保存")
        }

        binding.btnTest.setOnClickListener {
            val cfg = readConfigFromUi()
            ConfigManager.save(this, cfg)
            val channels = SmsForwarder.enabledChannels(cfg)
            if (channels.isEmpty()) {
                showHint("请先启用并填写至少一个通道")
                return@setOnClickListener
            }

            binding.btnTest.isEnabled = false
            binding.btnTest.text = "发送中..."
            val appCtx = applicationContext
            val testTitle = SmsForwarder.formatTitle(cfg, 0, "10086")
            testExecutor.execute {
                val results = channels.map { ch ->
                    val r = SmsForwarder.sendToChannel(cfg, ch, testTitle, "通道连通性与自定义标题测试正常。")
                    "$ch: ${if (r.success) "成功" else "失败(${r.detail})"}"
                }
                val summary = results.joinToString(" | ")
                ConfigManager.appendLog(appCtx, "手动测试 [$testTitle] -> $summary")
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    binding.btnTest.isEnabled = true
                    binding.btnTest.text = "发送测试"
                    renderLogs()
                    showHint(summary, Snackbar.LENGTH_LONG)
                }
            }
        }

        binding.btnClearLogs.setOnClickListener {
            ConfigManager.clearLogs(this)
            renderLogs()
            showHint("日志已清空")
        }
    }

    private fun updateTitlePreview() {
        val cfg = readConfigFromUi()
        val sim1Preview = SmsForwarder.formatTitle(cfg, 0, "10086")
        val sim2Preview = SmsForwarder.formatTitle(cfg, 1, "10010")
        binding.tvTitlePreview.text = "效果预览：\n卡1 → $sim1Preview\n卡2 → $sim2Preview"
    }

    private fun toggleChannelSection(section: View, expand: Boolean) {
        TransitionManager.beginDelayedTransition(binding.channelsScrollContent)
        section.visibility = if (expand) View.VISIBLE else View.GONE
    }

    private fun refreshOverview() {
        val hasSms = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
        binding.tvSmsStatus.text = if (hasSms) "已授权，系统收到短信时自动唤醒" else "未授权，无法监听新短信"
        binding.btnGrantSms.visibility = if (hasSms) View.GONE else View.VISIBLE

        val pm = getSystemService(PowerManager::class.java)
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        binding.tvBatteryStatus.text =
            if (ignoring) "已加入白名单，休眠唤醒后可正常联网" else "未加入，息屏深度休眠时可能延迟发送"
        binding.btnIgnoreBattery.visibility = if (ignoring) View.GONE else View.VISIBLE

        val cfg = ConfigManager.load(this)
        val activeChannels = SmsForwarder.enabledChannels(cfg)

        updateChannelChip(binding.chipGotify, "Gotify", SmsForwarder.CHANNEL_GOTIFY in activeChannels)
        updateChannelChip(binding.chipNtfy, "ntfy", SmsForwarder.CHANNEL_NTFY in activeChannels)
        updateChannelChip(binding.chipFeishu, "飞书", SmsForwarder.CHANNEL_FEISHU in activeChannels)

        val ready = hasSms && activeChannels.isNotEmpty()
        val bgAttr = if (ready) {
            com.google.android.material.R.attr.colorPrimaryContainer
        } else {
            com.google.android.material.R.attr.colorErrorContainer
        }
        val fgAttr = if (ready) {
            com.google.android.material.R.attr.colorOnPrimaryContainer
        } else {
            com.google.android.material.R.attr.colorOnErrorContainer
        }

        val bgColor = MaterialColors.getColor(binding.root, bgAttr)
        val fgColor = MaterialColors.getColor(binding.root, fgAttr)
        binding.cardSummary.setCardBackgroundColor(bgColor)
        binding.tvSummaryTitle.setTextColor(fgColor)
        binding.tvSummaryDesc.setTextColor(fgColor)

        when {
            !hasSms -> {
                binding.tvSummaryTitle.text = "待授予短信权限"
                binding.tvSummaryDesc.text = "请先在下方授予「短信接收权限」以启用监听"
            }
            activeChannels.isEmpty() -> {
                binding.tvSummaryTitle.text = "尚未配置转发通道"
                binding.tvSummaryDesc.text = "切换到「通道设置」启用并填写至少一个推送目标"
            }
            else -> {
                binding.tvSummaryTitle.text = "转发服务已就绪"
                binding.tvSummaryDesc.text = "已启用 ${activeChannels.size} 个推送通道，点击下方标签可快速修改"
            }
        }
    }

    private fun updateChannelChip(chip: Chip, name: String, active: Boolean) {
        chip.text = if (active) "$name · 已启用" else "$name · 未启用"
        chip.alpha = if (active) 1.0f else 0.55f
    }

    private fun renderLogs() {
        val logs = ConfigManager.getLogList(this)
        binding.containerLogs.removeAllViews()

        if (logs.isEmpty()) {
            binding.tvLogsEmpty.visibility = View.VISIBLE
            binding.btnClearLogs.visibility = View.GONE
            return
        }

        binding.tvLogsEmpty.visibility = View.GONE
        binding.btnClearLogs.visibility = View.VISIBLE

        val colorPrimaryText = MaterialColors.getColor(
            binding.root, com.google.android.material.R.attr.colorOnSurface
        )
        val colorSecondaryText = MaterialColors.getColor(
            binding.root, com.google.android.material.R.attr.colorOnSurfaceVariant
        )
        val dp8 = dpToPx(8)
        val dp10 = dpToPx(10)

        logs.forEachIndexed { index, raw ->
            val itemLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp10, 0, dp10)
            }

            val closeBracket = raw.indexOf(']')
            val timePart = if (raw.startsWith("[") && closeBracket > 0) {
                raw.substring(1, closeBracket)
            } else {
                ""
            }
            val contentPart = if (timePart.isNotEmpty()) {
                raw.substring(closeBracket + 1).trim()
            } else {
                raw
            }

            if (timePart.isNotEmpty()) {
                val tvTime = TextView(this).apply {
                    text = timePart
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setTextColor(colorSecondaryText)
                }
                itemLayout.addView(tvTime)
            }

            val lines = contentPart.split("\n", limit = 2)
            val tvHeader = TextView(this).apply {
                text = lines[0]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(colorPrimaryText)
                setPadding(0, dpToPx(2), 0, 0)
            }
            itemLayout.addView(tvHeader)

            if (lines.size > 1 && lines[1].isNotBlank()) {
                val tvPreview = TextView(this).apply {
                    text = lines[1]
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(colorSecondaryText)
                    setPadding(0, dpToPx(3), 0, 0)
                }
                itemLayout.addView(tvPreview)
            }

            binding.containerLogs.addView(itemLayout)

            if (index < logs.lastIndex) {
                val divider = MaterialDivider(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp8 / 4
                        bottomMargin = dp8 / 4
                    }
                }
                binding.containerLogs.addView(divider)
            }
        }
    }

    private fun showHint(message: String, duration: Int = Snackbar.LENGTH_SHORT) {
        Snackbar.make(binding.rootLayout, message, duration).show()
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), resources.displayMetrics
        ).toInt()
    }
}
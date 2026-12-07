package com.smsforwarder.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.work.WorkManager
import com.google.android.material.chip.Chip
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDividerItemDecoration
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayoutMediator
import com.smsforwarder.app.databinding.ActivityMainBinding
import com.smsforwarder.app.databinding.PageChannelsBinding
import com.smsforwarder.app.databinding.PageOverviewBinding
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var overviewBinding: PageOverviewBinding
    private lateinit var channelsBinding: PageChannelsBinding

    private val logAdapter = LogAdapter()
    private val testExecutor = Executors.newSingleThreadExecutor()

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshOverview() }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        overviewBinding = PageOverviewBinding.inflate(layoutInflater)
        channelsBinding = PageChannelsBinding.inflate(layoutInflater)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        WorkManager.getInstance(applicationContext).apply {
            cancelUniqueWork("battery_monitor_periodic")
            cancelUniqueWork("battery_monitor_charging_poll")
        }

        setupPagerAndTabs()
        setupLogsList()
        loadUiFromConfig()
        bindActions()
    }

    override fun onResume() {
        super.onResume()
        refreshOverview()
        refreshLogs()
    }

    private fun setupPagerAndTabs() {
        val pages = listOf(overviewBinding.root, channelsBinding.root)
        binding.viewPager.adapter = PagesAdapter(pages)
        binding.viewPager.offscreenPageLimit = 1

        val tabTitles = arrayOf("运行概览", "通道设置")
        val tabIcons = intArrayOf(
            R.drawable.ic_tab_overview,
            R.drawable.ic_tab_channels
        )

        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, pos ->
            tab.text = tabTitles[pos]
            tab.setIcon(tabIcons[pos])
        }.attach()
    }

    private fun setupLogsList() {
        val divider = MaterialDividerItemDecoration(this, LinearLayoutManager.VERTICAL).apply {
            isLastItemDecorated = false
        }
        overviewBinding.rvLogs.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = logAdapter
            addItemDecoration(divider)
            itemAnimator = null
        }
    }

    private fun loadUiFromConfig() {
        val cfg = ConfigManager.load(this)

        channelsBinding.etSim1Name.setText(cfg.sim1Name)
        channelsBinding.etSim2Name.setText(cfg.sim2Name)
        channelsBinding.etTitleTemplate.setText(cfg.titleTemplate)
        updateTitlePreview()

        val checkedFilterId = when (cfg.filterMode) {
            ConfigManager.FILTER_INCLUDE -> R.id.btn_filter_include
            ConfigManager.FILTER_EXCLUDE -> R.id.btn_filter_exclude
            else -> R.id.btn_filter_off
        }
        channelsBinding.toggleFilterMode.check(checkedFilterId)
        channelsBinding.etFilterKeywords.setText(cfg.filterKeywords)
        updateFilterUi(checkedFilterId, animate = false)

        channelsBinding.switchGotify.isChecked = cfg.gotifyEnabled
        channelsBinding.etGotifyUrl.setText(cfg.gotifyUrl)
        channelsBinding.etGotifyToken.setText(cfg.gotifyToken)
        channelsBinding.layoutGotifyFields.visibility = if (cfg.gotifyEnabled) View.VISIBLE else View.GONE

        channelsBinding.switchNtfy.isChecked = cfg.ntfyEnabled
        channelsBinding.etNtfyUrl.setText(cfg.ntfyUrl)
        channelsBinding.etNtfyToken.setText(cfg.ntfyToken)
        channelsBinding.layoutNtfyFields.visibility = if (cfg.ntfyEnabled) View.VISIBLE else View.GONE

        channelsBinding.switchFeishu.isChecked = cfg.feishuEnabled
        channelsBinding.etFeishuUrl.setText(cfg.feishuUrl)
        channelsBinding.etFeishuSecret.setText(cfg.feishuSecret)
        channelsBinding.layoutFeishuFields.visibility = if (cfg.feishuEnabled) View.VISIBLE else View.GONE
    }

    private fun readConfigFromUi(): ForwardConfig {
        val filterMode = when (channelsBinding.toggleFilterMode.checkedButtonId) {
            R.id.btn_filter_include -> ConfigManager.FILTER_INCLUDE
            R.id.btn_filter_exclude -> ConfigManager.FILTER_EXCLUDE
            else -> ConfigManager.FILTER_OFF
        }
        return ForwardConfig(
            sim1Name = channelsBinding.etSim1Name.text?.toString().orEmpty(),
            sim2Name = channelsBinding.etSim2Name.text?.toString().orEmpty(),
            titleTemplate = channelsBinding.etTitleTemplate.text?.toString().orEmpty(),
            filterMode = filterMode,
            filterKeywords = channelsBinding.etFilterKeywords.text?.toString().orEmpty(),
            gotifyEnabled = channelsBinding.switchGotify.isChecked,
            gotifyUrl = channelsBinding.etGotifyUrl.text?.toString().orEmpty(),
            gotifyToken = channelsBinding.etGotifyToken.text?.toString().orEmpty(),
            ntfyEnabled = channelsBinding.switchNtfy.isChecked,
            ntfyUrl = channelsBinding.etNtfyUrl.text?.toString().orEmpty(),
            ntfyToken = channelsBinding.etNtfyToken.text?.toString().orEmpty(),
            feishuEnabled = channelsBinding.switchFeishu.isChecked,
            feishuUrl = channelsBinding.etFeishuUrl.text?.toString().orEmpty(),
            feishuSecret = channelsBinding.etFeishuSecret.text?.toString().orEmpty()
        )
    }

    private fun bindActions() {
        val jumpToChannels = View.OnClickListener {
            binding.viewPager.setCurrentItem(1, true)
        }
        overviewBinding.chipGotify.setOnClickListener(jumpToChannels)
        overviewBinding.chipNtfy.setOnClickListener(jumpToChannels)
        overviewBinding.chipFeishu.setOnClickListener(jumpToChannels)

        overviewBinding.btnGrantSms.setOnClickListener {
            smsPermissionLauncher.launch(Manifest.permission.RECEIVE_SMS)
        }
        overviewBinding.btnIgnoreBattery.setOnClickListener {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }
        overviewBinding.btnClearLogs.setOnClickListener {
            ConfigManager.clearLogs(this)
            refreshLogs()
            showHint("日志已清空")
        }

        channelsBinding.etSim1Name.doAfterTextChanged { updateTitlePreview() }
        channelsBinding.etSim2Name.doAfterTextChanged { updateTitlePreview() }
        channelsBinding.etTitleTemplate.doAfterTextChanged { updateTitlePreview() }

        channelsBinding.toggleFilterMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            updateFilterUi(checkedId, animate = true)
        }

        channelsBinding.switchGotify.setOnCheckedChangeListener { _, isChecked ->
            toggleCardSection(channelsBinding.cardGotify, channelsBinding.layoutGotifyFields, isChecked)
        }
        channelsBinding.switchNtfy.setOnCheckedChangeListener { _, isChecked ->
            toggleCardSection(channelsBinding.cardNtfy, channelsBinding.layoutNtfyFields, isChecked)
        }
        channelsBinding.switchFeishu.setOnCheckedChangeListener { _, isChecked ->
            toggleCardSection(channelsBinding.cardFeishu, channelsBinding.layoutFeishuFields, isChecked)
        }

        channelsBinding.btnSave.setOnClickListener {
            ConfigManager.save(this, readConfigFromUi())
            refreshOverview()
            showHint("配置已保存")
        }
        channelsBinding.btnTest.setOnClickListener { sendSmsTest() }
    }

    private fun updateFilterUi(checkedId: Int, animate: Boolean) {
        val showFields = checkedId != R.id.btn_filter_off
        channelsBinding.tvFilterHint.text = when (checkedId) {
            R.id.btn_filter_include -> "白名单模式：仅转发包含下方任一关键词的短信（留空则全部转发）"
            R.id.btn_filter_exclude -> "黑名单模式：包含下方任一关键词的短信将被拦截不转发"
            else -> ""
        }
        if (animate) {
            toggleCardSection(channelsBinding.cardFilter, channelsBinding.layoutFilterFields, showFields)
        } else {
            channelsBinding.layoutFilterFields.visibility = if (showFields) View.VISIBLE else View.GONE
        }
    }

    private fun sendSmsTest() {
        val cfg = readConfigFromUi()
        ConfigManager.save(this, cfg)
        val channels = SmsForwarder.enabledChannels(cfg)
        if (channels.isEmpty()) {
            showHint("请先启用并填写至少一个通道")
            return
        }

        channelsBinding.btnTest.isEnabled = false
        channelsBinding.btnTest.text = "发送中..."
        val appCtx = applicationContext
        val testTitle = SmsForwarder.formatTitle(cfg, 0, "10086")
        testExecutor.execute {
            val results = channels.map { ch ->
                val r = SmsForwarder.sendToChannel(cfg, ch, testTitle, "短信通道连通性与自定义标题测试正常。")
                "$ch: ${if (r.success) "成功" else "失败(${r.detail})"}"
            }
            val summary = results.joinToString(" | ")
            ConfigManager.appendLog(appCtx, "短信测试 [$testTitle] -> $summary")
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                channelsBinding.btnTest.isEnabled = true
                channelsBinding.btnTest.text = "发送测试"
                refreshLogs()
                showHint(summary, Snackbar.LENGTH_LONG)
            }
        }
    }

    private fun updateTitlePreview() {
        val sim1 = channelsBinding.etSim1Name.text?.toString().orEmpty()
        val sim2 = channelsBinding.etSim2Name.text?.toString().orEmpty()
        val tpl = channelsBinding.etTitleTemplate.text?.toString().orEmpty()
        val p1 = SmsForwarder.formatTitle(sim1, sim2, tpl, 0, "10086")
        val p2 = SmsForwarder.formatTitle(sim1, sim2, tpl, 1, "10010")
        channelsBinding.tvTitlePreview.text = "效果预览：\n卡1 → $p1\n卡2 → $p2"
    }

    private fun toggleCardSection(card: ViewGroup, section: View, expand: Boolean) {
        val transition = AutoTransition().apply { duration = 160L }
        TransitionManager.beginDelayedTransition(card, transition)
        section.visibility = if (expand) View.VISIBLE else View.GONE
    }

    private fun refreshOverview() {
        val hasSms = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
        overviewBinding.tvSmsStatus.text = if (hasSms) "已授权，收到短信自动唤醒转发" else "未授权，无法监听新短信"
        overviewBinding.btnGrantSms.visibility = if (hasSms) View.GONE else View.VISIBLE

        val pm = getSystemService(PowerManager::class.java)
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        overviewBinding.tvBatteryStatus.text =
            if (ignoring) "已加入白名单，休眠唤醒后可正常联网" else "未加入，息屏深度休眠时可能延迟发送"
        overviewBinding.btnIgnoreBattery.visibility = if (ignoring) View.GONE else View.VISIBLE

        val cfg = ConfigManager.load(this)
        val activeChannels = SmsForwarder.enabledChannels(cfg)

        updateChannelChip(overviewBinding.chipGotify, "Gotify", SmsForwarder.CHANNEL_GOTIFY in activeChannels)
        updateChannelChip(overviewBinding.chipNtfy, "ntfy", SmsForwarder.CHANNEL_NTFY in activeChannels)
        updateChannelChip(overviewBinding.chipFeishu, "飞书", SmsForwarder.CHANNEL_FEISHU in activeChannels)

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
        overviewBinding.cardSummary.setCardBackgroundColor(bgColor)
        overviewBinding.tvSummaryTitle.setTextColor(fgColor)
        overviewBinding.tvSummaryDesc.setTextColor(fgColor)

        when {
            !hasSms -> {
                overviewBinding.tvSummaryTitle.text = "待授予短信权限"
                overviewBinding.tvSummaryDesc.text = "请先在下方授予「短信接收权限」以启用监听"
            }
            activeChannels.isEmpty() -> {
                overviewBinding.tvSummaryTitle.text = "尚未配置转发通道"
                overviewBinding.tvSummaryDesc.text = "左滑或切换到「通道设置」启用至少一个推送目标"
            }
            else -> {
                val keywordCount = SmsForwarder.parseKeywords(cfg.filterKeywords).size
                val filterTag = when {
                    keywordCount == 0 -> ""
                    cfg.filterMode == ConfigManager.FILTER_INCLUDE -> " · 白名单($keywordCount)"
                    cfg.filterMode == ConfigManager.FILTER_EXCLUDE -> " · 黑名单($keywordCount)"
                    else -> ""
                }
                overviewBinding.tvSummaryTitle.text = "转发服务已就绪$filterTag"
                overviewBinding.tvSummaryDesc.text = "已启用 ${activeChannels.size} 个推送通道，左右滑动可切换设置页"
            }
        }
    }

    private fun updateChannelChip(chip: Chip, name: String, active: Boolean) {
        chip.text = if (active) "$name · 已启用" else "$name · 未启用"
        chip.alpha = if (active) 1.0f else 0.55f
    }

    private fun refreshLogs() {
        val logs = ConfigManager.getLogList(this)
        val isEmpty = logs.isEmpty()
        overviewBinding.tvLogsEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        overviewBinding.btnClearLogs.visibility = if (isEmpty) View.GONE else View.VISIBLE
        overviewBinding.rvLogs.visibility = if (isEmpty) View.GONE else View.VISIBLE
        logAdapter.submitList(logs)
    }

    private fun showHint(message: String, duration: Int = Snackbar.LENGTH_SHORT) {
        Snackbar.make(binding.rootLayout, message, duration).show()
    }

    private class PagesAdapter(private val pages: List<View>) :
        RecyclerView.Adapter<PagesAdapter.PageHolder>() {

        class PageHolder(view: View) : RecyclerView.ViewHolder(view)

        override fun getItemCount(): Int = pages.size

        override fun getItemViewType(position: Int): Int = position

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val page = pages[viewType]
            (page.parent as? ViewGroup)?.removeView(page)
            page.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            return PageHolder(page)
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) = Unit
    }
}
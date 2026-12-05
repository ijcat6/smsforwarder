package com.smsforwarder.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import com.google.android.material.chip.Chip
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDividerItemDecoration
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayoutMediator
import com.smsforwarder.app.databinding.ActivityMainBinding
import com.smsforwarder.app.databinding.PageBatteryBinding
import com.smsforwarder.app.databinding.PageChannelsBinding
import com.smsforwarder.app.databinding.PageOverviewBinding
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var overviewBinding: PageOverviewBinding
    private lateinit var batteryBinding: PageBatteryBinding
    private lateinit var channelsBinding: PageChannelsBinding

    private val logAdapter = LogAdapter()
    private val testExecutor = Executors.newSingleThreadExecutor()
    private var lastSnapshot: BatterySnapshot? = null

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshOverview() }

    // 仅在前台可见时监听电量变化，退到后台自动注销，零耗电
    private val foregroundBatteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                updateLiveBatteryUi(BatteryMonitor.parseIntent(intent))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        overviewBinding = PageOverviewBinding.inflate(layoutInflater)
        batteryBinding = PageBatteryBinding.inflate(layoutInflater)
        channelsBinding = PageChannelsBinding.inflate(layoutInflater)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        setupPagerAndTabs()
        setupLogsList()
        loadUiFromConfig()
        bindActions()

        // 首次打开时确保后台电量调度与配置同步
        BatteryMonitor.syncSchedule(this)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            foregroundBatteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        BatteryMonitor.readSnapshot(this)?.let { updateLiveBatteryUi(it) }
    }

    override fun onResume() {
        super.onResume()
        refreshOverview()
        refreshLogs()
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(foregroundBatteryReceiver)
        } catch (_: Exception) {
        }
    }

    private fun setupPagerAndTabs() {
        val pages = listOf(overviewBinding.root, batteryBinding.root, channelsBinding.root)
        binding.viewPager.adapter = PagesAdapter(pages)
        binding.viewPager.offscreenPageLimit = 2

        val tabTitles = arrayOf("概览", "电量", "通道")
        val tabIcons = intArrayOf(
            R.drawable.ic_tab_overview,
            R.drawable.ic_tab_battery,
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

        // 电量设置页
        batteryBinding.switchBatteryMonitor.isChecked = cfg.batteryEnabled
        batteryBinding.layoutBatteryFields.visibility = if (cfg.batteryEnabled) View.VISIBLE else View.GONE
        batteryBinding.etDeviceName.setText(cfg.deviceName)

        batteryBinding.switchBatteryHigh.isChecked = cfg.batteryHighEnabled
        batteryBinding.sliderBatteryHigh.value = cfg.batteryHighThreshold.coerceIn(50, 100).toFloat()
        batteryBinding.sliderBatteryHigh.isEnabled = cfg.batteryHighEnabled
        batteryBinding.tvHighValue.text = "≥ ${cfg.batteryHighThreshold}%"

        batteryBinding.switchBatteryLow.isChecked = cfg.batteryLowEnabled
        batteryBinding.sliderBatteryLow.value = cfg.batteryLowThreshold.coerceIn(5, 50).toFloat()
        batteryBinding.sliderBatteryLow.isEnabled = cfg.batteryLowEnabled
        batteryBinding.tvLowValue.text = "≤ ${cfg.batteryLowThreshold}%"

        // 通道设置页
        channelsBinding.etSim1Name.setText(cfg.sim1Name)
        channelsBinding.etSim2Name.setText(cfg.sim2Name)
        channelsBinding.etTitleTemplate.setText(cfg.titleTemplate)
        updateTitlePreview()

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
        return ForwardConfig(
            sim1Name = channelsBinding.etSim1Name.text?.toString().orEmpty(),
            sim2Name = channelsBinding.etSim2Name.text?.toString().orEmpty(),
            titleTemplate = channelsBinding.etTitleTemplate.text?.toString().orEmpty(),
            deviceName = batteryBinding.etDeviceName.text?.toString().orEmpty(),
            batteryEnabled = batteryBinding.switchBatteryMonitor.isChecked,
            batteryHighEnabled = batteryBinding.switchBatteryHigh.isChecked,
            batteryHighThreshold = batteryBinding.sliderBatteryHigh.value.toInt(),
            batteryLowEnabled = batteryBinding.switchBatteryLow.isChecked,
            batteryLowThreshold = batteryBinding.sliderBatteryLow.value.toInt(),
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
        // 概览页跳转快捷入口
        overviewBinding.cardBatteryOverview.setOnClickListener {
            binding.viewPager.setCurrentItem(1, true)
        }
        val jumpToChannels = View.OnClickListener {
            binding.viewPager.setCurrentItem(2, true)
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

        // 电量页交互（拖动滑块时临时禁用 ViewPager2 滑动防误触）
        val sliderTouchGuard = object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                binding.viewPager.isUserInputEnabled = false
            }

            override fun onStopTrackingTouch(slider: Slider) {
                binding.viewPager.isUserInputEnabled = true
            }
        }
        batteryBinding.sliderBatteryHigh.addOnSliderTouchListener(sliderTouchGuard)
        batteryBinding.sliderBatteryLow.addOnSliderTouchListener(sliderTouchGuard)

        batteryBinding.switchBatteryMonitor.setOnCheckedChangeListener { _, isChecked ->
            toggleCardSection(batteryBinding.cardBatterySettings, batteryBinding.layoutBatteryFields, isChecked)
        }
        batteryBinding.switchBatteryHigh.setOnCheckedChangeListener { _, isChecked ->
            batteryBinding.sliderBatteryHigh.isEnabled = isChecked
        }
        batteryBinding.switchBatteryLow.setOnCheckedChangeListener { _, isChecked ->
            batteryBinding.sliderBatteryLow.isEnabled = isChecked
        }
        batteryBinding.sliderBatteryHigh.addOnChangeListener { _, value, _ ->
            batteryBinding.tvHighValue.text = "≥ ${value.toInt()}%"
        }
        batteryBinding.sliderBatteryLow.addOnChangeListener { _, value, _ ->
            batteryBinding.tvLowValue.text = "≤ ${value.toInt()}%"
        }

        batteryBinding.btnBatterySave.setOnClickListener { saveAllAndSync("电量监测设置已保存") }
        batteryBinding.btnBatteryTest.setOnClickListener { sendBatteryTest() }

        // 通道页交互
        channelsBinding.etSim1Name.doAfterTextChanged { updateTitlePreview() }
        channelsBinding.etSim2Name.doAfterTextChanged { updateTitlePreview() }
        channelsBinding.etTitleTemplate.doAfterTextChanged { updateTitlePreview() }

        channelsBinding.switchGotify.setOnCheckedChangeListener { _, isChecked ->
            toggleCardSection(channelsBinding.cardGotify, channelsBinding.layoutGotifyFields, isChecked)
        }
        channelsBinding.switchNtfy.setOnCheckedChangeListener { _, isChecked ->
            toggleCardSection(channelsBinding.cardNtfy, channelsBinding.layoutNtfyFields, isChecked)
        }
        channelsBinding.switchFeishu.setOnCheckedChangeListener { _, isChecked ->
            toggleCardSection(channelsBinding.cardFeishu, channelsBinding.layoutFeishuFields, isChecked)
        }

        channelsBinding.btnSave.setOnClickListener { saveAllAndSync("通道配置已保存") }
        channelsBinding.btnTest.setOnClickListener { sendSmsTest() }
    }

    private fun saveAllAndSync(hint: String) {
        val oldCfg = ConfigManager.load(this)
        val newCfg = readConfigFromUi()
        ConfigManager.save(this, newCfg)

        // 若修改了阈值或重新开启规则，重置对应的防重标记
        val oldState = ConfigManager.loadBatteryState(this)
        val resetHigh = oldCfg.batteryHighThreshold != newCfg.batteryHighThreshold ||
            (!oldCfg.batteryHighEnabled && newCfg.batteryHighEnabled)
        val resetLow = oldCfg.batteryLowThreshold != newCfg.batteryLowThreshold ||
            (!oldCfg.batteryLowEnabled && newCfg.batteryLowEnabled)
        if (resetHigh || resetLow) {
            ConfigManager.saveBatteryState(
                this,
                BatteryNotifyState(
                    highNotified = if (resetHigh) false else oldState.highNotified,
                    lowNotified = if (resetLow) false else oldState.lowNotified
                )
            )
        }

        BatteryMonitor.syncSchedule(this)
        refreshOverview()
        lastSnapshot?.let { updateLiveBatteryUi(it) }
        showHint(hint)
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

    private fun sendBatteryTest() {
        val cfg = readConfigFromUi()
        ConfigManager.save(this, cfg)
        BatteryMonitor.syncSchedule(this)
        val channels = SmsForwarder.enabledChannels(cfg)
        if (channels.isEmpty()) {
            showHint("请先在「通道」页启用并填写至少一个推送通道")
            binding.viewPager.setCurrentItem(2, true)
            return
        }

        batteryBinding.btnBatteryTest.isEnabled = false
        batteryBinding.btnBatteryTest.text = "发送中..."
        val appCtx = applicationContext
        val snap = lastSnapshot ?: BatteryMonitor.readSnapshot(this)
        val device = cfg.deviceName.ifBlank { ConfigManager.defaultDeviceName() }
        val level = snap?.level ?: 0
        val status = snap?.statusText ?: "未知"
        val temp = String.format(Locale.US, "%.1f°C", snap?.temperatureC ?: 0f)
        val title = "[$device] 电量测试 ${level}%"
        val body = "当前电量：${level}%（$status）\n电池温度：$temp\n" +
            "已设规则：充电≥${cfg.batteryHighThreshold}% / 放电≤${cfg.batteryLowThreshold}%"

        testExecutor.execute {
            val results = channels.map { ch ->
                val r = SmsForwarder.sendToChannel(cfg, ch, title, body)
                "$ch: ${if (r.success) "成功" else "失败(${r.detail})"}"
            }
            val summary = results.joinToString(" | ")
            ConfigManager.appendLog(appCtx, "电量测试 [$title] -> $summary")
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                batteryBinding.btnBatteryTest.isEnabled = true
                batteryBinding.btnBatteryTest.text = "测试电量推送"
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

    private fun updateLiveBatteryUi(snap: BatterySnapshot) {
        lastSnapshot = snap
        val cfg = ConfigManager.load(this)
        val tempStr = String.format(Locale.US, "%.1f°C", snap.temperatureC)
        val ruleSummary = if (!cfg.batteryEnabled) {
            "监测未开启（点此配置）"
        } else {
            val parts = mutableListOf<String>()
            if (cfg.batteryHighEnabled) parts.add("充≥${cfg.batteryHighThreshold}%")
            if (cfg.batteryLowEnabled) parts.add("放≤${cfg.batteryLowThreshold}%")
            if (parts.isEmpty()) "未启用阈值" else "监测中 · ${parts.joinToString(" / ")}"
        }

        // 概览页速览卡
        overviewBinding.tvOverviewBatteryLevel.text = "${snap.level}%"
        overviewBinding.tvOverviewBatteryDesc.text = "${snap.statusText} · $tempStr\n$ruleSummary"
        overviewBinding.progressOverviewBattery.setProgressCompat(snap.level, true)

        // 电量页主面板
        batteryBinding.tvLiveBatteryPct.text = "${snap.level}%"
        batteryBinding.tvLiveBatteryMeta.text = "${snap.statusText} · 温度 $tempStr"
        batteryBinding.progressLiveBattery.setProgressCompat(snap.level, true)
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
                overviewBinding.tvSummaryDesc.text = "左滑或切换到「通道」页启用至少一个推送目标"
            }
            else -> {
                val extra = if (cfg.batteryEnabled) " · 电量监测已开启" else ""
                overviewBinding.tvSummaryTitle.text = "服务已就绪$extra"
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
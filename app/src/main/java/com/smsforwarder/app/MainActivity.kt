package com.smsforwarder.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.divider.MaterialDividerItemDecoration
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import com.smsforwarder.app.databinding.ActivityMainBinding
import com.smsforwarder.app.databinding.DialogTestSmsBinding
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val logAdapter = LogAdapter { raw -> showLogDetailDialog(raw) }
    private val testExecutor = Executors.newSingleThreadExecutor()
    private var activeDialog: AlertDialog? = null

    private val logPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (ConfigManager.isLogKey(key)) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) refreshLogs()
            }
        }
    }

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshOverview() }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val ver = runCatching {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName
        }.getOrNull().orEmpty()
        binding.tvVersionBadge.text = if (ver.isNotBlank()) "v$ver" else ""
        binding.tvVersionBadge.visibility = if (ver.isNotBlank()) View.VISIBLE else View.GONE

        setupTabs()
        setupLogsList()
        loadUiFromConfig()
        bindActions()
    }

    override fun onStart() {
        super.onStart()
        ConfigManager.registerPrefsListener(this, logPrefsListener)
    }

    override fun onResume() {
        super.onResume()
        refreshOverview()
        refreshLogs()
    }

    override fun onStop() {
        super.onStop()
        ConfigManager.unregisterPrefsListener(this, logPrefsListener)
    }

    override fun onDestroy() {
        super.onDestroy()
        activeDialog?.dismiss()
        activeDialog = null
        testExecutor.shutdownNow()
    }

    private fun setupTabs() {
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                val showOverview = tab.position == 0
                binding.pageOverview.root.visibility = if (showOverview) View.VISIBLE else View.GONE
                binding.pageChannels.root.visibility = if (showOverview) View.GONE else View.VISIBLE
                if (showOverview) {
                    refreshOverview()
                    refreshLogs()
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    private fun setupLogsList() {
        val divider = MaterialDividerItemDecoration(this, LinearLayoutManager.VERTICAL).apply {
            isLastItemDecorated = false
        }
        binding.pageOverview.rvLogs.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = logAdapter
            addItemDecoration(divider)
            itemAnimator = null
        }
    }

    private fun loadUiFromConfig() {
        val cfg = ConfigManager.load(this)
        val ch = binding.pageChannels

        ch.switchGotify.isChecked = cfg.gotifyEnabled
        ch.etGotifyUrl.setText(cfg.gotifyUrl)
        ch.etGotifyUrl.error = null
        ch.etGotifyToken.setText(cfg.gotifyToken)
        ch.layoutGotifyFields.visibility = if (cfg.gotifyEnabled) View.VISIBLE else View.GONE

        ch.etSim1Name.setText(cfg.sim1Name)
        ch.etSim2Name.setText(cfg.sim2Name)
        ch.etTitleTemplate.setText(cfg.titleTemplate)
        updateTitlePreview()

        val checkedFilterId = when (cfg.filterMode) {
            ConfigManager.FILTER_INCLUDE -> R.id.btn_filter_include
            ConfigManager.FILTER_EXCLUDE -> R.id.btn_filter_exclude
            else -> R.id.btn_filter_off
        }
        ch.toggleFilterMode.check(checkedFilterId)
        ch.etFilterKeywords.setText(cfg.filterKeywords)
        updateFilterUi(checkedFilterId, animate = false)
    }

    private fun readConfigFromUi(): ForwardConfig {
        val ch = binding.pageChannels
        val filterMode = when (ch.toggleFilterMode.checkedButtonId) {
            R.id.btn_filter_include -> ConfigManager.FILTER_INCLUDE
            R.id.btn_filter_exclude -> ConfigManager.FILTER_EXCLUDE
            else -> ConfigManager.FILTER_OFF
        }
        return ForwardConfig(
            sim1Name = ch.etSim1Name.text?.toString().orEmpty(),
            sim2Name = ch.etSim2Name.text?.toString().orEmpty(),
            titleTemplate = ch.etTitleTemplate.text?.toString().orEmpty(),
            filterMode = filterMode,
            filterKeywords = ch.etFilterKeywords.text?.toString().orEmpty(),
            gotifyEnabled = ch.switchGotify.isChecked,
            gotifyUrl = ch.etGotifyUrl.text?.toString().orEmpty(),
            gotifyToken = ch.etGotifyToken.text?.toString().orEmpty()
        )
    }

    private fun validateGotifyUrlIfEnabled(cfg: ForwardConfig): Boolean {
        val urlInput = binding.pageChannels.etGotifyUrl
        if (!cfg.gotifyEnabled) {
            urlInput.error = null
            return true
        }
        if (cfg.gotifyUrl.isNotBlank() && !SmsForwarder.isValidGotifyUrl(cfg.gotifyUrl)) {
            urlInput.error = "请输入有效的 http:// 或 https:// 服务器地址"
            urlInput.requestFocus()
            showHint("Gotify 服务器地址格式无效", Snackbar.LENGTH_LONG)
            return false
        }
        urlInput.error = null
        return true
    }

    private fun bindActions() {
        val ov = binding.pageOverview
        val ch = binding.pageChannels

        val jumpToSettings = View.OnClickListener { binding.tabLayout.getTabAt(1)?.select() }
        ov.chipGotify.setOnClickListener(jumpToSettings)
        ov.chipFilter.setOnClickListener(jumpToSettings)

        ov.chipSmsPerm.setOnClickListener {
            if (!hasSmsPermission()) smsPermissionLauncher.launch(Manifest.permission.RECEIVE_SMS)
            else showHint("短信接收权限已授权")
        }
        ov.chipBatteryOpt.setOnClickListener {
            if (!isIgnoringBatteryOpt()) openBatteryOptimizationSettings()
            else showHint("已加入系统电池优化白名单")
        }
        ov.btnGrantSms.setOnClickListener { smsPermissionLauncher.launch(Manifest.permission.RECEIVE_SMS) }
        ov.btnIgnoreBattery.setOnClickListener { openBatteryOptimizationSettings() }
        ov.btnClearLogs.setOnClickListener {
            ConfigManager.clearLogs(this)
            refreshLogs()
            showHint("日志已清空")
        }

        ch.switchGotify.setOnCheckedChangeListener { _, isChecked ->
            if (!isChecked) ch.etGotifyUrl.error = null
            toggleCardSection(ch.cardGotify, ch.layoutGotifyFields, isChecked)
        }
        ch.etGotifyUrl.doAfterTextChanged { ch.etGotifyUrl.error = null }
        ch.etSim1Name.doAfterTextChanged { updateTitlePreview() }
        ch.etSim2Name.doAfterTextChanged { updateTitlePreview() }
        ch.etTitleTemplate.doAfterTextChanged { updateTitlePreview() }

        ch.toggleFilterMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) updateFilterUi(checkedId, animate = true)
        }

        ch.btnSave.setOnClickListener {
            val cfg = readConfigFromUi()
            if (!validateGotifyUrlIfEnabled(cfg)) return@setOnClickListener
            ConfigManager.save(this, cfg)
            refreshOverview()
            showHint("配置已保存")
        }
        ch.btnTest.setOnClickListener { showTestDialog() }
    }

    private fun showTestDialog() {
        val cfg = readConfigFromUi()
        if (!validateGotifyUrlIfEnabled(cfg)) return
        ConfigManager.save(this, cfg)
        refreshOverview()

        if (!SmsForwarder.isGotifyReady(cfg)) {
            showHint("请先启用 Gotify 并填写服务器地址与 App Token")
            return
        }

        val dialogBinding = DialogTestSmsBinding.inflate(layoutInflater)
        val draft = ConfigManager.loadTestDraft(this)

        dialogBinding.btnTestSlot1.text = cfg.sim1Name.ifBlank { ConfigManager.DEFAULT_SIM1_NAME }
        dialogBinding.btnTestSlot2.text = cfg.sim2Name.ifBlank { ConfigManager.DEFAULT_SIM2_NAME }
        dialogBinding.toggleTestSlot.check(
            if (draft.slot == 1) R.id.btn_test_slot2 else R.id.btn_test_slot1
        )
        dialogBinding.etTestSender.setText(draft.sender)
        dialogBinding.etTestBody.setText(draft.body)

        val filterActive = cfg.filterMode != ConfigManager.FILTER_OFF && cfg.parsedKeywords.isNotEmpty()
        dialogBinding.cbTestFilter.visibility = if (filterActive) View.VISIBLE else View.GONE
        dialogBinding.cbTestFilter.isChecked = false

        fun updateDialogPreview() {
            val slot = if (dialogBinding.toggleTestSlot.checkedButtonId == R.id.btn_test_slot2) 1 else 0
            val sender = dialogBinding.etTestSender.text?.toString()?.trim()
                .orEmpty().ifBlank { ConfigManager.DEFAULT_TEST_SENDER }
            val title = SmsForwarder.formatTitle(cfg, slot, sender)
            dialogBinding.tvTestTitlePreview.text = "推送标题预览：$title"
        }

        updateDialogPreview()
        dialogBinding.toggleTestSlot.addOnButtonCheckedListener { _, _, isChecked ->
            if (isChecked) updateDialogPreview()
        }
        dialogBinding.etTestSender.doAfterTextChanged { updateDialogPreview() }

        activeDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("自定义 Gotify 测试")
            .setView(dialogBinding.root)
            .setNegativeButton("取消", null)
            .setPositiveButton("发送", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val slot = if (dialogBinding.toggleTestSlot.checkedButtonId == R.id.btn_test_slot2) 1 else 0
                val sender = dialogBinding.etTestSender.text?.toString()?.trim()
                    .orEmpty().ifBlank { ConfigManager.DEFAULT_TEST_SENDER }
                val body = dialogBinding.etTestBody.text?.toString()?.trim().orEmpty()
                if (body.isEmpty()) {
                    dialogBinding.etTestBody.error = "请输入测试内容"
                    return@setOnClickListener
                }
                val applyFilter = filterActive && dialogBinding.cbTestFilter.isChecked
                ConfigManager.saveTestDraft(this, TestDraft(slot, sender, body))
                dialog.dismiss()
                executeCustomTest(cfg, slot, sender, body, applyFilter)
            }
        }

        activeDialog = dialog
        dialog.show()
    }

    private fun executeCustomTest(
        cfg: ForwardConfig,
        slot: Int,
        sender: String,
        body: String,
        applyFilter: Boolean
    ) {
        val testTitle = SmsForwarder.formatTitle(cfg, slot, sender)
        if (applyFilter) {
            val filter = SmsForwarder.evaluateFilter(cfg, sender, body)
            if (!filter.allow) {
                ConfigManager.appendLog(
                    this,
                    "测试已过滤(${filter.reason}) [$testTitle]\n${SmsForwarder.previewOf(body)}"
                )
                refreshLogs()
                showHint("已被过滤规则拦截（${filter.reason}），未发起推送", Snackbar.LENGTH_LONG)
                return
            }
        }

        binding.pageChannels.btnTest.isEnabled = false
        binding.pageChannels.btnTest.text = "发送中..."
        val appCtx = applicationContext
        val activityRef = WeakReference(this)

        testExecutor.execute {
            val result = SmsForwarder.sendGotify(
                config = cfg,
                title = testTitle,
                body = body,
                connectTimeoutMs = SmsForwarder.WORKER_CONNECT_TIMEOUT_MS,
                readTimeoutMs = SmsForwarder.WORKER_READ_TIMEOUT_MS
            )
            val summary = if (result.success) {
                "Gotify 推送成功 (${result.elapsedMs}ms)"
            } else {
                "Gotify 失败(${result.detail}, ${result.elapsedMs}ms)"
            }
            ConfigManager.appendLog(
                appCtx,
                "测试 [$testTitle] -> $summary\n${SmsForwarder.previewOf(body)}",
                sync = true
            )
            activityRef.get()?.runOnUiThread {
                val act = activityRef.get() ?: return@runOnUiThread
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                act.binding.pageChannels.btnTest.isEnabled = true
                act.binding.pageChannels.btnTest.text = "发送测试"
                act.refreshLogs()
                act.showHint(summary, Snackbar.LENGTH_LONG)
            }
        }
    }

    private fun showLogDetailDialog(raw: String) {
        val closeBracket = raw.indexOf(']')
        val timePart = if (raw.startsWith("[") && closeBracket > 0) raw.substring(1, closeBracket) else ""
        val contentPart = if (timePart.isNotEmpty()) raw.substring(closeBracket + 1).trim() else raw

        activeDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (timePart.isNotEmpty()) "日志详情 · $timePart" else "日志详情")
            .setMessage(contentPart)
            .setNegativeButton("关闭", null)
            .setPositiveButton("复制内容") { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("SmsLog", contentPart))
                showHint("已复制日志内容")
            }
            .create()
        activeDialog = dialog
        dialog.show()
    }

    private fun updateFilterUi(checkedId: Int, animate: Boolean) {
        val ch = binding.pageChannels
        val showFields = checkedId != R.id.btn_filter_off
        ch.tvFilterHint.text = when (checkedId) {
            R.id.btn_filter_include -> "白名单：仅转发包含任一关键词的短信（留空则全部转发）"
            R.id.btn_filter_exclude -> "黑名单：包含任一关键词的短信将被拦截不转发"
            else -> ""
        }
        if (animate) {
            toggleCardSection(ch.cardFilter, ch.layoutFilterFields, showFields)
        } else {
            ch.layoutFilterFields.visibility = if (showFields) View.VISIBLE else View.GONE
        }
    }

    private fun updateTitlePreview() {
        val ch = binding.pageChannels
        val sim1 = ch.etSim1Name.text?.toString().orEmpty()
        val sim2 = ch.etSim2Name.text?.toString().orEmpty()
        val tpl = ch.etTitleTemplate.text?.toString().orEmpty()
        val p1 = SmsForwarder.formatTitle(sim1, sim2, tpl, 0, "10086")
        val p2 = SmsForwarder.formatTitle(sim1, sim2, tpl, 1, "10010")
        ch.tvTitlePreview.text = "预览：卡1 → $p1\n   卡2 → $p2"
    }

    private fun toggleCardSection(card: ViewGroup, section: View, expand: Boolean) {
        val transition = AutoTransition().apply { duration = 140L }
        TransitionManager.beginDelayedTransition(card, transition)
        section.visibility = if (expand) View.VISIBLE else View.GONE
    }

    private fun hasSmsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isIgnoringBatteryOpt(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        return pm != null && pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun openBatteryOptimizationSettings() {
        startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
        )
    }

    private fun refreshOverview() {
        val ov = binding.pageOverview
        val hasSms = hasSmsPermission()
        val ignoring = isIgnoringBatteryOpt()

        val needAction = !hasSms || !ignoring
        ov.cardActionRequired.visibility = if (needAction) View.VISIBLE else View.GONE
        ov.rowGrantSms.visibility = if (hasSms) View.GONE else View.VISIBLE
        ov.rowIgnoreBattery.visibility = if (ignoring) View.GONE else View.VISIBLE
        ov.dividerActionRows.visibility = if (!hasSms && !ignoring) View.VISIBLE else View.GONE

        ov.chipSmsPerm.text = if (hasSms) "短信 ✓" else "短信 未授"
        ov.chipSmsPerm.alpha = if (hasSms) 1.0f else 0.7f
        ov.chipBatteryOpt.text = if (ignoring) "白名单 ✓" else "白名单 未加"
        ov.chipBatteryOpt.alpha = if (ignoring) 1.0f else 0.7f

        val cfg = ConfigManager.load(this)
        val gotifyReady = SmsForwarder.isGotifyReady(cfg)
        val urlInvalid = cfg.gotifyEnabled && cfg.gotifyUrl.isNotBlank() && !SmsForwarder.isValidGotifyUrl(cfg.gotifyUrl)

        ov.chipGotify.text = when {
            gotifyReady -> "Gotify ✓"
            urlInvalid -> "Gotify 地址错"
            else -> "Gotify 未启"
        }
        ov.chipGotify.alpha = if (gotifyReady) 1.0f else 0.65f

        val keywordCount = cfg.parsedKeywords.size
        ov.chipFilter.text = when {
            keywordCount == 0 || cfg.filterMode == ConfigManager.FILTER_OFF -> "过滤 关"
            cfg.filterMode == ConfigManager.FILTER_INCLUDE -> "白名单 ${keywordCount}词"
            else -> "黑名单 ${keywordCount}词"
        }
        ov.chipFilter.alpha =
            if (keywordCount > 0 && cfg.filterMode != ConfigManager.FILTER_OFF) 1.0f else 0.7f

        val ready = hasSms && gotifyReady
        val bgColor = MaterialColors.getColor(
            binding.root,
            if (ready) com.google.android.material.R.attr.colorPrimaryContainer
            else com.google.android.material.R.attr.colorErrorContainer
        )
        val fgColor = MaterialColors.getColor(
            binding.root,
            if (ready) com.google.android.material.R.attr.colorOnPrimaryContainer
            else com.google.android.material.R.attr.colorOnErrorContainer
        )
        ov.cardSummary.setCardBackgroundColor(bgColor)
        ov.tvSummaryTitle.setTextColor(fgColor)
        ov.tvSummaryDesc.setTextColor(fgColor)

        when {
            !hasSms -> {
                ov.tvSummaryTitle.text = "待授予短信权限"
                ov.tvSummaryDesc.text = "点击下方「去授权」后即可监听并转发短信"
            }
            urlInvalid -> {
                ov.tvSummaryTitle.text = "Gotify 地址格式无效"
                ov.tvSummaryDesc.text = "切换到「转发设置」修正服务器 URL"
            }
            !gotifyReady -> {
                ov.tvSummaryTitle.text = "尚未配置 Gotify"
                ov.tvSummaryDesc.text = "切换到「转发设置」填写地址与 Token"
            }
            else -> {
                ov.tvSummaryTitle.text = "转发服务已就绪"
                ov.tvSummaryDesc.text = "事件驱动零常驻 · 静默低耗电运行中"
            }
        }
    }

    private fun refreshLogs() {
        val ov = binding.pageOverview
        val logs = ConfigManager.getLogList(this)
        val isEmpty = logs.isEmpty()
        ov.tvLogCount.text = "${logs.size}/${ConfigManager.MAX_LOGS}"
        ov.btnClearLogs.visibility = if (isEmpty) View.GONE else View.VISIBLE
        ov.tvLogsEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        ov.rvLogs.visibility = if (isEmpty) View.GONE else View.VISIBLE
        logAdapter.submitList(logs)
    }

    private fun showHint(message: String, duration: Int = Snackbar.LENGTH_SHORT) {
        Snackbar.make(binding.rootLayout, message, duration).show()
    }
}

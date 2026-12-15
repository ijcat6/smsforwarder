package com.smsforwarder.app

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.os.PowerManager
import android.provider.Settings
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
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
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.divider.MaterialDividerItemDecoration
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayoutMediator
import com.smsforwarder.app.databinding.ActivityMainBinding
import com.smsforwarder.app.databinding.DialogImportConfigBinding
import com.smsforwarder.app.databinding.DialogTestSmsBinding
import com.smsforwarder.app.databinding.PageChannelsBinding
import com.smsforwarder.app.databinding.PageOverviewBinding
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var overviewBinding: PageOverviewBinding
    private lateinit var channelsBinding: PageChannelsBinding

    private val logAdapter = LogAdapter { raw -> showLogDetailDialog(raw) }
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var activeDialog: AlertDialog? = null

    // 仅在前台可见时监听日志变更，实现收短信即时刷新；退到后台自动注销
    private val logPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (ConfigManager.isLogKey(key)) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    refreshLogs()
                }
            }
        }
    }

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshOverview() }

    private val exportFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val payload = ConfigManager.exportToJson(ConfigManager.load(this))
            writeConfigToFile(uri, payload)
        }
    }

    private val importFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            readConfigFromFile(uri)
        }
    }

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

        overviewBinding = PageOverviewBinding.inflate(layoutInflater)
        channelsBinding = PageChannelsBinding.inflate(layoutInflater)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val ver = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull().orEmpty()
        binding.tvVersionBadge.text = if (ver.isNotBlank()) "v$ver" else ""
        binding.tvVersionBadge.visibility = if (ver.isNotBlank()) View.VISIBLE else View.GONE

        setupPagerAndTabs()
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
        ioExecutor.shutdownNow()
    }

    private fun setupPagerAndTabs() {
        val pages = listOf(overviewBinding.root, channelsBinding.root)
        binding.viewPager.adapter = PagesAdapter(pages)
        binding.viewPager.offscreenPageLimit = 1

        val tabTitles = arrayOf("运行概览", "转发设置")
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

        channelsBinding.switchGotify.isChecked = cfg.gotifyEnabled
        channelsBinding.etGotifyUrl.setText(cfg.gotifyUrl)
        channelsBinding.etGotifyUrl.error = null
        channelsBinding.etGotifyToken.setText(cfg.gotifyToken)
        channelsBinding.layoutGotifyFields.visibility = if (cfg.gotifyEnabled) View.VISIBLE else View.GONE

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
            gotifyToken = channelsBinding.etGotifyToken.text?.toString().orEmpty()
        )
    }

    private fun validateGotifyUrlIfEnabled(cfg: ForwardConfig): Boolean {
        if (!cfg.gotifyEnabled) {
            channelsBinding.etGotifyUrl.error = null
            return true
        }
        if (cfg.gotifyUrl.isNotBlank() && !SmsForwarder.isValidGotifyUrl(cfg.gotifyUrl)) {
            channelsBinding.etGotifyUrl.error = "请输入有效的 http:// 或 https:// 服务器地址"
            channelsBinding.etGotifyUrl.requestFocus()
            showHint("Gotify 服务器地址格式无效，请检查协议头与拼写", Snackbar.LENGTH_LONG)
            return false
        }
        channelsBinding.etGotifyUrl.error = null
        return true
    }

    private fun bindActions() {
        val jumpToSettings = View.OnClickListener {
            binding.viewPager.setCurrentItem(1, true)
        }
        overviewBinding.chipGotify.setOnClickListener(jumpToSettings)
        overviewBinding.chipFilter.setOnClickListener(jumpToSettings)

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

        channelsBinding.switchGotify.setOnCheckedChangeListener { _, isChecked ->
            if (!isChecked) channelsBinding.etGotifyUrl.error = null
            toggleCardSection(channelsBinding.cardGotify, channelsBinding.layoutGotifyFields, isChecked)
        }

        channelsBinding.etGotifyUrl.doAfterTextChanged { channelsBinding.etGotifyUrl.error = null }
        channelsBinding.etSim1Name.doAfterTextChanged { updateTitlePreview() }
        channelsBinding.etSim2Name.doAfterTextChanged { updateTitlePreview() }
        channelsBinding.etTitleTemplate.doAfterTextChanged { updateTitlePreview() }

        channelsBinding.toggleFilterMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            updateFilterUi(checkedId, animate = true)
        }

        channelsBinding.btnExportFile.setOnClickListener { startExportToFile() }
        channelsBinding.btnExportClipboard.setOnClickListener { exportToClipboard() }
        channelsBinding.btnImportFile.setOnClickListener { importFileLauncher.launch(arrayOf("*/*")) }
        channelsBinding.btnImportClipboard.setOnClickListener { showClipboardImportDialog() }

        channelsBinding.btnSave.setOnClickListener {
            val cfg = readConfigFromUi()
            if (!validateGotifyUrlIfEnabled(cfg)) return@setOnClickListener
            ConfigManager.save(this, cfg)
            refreshOverview()
            showHint("配置已保存")
        }
        channelsBinding.btnTest.setOnClickListener { showTestDialog() }
    }

    private fun showLogDetailDialog(raw: String) {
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

        activeDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (timePart.isNotEmpty()) "日志详情 · $timePart" else "日志详情")
            .setMessage(contentPart)
            .setNegativeButton("关闭", null)
            .setPositiveButton("复制内容") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("SmsLog", contentPart))
                showHint("已复制日志内容")
            }
            .create()
        activeDialog = dialog
        dialog.show()
    }

    private fun startExportToFile() {
        val cfg = readConfigFromUi()
        ConfigManager.save(this, cfg)
        refreshOverview()
        exportFileLauncher.launch("sms_forwarder_${LocalDate.now()}.json")
    }

    private fun exportToClipboard() {
        val cfg = readConfigFromUi()
        ConfigManager.save(this, cfg)
        refreshOverview()

        val json = ConfigManager.exportToJson(cfg)
        val cm = getSystemService(ClipboardManager::class.java)
        if (cm == null) {
            showHint("无法访问系统剪贴板")
            return
        }
        val clip = ClipData.newPlainText("SmsForwarderConfig", json)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
        showHint("配置已复制到剪贴板（含 Token，请注意安全）", Snackbar.LENGTH_LONG)
    }

    private fun showClipboardImportDialog() {
        val dialogBinding = DialogImportConfigBinding.inflate(layoutInflater)
        val cm = getSystemService(ClipboardManager::class.java)
        val clipText = cm?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(this)
            ?.toString()
            .orEmpty()
            .trim()
        if (clipText.isNotEmpty() && clipText.length <= MAX_IMPORT_BYTES) {
            dialogBinding.etImportJson.setText(clipText)
        }

        activeDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("从剪贴板导入配置")
            .setView(dialogBinding.root)
            .setNegativeButton("取消", null)
            .setPositiveButton("覆盖导入", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = dialogBinding.etImportJson.text?.toString().orEmpty()
                val result = ConfigManager.importFromJson(raw)
                result.onSuccess { cfg ->
                    applyImportedConfig(cfg, "剪贴板")
                    dialog.dismiss()
                }.onFailure { err ->
                    dialogBinding.etImportJson.error = err.message ?: "配置格式错误"
                }
            }
        }

        activeDialog = dialog
        dialog.show()
    }

    private fun writeConfigToFile(uri: Uri, payload: String) {
        val appCtx = applicationContext
        val activityRef = WeakReference(this)
        ioExecutor.execute {
            val err = runCatching {
                val out = appCtx.contentResolver.openOutputStream(uri, "wt")
                    ?: throw IllegalStateException("无法打开目标文件")
                out.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
            }.exceptionOrNull()

            activityRef.get()?.runOnUiThread {
                val act = activityRef.get() ?: return@runOnUiThread
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                if (err == null) {
                    act.showHint("配置已导出到文件")
                } else {
                    act.showHint("导出失败：${err.message ?: err.javaClass.simpleName}", Snackbar.LENGTH_LONG)
                }
            }
        }
    }

    private fun readConfigFromFile(uri: Uri) {
        val appCtx = applicationContext
        val activityRef = WeakReference(this)
        ioExecutor.execute {
            val parseResult = runCatching {
                val input = appCtx.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("无法读取所选文件")
                val raw = input.use { stream ->
                    val buffer = ByteArray(4096)
                    val out = ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val count = stream.read(buffer)
                        if (count <= 0) break
                        total += count
                        if (total > MAX_IMPORT_BYTES) {
                            throw IllegalArgumentException("文件超过 64 KB，不是有效的配置文件")
                        }
                        out.write(buffer, 0, count)
                    }
                    out.toString(StandardCharsets.UTF_8.name())
                }
                ConfigManager.importFromJson(raw).getOrThrow()
            }

            activityRef.get()?.runOnUiThread {
                val act = activityRef.get() ?: return@runOnUiThread
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                parseResult.onSuccess { cfg ->
                    act.applyImportedConfig(cfg, "文件")
                }.onFailure { err ->
                    act.showHint("导入失败：${err.message ?: err.javaClass.simpleName}", Snackbar.LENGTH_LONG)
                }
            }
        }
    }

    private fun applyImportedConfig(cfg: ForwardConfig, source: String) {
        ConfigManager.save(this, cfg)
        ConfigManager.appendLog(this, "导入配置($source) -> 已恢复全部参数")
        loadUiFromConfig()
        refreshOverview()
        refreshLogs()
        showHint("已从${source}恢复配置", Snackbar.LENGTH_LONG)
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

    private fun showTestDialog() {
        val cfg = readConfigFromUi()
        if (!validateGotifyUrlIfEnabled(cfg)) return
        ConfigManager.save(this, cfg)
        refreshOverview()

        if (!SmsForwarder.isGotifyReady(cfg)) {
            showHint("请先启用 Gotify 并填写有效的服务器地址与 App Token")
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

        channelsBinding.btnTest.isEnabled = false
        channelsBinding.btnTest.text = "发送中..."
        val appCtx = applicationContext
        val activityRef = WeakReference(this)

        ioExecutor.execute {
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
                act.channelsBinding.btnTest.isEnabled = true
                act.channelsBinding.btnTest.text = "发送测试"
                act.refreshOverview()
                act.refreshLogs()
                act.showHint(summary, Snackbar.LENGTH_LONG)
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

    private fun applyStatusPill(view: TextView, text: String, bgRes: Int, fgRes: Int) {
        view.text = text
        view.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, bgRes))
        view.setTextColor(ContextCompat.getColor(this, fgRes))
    }

    private fun refreshOverview() {
        val hasSms = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
        overviewBinding.tvSmsStatus.text = if (hasSms) "收到短信自动唤醒转发" else "未授权，无法监听新短信"
        overviewBinding.btnGrantSms.visibility = if (hasSms) View.GONE else View.VISIBLE
        overviewBinding.tvSmsBadge.visibility = if (hasSms) View.VISIBLE else View.GONE
        if (hasSms) {
            applyStatusPill(overviewBinding.tvSmsBadge, "已授权", R.color.status_ok_bg, R.color.status_ok_fg)
        }

        val pm = getSystemService(PowerManager::class.java)
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        overviewBinding.tvBatteryStatus.text =
            if (ignoring) "休眠唤醒后可正常联网推送" else "未加入，息屏深度休眠时可能延迟发送"
        overviewBinding.btnIgnoreBattery.visibility = if (ignoring) View.GONE else View.VISIBLE
        overviewBinding.tvBatteryBadge.visibility = if (ignoring) View.VISIBLE else View.GONE
        if (ignoring) {
            applyStatusPill(overviewBinding.tvBatteryBadge, "已加入", R.color.status_ok_bg, R.color.status_ok_fg)
        }

        if (hasSms && ignoring) {
            applyStatusPill(overviewBinding.tvEnvBadge, "全部就绪", R.color.status_ok_bg, R.color.status_ok_fg)
        } else {
            applyStatusPill(overviewBinding.tvEnvBadge, "待处理", R.color.status_warn_bg, R.color.status_warn_fg)
        }

        val cfg = ConfigManager.load(this)
        val gotifyReady = SmsForwarder.isGotifyReady(cfg)
        val urlInvalid = cfg.gotifyEnabled && cfg.gotifyUrl.isNotBlank() && !SmsForwarder.isValidGotifyUrl(cfg.gotifyUrl)

        overviewBinding.chipGotify.text = when {
            gotifyReady -> "Gotify · 已启用"
            urlInvalid -> "Gotify · 地址无效"
            else -> "Gotify · 未启用"
        }
        overviewBinding.chipGotify.alpha = if (gotifyReady) 1.0f else 0.6f

        val keywordCount = cfg.parsedKeywords.size
        val filterChipText = when {
            keywordCount == 0 || cfg.filterMode == ConfigManager.FILTER_OFF -> "过滤 · 关闭"
            cfg.filterMode == ConfigManager.FILTER_INCLUDE -> "白名单 · ${keywordCount}词"
            else -> "黑名单 · ${keywordCount}词"
        }
        overviewBinding.chipFilter.text = filterChipText
        overviewBinding.chipFilter.alpha =
            if (keywordCount > 0 && cfg.filterMode != ConfigManager.FILTER_OFF) 1.0f else 0.7f

        val ready = hasSms && gotifyReady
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
        val iconBgAttr = if (ready) {
            com.google.android.material.R.attr.colorPrimary
        } else {
            com.google.android.material.R.attr.colorError
        }
        val iconFgAttr = if (ready) {
            com.google.android.material.R.attr.colorOnPrimary
        } else {
            com.google.android.material.R.attr.colorOnError
        }

        val bgColor = MaterialColors.getColor(binding.root, bgAttr)
        val fgColor = MaterialColors.getColor(binding.root, fgAttr)
        val iconBgColor = MaterialColors.getColor(binding.root, iconBgAttr)
        val iconFgColor = MaterialColors.getColor(binding.root, iconFgAttr)

        overviewBinding.cardSummary.setCardBackgroundColor(bgColor)
        overviewBinding.tvSummaryTitle.setTextColor(fgColor)
        overviewBinding.tvSummaryDesc.setTextColor(fgColor)
        overviewBinding.ivSummaryIcon.setImageResource(
            if (ready) R.drawable.ic_check_circle else R.drawable.ic_warning_circle
        )
        overviewBinding.ivSummaryIcon.backgroundTintList = ColorStateList.valueOf(iconBgColor)
        overviewBinding.ivSummaryIcon.imageTintList = ColorStateList.valueOf(iconFgColor)

        when {
            !hasSms -> {
                overviewBinding.tvSummaryTitle.text = "待授予短信权限"
                overviewBinding.tvSummaryDesc.text = "请先在下方授予「短信接收权限」以启用监听"
            }
            urlInvalid -> {
                overviewBinding.tvSummaryTitle.text = "Gotify 地址格式无效"
                overviewBinding.tvSummaryDesc.text = "请切换到「转发设置」修正 http:// 或 https:// 服务器地址"
            }
            !gotifyReady -> {
                overviewBinding.tvSummaryTitle.text = "尚未配置 Gotify"
                overviewBinding.tvSummaryDesc.text = "左滑或切换到「转发设置」启用并填写服务器信息"
            }
            else -> {
                overviewBinding.tvSummaryTitle.text = "转发服务已就绪"
                overviewBinding.tvSummaryDesc.text = "静默待机零常驻，收到短信后通过 Gotify 极速推送"
            }
        }
    }

    private fun refreshLogs() {
        val logs = ConfigManager.getLogList(this)
        val isEmpty = logs.isEmpty()
        overviewBinding.tvLogCount.text = "${logs.size}/20"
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

    companion object {
        private const val MAX_IMPORT_BYTES = 64 * 1024
    }
}
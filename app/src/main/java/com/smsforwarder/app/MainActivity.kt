package com.smsforwarder.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.smsforwarder.app.databinding.ActivityMainBinding
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val testExecutor = Executors.newSingleThreadExecutor()

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 适配 Android 15 Edge-to-Edge 状态栏与导航栏内边距
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        loadUiFromConfig()
        bindActions()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        binding.tvLogs.text = ConfigManager.getLogs(this)
    }

    private fun loadUiFromConfig() {
        val cfg = ConfigManager.load(this)
        binding.switchGotify.isChecked = cfg.gotifyEnabled
        binding.etGotifyUrl.setText(cfg.gotifyUrl)
        binding.etGotifyToken.setText(cfg.gotifyToken)

        binding.switchNtfy.isChecked = cfg.ntfyEnabled
        binding.etNtfyUrl.setText(cfg.ntfyUrl)
        binding.etNtfyToken.setText(cfg.ntfyToken)

        binding.switchFeishu.isChecked = cfg.feishuEnabled
        binding.etFeishuUrl.setText(cfg.feishuUrl)
        binding.etFeishuSecret.setText(cfg.feishuSecret)
    }

    private fun readConfigFromUi(): ForwardConfig {
        return ForwardConfig(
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
            ConfigManager.save(this, readConfigFromUi())
            Toast.makeText(this, "配置已保存", Toast.LENGTH_SHORT).show()
        }

        binding.btnTest.setOnClickListener {
            val cfg = readConfigFromUi()
            ConfigManager.save(this, cfg)
            val channels = SmsForwarder.enabledChannels(cfg)
            if (channels.isEmpty()) {
                Toast.makeText(this, "请先启用并填写至少一个通道", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            binding.btnTest.isEnabled = false
            testExecutor.execute {
                val results = channels.map { ch ->
                    val r = SmsForwarder.sendToChannel(cfg, ch, "短信转发测试", "通道连通性测试正常。")
                    "$ch: ${if (r.success) "成功" else "失败(${r.detail})"}"
                }
                val summary = results.joinToString(" | ")
                ConfigManager.appendLog(this, "手动测试 -> $summary")
                runOnUiThread {
                    binding.btnTest.isEnabled = true
                    binding.tvLogs.text = ConfigManager.getLogs(this)
                    Toast.makeText(this, summary, Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.btnClearLogs.setOnClickListener {
            ConfigManager.clearLogs(this)
            binding.tvLogs.text = ConfigManager.getLogs(this)
        }
    }

    private fun refreshStatus() {
        val hasSms = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
        binding.tvSmsStatus.text = if (hasSms) "短信接收权限：已授权 ✓" else "短信接收权限：未授权"
        binding.btnGrantSms.isEnabled = !hasSms

        val pm = getSystemService(PowerManager::class.java)
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        binding.tvBatteryStatus.text =
            if (ignoring) "电池优化白名单：已加入 ✓" else "电池优化白名单：未加入（建议开启）"
        binding.btnIgnoreBattery.isEnabled = !ignoring
    }
}
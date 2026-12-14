package com.smsforwarder.app

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.smsforwarder.app.databinding.ItemLogBinding

class LogAdapter(
    private val onItemClick: (String) -> Unit
) : ListAdapter<String, LogAdapter.LogViewHolder>(DiffCallback) {

    class LogViewHolder(val binding: ItemLogBinding) : RecyclerView.ViewHolder(binding.root)

    private data class BadgeStyle(val label: String, val bgRes: Int, val fgRes: Int)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LogViewHolder {
        val binding = ItemLogBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return LogViewHolder(binding)
    }

    override fun onBindViewHolder(holder: LogViewHolder, position: Int) {
        val raw = getItem(position)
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

        val lines = contentPart.split("\n", limit = 2)
        val header = lines[0]
        val preview = lines.getOrNull(1).orEmpty()
        val badge = resolveBadge(header)
        val ctx = holder.binding.root.context

        with(holder.binding) {
            tvLogBadge.text = badge.label
            tvLogBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, badge.bgRes))
            tvLogBadge.setTextColor(ContextCompat.getColor(ctx, badge.fgRes))

            tvLogTime.text = timePart
            tvLogTime.visibility = if (timePart.isNotEmpty()) View.VISIBLE else View.GONE

            tvLogHeader.text = header

            tvLogPreview.text = preview
            tvLogPreview.visibility = if (preview.isNotBlank()) View.VISIBLE else View.GONE

            root.setOnClickListener { onItemClick(raw) }
        }
    }

    private fun resolveBadge(header: String): BadgeStyle = when {
        header.startsWith("测试已过滤") || header.startsWith("已过滤") ->
            BadgeStyle("已过滤", R.color.status_muted_bg, R.color.status_muted_fg)
        header.startsWith("测试") && header.contains("成功") ->
            BadgeStyle("测试成功", R.color.status_info_bg, R.color.status_info_fg)
        header.startsWith("测试") ->
            BadgeStyle("测试失败", R.color.status_err_bg, R.color.status_err_fg)
        header.startsWith("导入配置") ->
            BadgeStyle("配置恢复", R.color.status_info_bg, R.color.status_info_fg)
        header.startsWith("补发成功") || header.endsWith("-> OK") ->
            BadgeStyle("已转发", R.color.status_ok_bg, R.color.status_ok_fg)
        header.contains("可能已送达") ->
            BadgeStyle("可能送达", R.color.status_warn_bg, R.color.status_warn_fg)
        header.startsWith("补发重试") || header.contains("离线") || header.contains("重试中") || header.contains("转后台补发") ->
            BadgeStyle("待补发", R.color.status_warn_bg, R.color.status_warn_fg)
        header.contains("失败") || header.contains("异常") ->
            BadgeStyle("失败", R.color.status_err_bg, R.color.status_err_fg)
        else ->
            BadgeStyle("记录", R.color.status_muted_bg, R.color.status_muted_fg)
    }

    private object DiffCallback : DiffUtil.ItemCallback<String>() {
        override fun areItemsTheSame(oldItem: String, newItem: String): Boolean = oldItem == newItem
        override fun areContentsTheSame(oldItem: String, newItem: String): Boolean = oldItem == newItem
    }
}
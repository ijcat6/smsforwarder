package com.smsforwarder.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.smsforwarder.app.databinding.ItemLogBinding

class LogAdapter : ListAdapter<String, LogAdapter.LogViewHolder>(DiffCallback) {

    class LogViewHolder(val binding: ItemLogBinding) : RecyclerView.ViewHolder(binding.root)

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
        with(holder.binding) {
            tvLogTime.text = timePart
            tvLogTime.visibility = if (timePart.isNotEmpty()) View.VISIBLE else View.GONE

            tvLogHeader.text = lines[0]

            val preview = lines.getOrNull(1).orEmpty()
            tvLogPreview.text = preview
            tvLogPreview.visibility = if (preview.isNotBlank()) View.VISIBLE else View.GONE
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<String>() {
        override fun areItemsTheSame(oldItem: String, newItem: String): Boolean = oldItem == newItem
        override fun areContentsTheSame(oldItem: String, newItem: String): Boolean = oldItem == newItem
    }
}
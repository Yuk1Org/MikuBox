package com.miku.ray.ui.logcat

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.AppConfig
import com.miku.ray.databinding.ItemRecyclerLogcatBinding
import com.miku.ray.util.LogEntry
import com.miku.ray.util.LogUtil

class LogcatRecyclerAdapter(
    private val viewModel: LogcatViewModel,
    private val onLongClick: ((String) -> Boolean)? = null
) : RecyclerView.Adapter<LogcatRecyclerAdapter.MainViewHolder>() {

    override fun getItemCount() = viewModel.getAll().size

    override fun onBindViewHolder(holder: MainViewHolder, position: Int) {
        try {
            val logs = viewModel.getAll()
            val raw = logs[position]

            if (raw.isEmpty()) {
                holder.itemSubSettingBinding.logTag.text = ""
                holder.itemSubSettingBinding.logContent.text = ""
            } else {
                val entry = LogEntry.parse(raw)
                val tagLabel = if (entry.tag.isNotEmpty()) {
                    "${levelLabel(entry.level)} ${entry.tag}  ${entry.timestamp}".trim()
                } else {
                    entry.timestamp
                }
                holder.itemSubSettingBinding.logTag.text = tagLabel
                holder.itemSubSettingBinding.logTag.setTextColor(
                    colorForLevel(holder.itemView.context, entry.level)
                )
                holder.itemSubSettingBinding.logContent.text = entry.message.ifEmpty { entry.raw }
            }

            holder.itemView.setOnLongClickListener {
                onLongClick?.invoke(raw) ?: false
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Error binding log view data", e)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MainViewHolder {
        return MainViewHolder(
            ItemRecyclerLogcatBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
        )
    }

    class MainViewHolder(val itemSubSettingBinding: ItemRecyclerLogcatBinding) : RecyclerView.ViewHolder(itemSubSettingBinding.root)

    companion object {
        private fun levelLabel(level: Char): String = when (level) {
            'V' -> "(verbose)"
            'D' -> "(debug)"
            'I' -> "(info)"
            'W' -> "(warn)"
            'E' -> "(error)"
            'F' -> "(fatal)"
            else -> "(log)"
        }

        private fun colorForLevel(context: Context, level: Char): Int {
            val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            return if (night) {
                when (level) {
                    'E', 'F' -> Color.parseColor("#FFB4AB")
                    'W' -> Color.parseColor("#FFCC80")
                    'I' -> Color.parseColor("#A5D6A7")
                    'D' -> Color.parseColor("#90CAF9")
                    'V' -> Color.parseColor("#E0E0E0")
                    else -> Color.parseColor("#E0E0E0")
                }
            } else {
                when (level) {
                    'E', 'F' -> Color.parseColor("#8C1D18")
                    'W' -> Color.parseColor("#7A4100")
                    'I' -> Color.parseColor("#0D652D")
                    'D' -> Color.parseColor("#0842A0")
                    'V' -> Color.parseColor("#3C4043")
                    else -> Color.parseColor("#3C4043")
                }
            }
        }
    }
}

package com.touchloop.macro.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.touchloop.macro.R
import com.touchloop.macro.model.MacroRecording
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MacroAdapter(
    private val onLoad: (MacroRecording) -> Unit,
    private val onRename: (MacroRecording) -> Unit,
    private val onDelete: (MacroRecording) -> Unit
) : RecyclerView.Adapter<MacroAdapter.MacroViewHolder>() {

    private val items = mutableListOf<MacroRecording>()
    private var activeMacroId: String? = null
    private val dateFormatter = SimpleDateFormat("MMM dd, HH:mm", Locale.US)

    fun submitList(macros: List<MacroRecording>, currentActiveId: String?) {
        items.clear()
        items.addAll(macros)
        activeMacroId = currentActiveId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MacroViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_macro, parent, false)
        return MacroViewHolder(view)
    }

    override fun onBindViewHolder(holder: MacroViewHolder, position: Int) {
        holder.bind(items[position], items[position].id == activeMacroId)
    }

    override fun getItemCount(): Int = items.size

    inner class MacroViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvName: TextView = itemView.findViewById(R.id.tvMacroTitle)
        private val tvMeta: TextView = itemView.findViewById(R.id.tvMacroMeta)
        private val btnLoad: Button = itemView.findViewById(R.id.btnItemLoad)
        private val btnRename: Button = itemView.findViewById(R.id.btnItemRename)
        private val btnDelete: Button = itemView.findViewById(R.id.btnItemDelete)

        fun bind(macro: MacroRecording, isActive: Boolean) {
            tvName.text = if (isActive) "${macro.name} (Loaded)" else macro.name
            val durationText = formatDuration(macro.totalDurationMs)
            val dateText = dateFormatter.format(Date(macro.updatedAtMs))
            tvMeta.text = String.format(
                Locale.US,
                "%d actions · %s · %dx%d · %s",
                macro.actionCount,
                durationText,
                macro.screenWidthPx,
                macro.screenHeightPx,
                dateText
            )

            btnLoad.setOnClickListener { onLoad(macro) }
            btnRename.setOnClickListener { onRename(macro) }
            btnDelete.setOnClickListener { onDelete(macro) }
        }

        private fun formatDuration(ms: Long): String {
            val totalSeconds = ms / 1000
            val mins = totalSeconds / 60
            val secs = totalSeconds % 60
            val tenths = (ms % 1000) / 100
            return String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths)
        }
    }
}

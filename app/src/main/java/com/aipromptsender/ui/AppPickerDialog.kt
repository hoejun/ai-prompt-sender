package com.aipromptsender.ui

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aipromptsender.databinding.DialogAppPickerBinding
import com.aipromptsender.databinding.ItemInstalledAppBinding

object AppPickerDialog {

    data class InstalledApp(
        val label: String,
        val packageName: String,
        val icon: Drawable
    )

    fun show(
        context: Context,
        title: String = "연결할 앱 선택",
        onSelected: (label: String, packageName: String) -> Unit
    ) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { info ->
                InstalledApp(
                    label = info.loadLabel(pm).toString(),
                    packageName = info.activityInfo.packageName,
                    icon = info.loadIcon(pm)
                )
            }
            .sortedBy { it.label.lowercase() }

        val binding = DialogAppPickerBinding.inflate(LayoutInflater.from(context))
        var dialogRef: AlertDialog? = null

        val adapter = InstalledAppAdapter(apps) { picked ->
            dialogRef?.dismiss()
            onSelected(picked.label, picked.packageName)
        }

        binding.rvInstalledApps.layoutManager = LinearLayoutManager(context)
        binding.rvInstalledApps.adapter = adapter

        binding.etSearchApp.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim()?.lowercase().orEmpty()
                val filtered = if (query.isEmpty()) {
                    apps
                } else {
                    apps.filter {
                        it.label.lowercase().contains(query) ||
                            it.packageName.lowercase().contains(query)
                    }
                }
                adapter.update(filtered)
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        dialogRef = AlertDialog.Builder(context)
            .setTitle(title)
            .setView(binding.root)
            .setNegativeButton("취소", null)
            .create()
        dialogRef.show()
    }

    private class InstalledAppAdapter(
        private var items: List<InstalledApp>,
        private val onClick: (InstalledApp) -> Unit
    ) : RecyclerView.Adapter<InstalledAppAdapter.ViewHolder>() {

        inner class ViewHolder(val binding: ItemInstalledAppBinding) :
            RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemInstalledAppBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            holder.binding.ivAppIcon.setImageDrawable(item.icon)
            holder.binding.tvAppName.text = item.label
            holder.binding.tvAppPackage.text = item.packageName
            holder.binding.root.setOnClickListener { onClick(item) }
        }

        override fun getItemCount(): Int = items.size

        fun update(newItems: List<InstalledApp>) {
            items = newItems
            notifyDataSetChanged()
        }
    }
}

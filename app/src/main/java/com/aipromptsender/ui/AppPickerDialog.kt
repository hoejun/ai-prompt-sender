package com.aipromptsender.ui

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aipromptsender.databinding.DialogAppPickerBinding
import com.aipromptsender.databinding.ItemInstalledAppBinding
import java.util.concurrent.atomic.AtomicBoolean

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
        val binding = DialogAppPickerBinding.inflate(LayoutInflater.from(context))
        var dialogRef: AlertDialog? = null
        val isDismissed = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        var allApps: List<InstalledApp> = emptyList()

        val adapter = InstalledAppAdapter(emptyList()) { picked ->
            dialogRef?.dismiss()
            onSelected(picked.label, picked.packageName)
        }

        fun applyFilter() {
            if (allApps.isEmpty()) return
            val query = binding.etSearchApp.text?.toString()?.trim()?.lowercase().orEmpty()
            val filtered = if (query.isEmpty()) {
                allApps
            } else {
                allApps.filter {
                    it.label.lowercase().contains(query) ||
                        it.packageName.lowercase().contains(query)
                }
            }
            adapter.update(filtered)
            binding.rvInstalledApps.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
            binding.tvEmptyApps.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        }

        binding.rvInstalledApps.layoutManager = LinearLayoutManager(context)
        binding.rvInstalledApps.adapter = adapter
        binding.etSearchApp.isEnabled = false

        binding.etSearchApp.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyFilter()
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        dialogRef = AlertDialog.Builder(context)
            .setTitle(title)
            .setView(binding.root)
            .setNegativeButton("취소", null)
            .create()
        dialogRef.setOnDismissListener { isDismissed.set(true) }
        dialogRef.show()

        val appContext = context.applicationContext
        val ownPackage = context.packageName
        Thread {
            val loaded = try {
                val pm = appContext.packageManager
                val intent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                pm.queryIntentActivities(intent, 0)
                    .filter { it.activityInfo.packageName != ownPackage }
                    .distinctBy { it.activityInfo.packageName }
                    .map { info ->
                        InstalledApp(
                            label = info.loadLabel(pm).toString(),
                            packageName = info.activityInfo.packageName,
                            icon = info.loadIcon(pm)
                        )
                    }
                    .sortedBy { it.label.lowercase() }
            } catch (_: Exception) {
                emptyList()
            }

            mainHandler.post {
                if (isDismissed.get() || dialogRef?.isShowing != true) return@post
                allApps = loaded
                binding.llLoadingApps.visibility = View.GONE
                binding.etSearchApp.isEnabled = true
                if (loaded.isEmpty()) {
                    binding.rvInstalledApps.visibility = View.GONE
                    binding.tvEmptyApps.text = "표시할 수 있는 앱이 없습니다."
                    binding.tvEmptyApps.visibility = View.VISIBLE
                } else {
                    applyFilter()
                }
            }
        }.start()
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

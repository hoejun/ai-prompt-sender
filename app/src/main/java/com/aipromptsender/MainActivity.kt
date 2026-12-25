package com.aipromptsender

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.aipromptsender.data.AppPreferences
import com.aipromptsender.databinding.ActivityMainBinding
import com.aipromptsender.databinding.DialogTargetSettingsBinding
import com.aipromptsender.databinding.ItemTargetAppBinding
import com.aipromptsender.model.TargetApp
import com.aipromptsender.service.PromptAccessibilityService
import com.aipromptsender.service.PromptDispatchManager
import com.aipromptsender.ui.AppPickerDialog
import java.util.UUID

class MainActivity : AppCompatActivity(), PromptDispatchManager.Listener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPreferences
    private val targetApps = mutableListOf<TargetApp>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.root.clipToPadding = false
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }

        prefs = AppPreferences(this)
        targetApps.addAll(prefs.loadTargetApps())

        setupPromptControls()
        setupTimingControls()
        setupTargetAppControls()
        setupActionButtons()
        renderTargetApps()
    }

    override fun onResume() {
        super.onResume()
        PromptDispatchManager.setListener(this)
        updateAccessibilityBanner()
    }

    override fun onPause() {
        super.onPause()
        PromptDispatchManager.setListener(null)
    }

    private fun setupPromptControls() {
        binding.etPrompt.setText(prefs.lastPrompt)
        binding.etPrompt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                prefs.lastPrompt = s?.toString().orEmpty()
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        binding.btnClearPrompt.setOnClickListener {
            binding.etPrompt.setText("")
            prefs.lastPrompt = ""
        }

        val suffixEnabled = prefs.safetySuffixEnabled
        binding.switchSafetySuffix.isChecked = suffixEnabled
        binding.tilSafetySuffix.visibility = if (suffixEnabled) View.VISIBLE else View.GONE
        binding.etSafetySuffix.setText(prefs.safetySuffixText.trimStart('\r', '\n'))

        binding.switchSafetySuffix.setOnCheckedChangeListener { _, isChecked ->
            prefs.safetySuffixEnabled = isChecked
            binding.tilSafetySuffix.visibility = if (isChecked) View.VISIBLE else View.GONE
        }

        binding.etSafetySuffix.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                prefs.safetySuffixText = s?.toString().orEmpty()
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun setupTimingControls() {
        when (prefs.waitDelayMs) {
            2000L -> binding.chipDelayFast.isChecked = true
            4500L -> binding.chipDelaySlow.isChecked = true
            else -> binding.chipDelayNormal.isChecked = true
        }

        binding.chipGroupDelay.setOnCheckedStateChangeListener { _, checkedIds ->
            val delay = when (checkedIds.firstOrNull()) {
                R.id.chipDelayFast -> 2000L
                R.id.chipDelaySlow -> 4500L
                else -> 3000L
            }
            prefs.waitDelayMs = delay
        }

        binding.switchReturnAfterDone.isChecked = prefs.returnAfterDone
        binding.switchReturnAfterDone.setOnCheckedChangeListener { _, isChecked ->
            prefs.returnAfterDone = isChecked
        }

        binding.switchKeepSplitScreen.isChecked = prefs.keepSplitScreen
        binding.switchKeepSplitScreen.setOnCheckedChangeListener { _, isChecked ->
            prefs.keepSplitScreen = isChecked
        }

        binding.switchCopyToClipboard.isChecked = prefs.copyToClipboard
        binding.switchCopyToClipboard.setOnCheckedChangeListener { _, isChecked ->
            prefs.copyToClipboard = isChecked
        }
    }

    private fun setupTargetAppControls() {
        binding.cardAccessibilityStatus.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "설정 → 접근성 메뉴를 직접 열어주세요.", Toast.LENGTH_LONG).show()
            }
        }

        binding.btnAddTarget.setOnClickListener {
            AppPickerDialog.show(this, title = "추가할 AI 비서 앱 선택") { label, packageName ->
                if (targetApps.any { it.packageName == packageName }) {
                    Toast.makeText(this, "이미 추가된 앱입니다.", Toast.LENGTH_SHORT).show()
                    return@show
                }
                targetApps.add(
                    TargetApp(
                        id = UUID.randomUUID().toString(),
                        label = label,
                        packageName = packageName,
                        enabled = true,
                        isCustom = true
                    )
                )
                prefs.saveTargetApps(targetApps)
                renderTargetApps()
            }
        }
    }

    private fun setupActionButtons() {
        binding.btnSendAll.setOnClickListener {
            val basePrompt = binding.etPrompt.text?.toString()?.trim().orEmpty()
            if (basePrompt.isEmpty()) {
                Toast.makeText(this, "보낼 프롬프트를 입력해 주세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (!isAccessibilityServiceEnabled()) {
                Toast.makeText(
                    this,
                    "먼저 상단 배너를 눌러 접근성 권한을 켜주세요.",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }

            val selectedTargets = targetApps.filter { it.enabled && it.packageName.isNotBlank() }
            if (selectedTargets.isEmpty()) {
                Toast.makeText(
                    this,
                    "전송할 앱을 최소 1개 이상 연결하고 체크해 주세요.",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }

            val trimmedSuffix = prefs.safetySuffixText.trim()
            val finalPrompt = if (prefs.safetySuffixEnabled && trimmedSuffix.isNotEmpty()) {
                "$basePrompt\n\n$trimmedSuffix"
            } else {
                basePrompt
            }

            if (prefs.copyToClipboard) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("AI Prompt", finalPrompt))
            }

            PromptDispatchManager.startBatch(
                targets = selectedTargets,
                prompt = finalPrompt,
                waitDelayMs = prefs.waitDelayMs,
                returnAfterDone = prefs.returnAfterDone,
                keepSplitScreen = prefs.keepSplitScreen
            )
            if (prefs.keepSplitScreen) {
                moveTaskToBack(true)
                PromptAccessibilityService.triggerDispatch(initialDelayMs = 700L)
            } else {
                PromptAccessibilityService.triggerDispatch()
            }
        }

        binding.btnStop.setOnClickListener {
            PromptAccessibilityService.cancelDispatch()
            PromptDispatchManager.stop()
        }

        binding.btnCopyLog.setOnClickListener {
            val logText = binding.tvLog.text?.toString().orEmpty()
            if (logText.isBlank() || logText == "대기 중...") {
                Toast.makeText(this, "복사할 로그가 없습니다.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("AI Prompt Sender Log", logText))
            Toast.makeText(this, "실행 로그를 복사했습니다.", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearLog.setOnClickListener {
            PromptDispatchManager.clearLogs()
        }
    }

    private fun renderTargetApps() {
        binding.llTargetApps.removeAllViews()
        val inflater = LayoutInflater.from(this)

        targetApps.forEachIndexed { index, app ->
            val itemBinding = ItemTargetAppBinding.inflate(inflater, binding.llTargetApps, false)

            itemBinding.cbEnabled.isChecked = app.enabled
            itemBinding.tvAppLabel.text = app.label
            itemBinding.tvPackageName.text = if (app.packageName.isBlank()) {
                "앱 연결 필요 (오른쪽 [앱 선택] 클릭)"
            } else {
                app.packageName
            }
            itemBinding.tvSendModeBadge.text = buildTargetBadgeText(app)

            itemBinding.cbEnabled.setOnCheckedChangeListener { _, isChecked ->
                targetApps[index] = app.copy(enabled = isChecked)
                prefs.saveTargetApps(targetApps)
            }

            itemBinding.btnMoveUp.isEnabled = index > 0
            itemBinding.btnMoveUp.alpha = if (index > 0) 1f else 0.3f
            itemBinding.btnMoveUp.setOnClickListener {
                if (index <= 0) return@setOnClickListener
                val prev = targetApps[index - 1]
                targetApps[index - 1] = targetApps[index]
                targetApps[index] = prev
                prefs.saveTargetApps(targetApps)
                renderTargetApps()
            }

            itemBinding.btnMoveDown.isEnabled = index < targetApps.lastIndex
            itemBinding.btnMoveDown.alpha = if (index < targetApps.lastIndex) 1f else 0.3f
            itemBinding.btnMoveDown.setOnClickListener {
                if (index >= targetApps.lastIndex) return@setOnClickListener
                val next = targetApps[index + 1]
                targetApps[index + 1] = targetApps[index]
                targetApps[index] = next
                prefs.saveTargetApps(targetApps)
                renderTargetApps()
            }

            itemBinding.btnAppSettings.setOnClickListener {
                showTargetSettingsDialog(index, app)
            }

            itemBinding.btnSelectApp.setOnClickListener {
                AppPickerDialog.show(this, title = "${app.label} 앱 연결") { _, packageName ->
                    targetApps[index] = app.copy(packageName = packageName, enabled = true)
                    prefs.saveTargetApps(targetApps)
                    renderTargetApps()
                }
            }

            itemBinding.btnOpenApp.isEnabled = app.packageName.isNotBlank()
            itemBinding.btnOpenApp.setOnClickListener {
                if (app.packageName.isBlank()) return@setOnClickListener
                val intent = packageManager.getLaunchIntentForPackage(app.packageName)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                } else {
                    Toast.makeText(this, "앱을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
                }
            }

            if (app.isCustom) {
                itemBinding.btnDeleteApp.visibility = View.VISIBLE
                itemBinding.btnDeleteApp.setOnClickListener {
                    targetApps.removeAt(index)
                    prefs.saveTargetApps(targetApps)
                    renderTargetApps()
                }
            } else {
                itemBinding.btnDeleteApp.visibility = View.GONE
            }

            binding.llTargetApps.addView(itemBinding.root)
        }
    }

    private fun buildTargetBadgeText(app: TargetApp): String {
        val modeLabel = when (app.sendMode) {
            TargetApp.SEND_MODE_ACCESSIBILITY -> "접근성 입력"
            TargetApp.SEND_MODE_SHARE -> "공유 우선"
            else -> "자동"
        }
        return if (app.customSendKeyword.isNotBlank()) {
            "방식: $modeLabel · 전송 키워드: ${app.customSendKeyword}"
        } else {
            "방식: $modeLabel"
        }
    }

    private fun showTargetSettingsDialog(index: Int, app: TargetApp) {
        val dialogBinding = DialogTargetSettingsBinding.inflate(LayoutInflater.from(this))
        dialogBinding.etTargetLabel.setText(app.label)
        dialogBinding.etCustomSendKeyword.setText(app.customSendKeyword)

        when (app.sendMode) {
            TargetApp.SEND_MODE_ACCESSIBILITY -> dialogBinding.rbModeAccessibility.isChecked = true
            TargetApp.SEND_MODE_SHARE -> dialogBinding.rbModeShare.isChecked = true
            else -> dialogBinding.rbModeAuto.isChecked = true
        }

        AlertDialog.Builder(this)
            .setTitle("${app.label} 설정")
            .setView(dialogBinding.root)
            .setPositiveButton("저장") { _, _ ->
                val newLabel = dialogBinding.etTargetLabel.text?.toString()?.trim()
                    ?.takeIf(String::isNotEmpty) ?: app.label
                val newKeyword = dialogBinding.etCustomSendKeyword.text?.toString()?.trim().orEmpty()
                val newMode = when (dialogBinding.rgSendMode.checkedRadioButtonId) {
                    R.id.rbModeAccessibility -> TargetApp.SEND_MODE_ACCESSIBILITY
                    R.id.rbModeShare -> TargetApp.SEND_MODE_SHARE
                    else -> TargetApp.SEND_MODE_AUTO
                }
                targetApps[index] = app.copy(
                    label = newLabel,
                    customSendKeyword = newKeyword,
                    sendMode = newMode
                )
                prefs.saveTargetApps(targetApps)
                renderTargetApps()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun updateAccessibilityBanner() {
        val enabled = isAccessibilityServiceEnabled()
        if (enabled) {
            binding.cardAccessibilityStatus.setCardBackgroundColor(
                ContextCompat.getColor(this, R.color.status_ok_bg)
            )
            binding.tvAccessibilityTitle.setText(R.string.accessibility_enabled_title)
            binding.tvAccessibilityTitle.setTextColor(
                ContextCompat.getColor(this, R.color.status_ok_text)
            )
            binding.tvAccessibilityDesc.setText(R.string.accessibility_enabled_desc)
            binding.tvAccessibilityDesc.setTextColor(
                ContextCompat.getColor(this, R.color.status_ok_text)
            )
        } else {
            binding.cardAccessibilityStatus.setCardBackgroundColor(
                ContextCompat.getColor(this, R.color.status_warn_bg)
            )
            binding.tvAccessibilityTitle.setText(R.string.accessibility_disabled_title)
            binding.tvAccessibilityTitle.setTextColor(
                ContextCompat.getColor(this, R.color.status_warn_text)
            )
            binding.tvAccessibilityDesc.setText(R.string.accessibility_disabled_desc)
            binding.tvAccessibilityDesc.setTextColor(
                ContextCompat.getColor(this, R.color.status_warn_text)
            )
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        if (PromptDispatchManager.isServiceConnected && PromptAccessibilityService.instance != null) {
            return true
        }
        val expectedComponent = ComponentName(this, PromptAccessibilityService::class.java)
            .flattenToString()
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.split(':').any { it.equals(expectedComponent, ignoreCase = true) }
    }

    override fun onLogUpdated(logs: List<String>) {
        runOnUiThread {
            binding.tvLog.text = if (logs.isEmpty()) {
                "대기 중..."
            } else {
                logs.joinToString("\n")
            }
        }
    }

    override fun onRunningStateChanged(isRunning: Boolean) {
        runOnUiThread {
            binding.btnSendAll.isEnabled = !isRunning
            binding.btnStop.visibility = if (isRunning) View.VISIBLE else View.GONE
        }
    }
}

package com.aipromptsender.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.aipromptsender.MainActivity
import com.aipromptsender.model.TargetApp
import kotlin.math.abs

class PromptAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var activeTarget: TargetApp? = null
    private var targetDeadlineMs: Long = 0L
    private var didTapFallbackComposer: Boolean = false
    private var isProcessingTarget: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        PromptDispatchManager.isServiceConnected = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Polling-based state machine handles transitions reliably across diverse UI toolkits.
    }

    override fun onInterrupt() {
        cancelPending()
        PromptDispatchManager.stop("접근성 서비스가 중단됨")
    }

    override fun onDestroy() {
        cancelPending()
        PromptDispatchManager.isServiceConnected = false
        if (instance == this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun cancelPending() {
        handler.removeCallbacksAndMessages(null)
        isProcessingTarget = false
        activeTarget = null
    }

    private fun startNextTarget() {
        if (!PromptDispatchManager.isRunning) {
            cancelPending()
            return
        }

        val next = PromptDispatchManager.nextTarget()
        if (next == null) {
            finishAndOptionallyReturn()
            return
        }

        activeTarget = next
        didTapFallbackComposer = false
        isProcessingTarget = false

        val launchIntent = packageManager.getLaunchIntentForPackage(next.packageName)
        if (launchIntent == null) {
            PromptDispatchManager.appendLog("[${next.label}] 앱을 실행할 수 없음 (${next.packageName})")
            handler.postDelayed({ startNextTarget() }, 400L)
            return
        }

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        PromptDispatchManager.appendLog("[${next.label}] 실행 중...")

        try {
            startActivity(launchIntent)
        } catch (e: Exception) {
            PromptDispatchManager.appendLog("[${next.label}] 실행 실패: ${e.message}")
            handler.postDelayed({ startNextTarget() }, 400L)
            return
        }

        targetDeadlineMs = SystemClock.elapsedRealtime() + PromptDispatchManager.waitDelayMs + 3500L
        handler.postDelayed({ pollForInputAndSend() }, 700L)
    }

    private fun pollForInputAndSend() {
        if (!PromptDispatchManager.isRunning) {
            cancelPending()
            return
        }

        val target = activeTarget ?: return
        if (isProcessingTarget) return

        val now = SystemClock.elapsedRealtime()
        val root = getRootForPackage(target.packageName)

        if (root != null) {
            val inputNode = findEditableInputNode(root)
            if (inputNode != null) {
                isProcessingTarget = true
                insertTextAndSend(target, inputNode)
                return
            }

            if (!didTapFallbackComposer && now >= targetDeadlineMs - 3000L) {
                val composerCandidate = findComposerPlaceholderNode(root)
                if (composerCandidate != null) {
                    didTapFallbackComposer = true
                    PromptDispatchManager.appendLog("[${target.label}] 입력 영역 터치 후 재탐색")
                    tapNode(composerCandidate)
                    handler.postDelayed({ pollForInputAndSend() }, 600L)
                    return
                }
            }
        }

        if (now < targetDeadlineMs) {
            handler.postDelayed({ pollForInputAndSend() }, 400L)
        } else {
            PromptDispatchManager.appendLog("[${target.label}] 입력창을 찾지 못해 건너뜀")
            handler.postDelayed({ startNextTarget() }, 500L)
        }
    }

    private fun insertTextAndSend(target: TargetApp, inputNode: AccessibilityNodeInfo) {
        val prompt = PromptDispatchManager.currentPrompt
        inputNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

        handler.postDelayed({
            if (!PromptDispatchManager.isRunning) {
                cancelPending()
                return@postDelayed
            }

            val rootAfterFocus = getRootForPackage(target.packageName)
            val targetInput = (rootAfterFocus?.let { findEditableInputNode(it) }) ?: inputNode
            val inputBounds = Rect().also { targetInput.getBoundsInScreen(it) }

            val inserted = trySetText(targetInput, prompt)
            if (!inserted) {
                PromptDispatchManager.appendLog("[${target.label}] 직접 입력 실패 → 붙여넣기 시도")
                tryPasteText(targetInput, prompt)
            } else {
                PromptDispatchManager.appendLog("[${target.label}] 프롬프트 입력 완료")
            }

            handler.postDelayed({
                if (!PromptDispatchManager.isRunning) {
                    cancelPending()
                    return@postDelayed
                }

                val sendRoot = getRootForPackage(target.packageName)
                val sent = if (sendRoot != null) {
                    tryClickSendButton(target, sendRoot, inputBounds, targetInput)
                } else {
                    false
                }

                if (sent) {
                    PromptDispatchManager.appendLog("[${target.label}] 전송 완료")
                } else {
                    PromptDispatchManager.appendLog("[${target.label}] 전송 버튼을 찾지 못함 (입력만 유지)")
                }

                handler.postDelayed({ startNextTarget() }, 1600L)
            }, 650L)
        }, 280L)
    }

    private fun trySetText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun tryPasteText(node: AccessibilityNodeInfo, text: String): Boolean {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("AI Prompt", text))
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun tryClickSendButton(
        target: TargetApp,
        root: AccessibilityNodeInfo,
        inputBounds: Rect,
        inputNode: AccessibilityNodeInfo
    ): Boolean {
        val allNodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, allNodes)

        // Strategy A: Keyword match on clickable, visible, enabled nodes
        val keywords = buildList {
            if (target.customSendKeyword.isNotBlank()) {
                add(target.customSendKeyword.trim().lowercase())
            }
            addAll(SEND_KEYWORDS)
        }

        val keywordCandidates = allNodes.filter { node ->
            if (!node.isVisibleToUser || !node.isEnabled || !node.isClickable) return@filter false
            if (node == inputNode) return@filter false
            val label = nodeSearchableText(node)
            keywords.any { kw -> label.contains(kw) }
        }

        if (keywordCandidates.isNotEmpty()) {
            val best = keywordCandidates.maxByOrNull { node ->
                val rect = Rect().also { node.getBoundsInScreen(it) }
                val nearComposerScore = if (rect.top >= inputBounds.top - 250) 10000 else 0
                nearComposerScore + rect.centerX()
            }
            if (best != null && tapNode(best)) {
                return true
            }
        }

        // Strategy B: Positional heuristic (rightmost clickable button in composer band)
        val inputCenterY = inputBounds.centerY()
        val positionalCandidates = allNodes.filter { node ->
            if (!node.isVisibleToUser || !node.isEnabled || !node.isClickable) return@filter false
            if (node == inputNode) return@filter false
            val label = nodeSearchableText(node)
            if (EXCLUDED_BUTTON_KEYWORDS.any { label.contains(it) }) return@filter false

            val rect = Rect().also { node.getBoundsInScreen(it) }
            if (rect.width() < 24 || rect.height() < 24) return@filter false

            val verticallyAligned = abs(rect.centerY() - inputCenterY) <= 180
            val rightSide = rect.left >= inputBounds.right - 160
            verticallyAligned && rightSide
        }

        val rightmost = positionalCandidates.maxByOrNull { node ->
            val rect = Rect().also { node.getBoundsInScreen(it) }
            rect.right
        }
        if (rightmost != null && tapNode(rightmost)) {
            return true
        }

        // Strategy C: IME Enter action (API 30+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (inputNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                return true
            }
        }

        return false
    }

    private fun tapNode(node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        val rect = Rect().also { node.getBoundsInScreen(it) }
        if (rect.isEmpty) return false

        val path = Path().apply {
            moveTo(rect.centerX().toFloat(), rect.centerY().toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun getRootForPackage(packageName: String): AccessibilityNodeInfo? {
        val activeRoot = rootInActiveWindow
        if (activeRoot != null && activeRoot.packageName?.toString() == packageName) {
            return activeRoot
        }
        val windowList = windows ?: return null
        for (window in windowList) {
            val root = window.root ?: continue
            if (root.packageName?.toString() == packageName) {
                return root
            }
        }
        return null
    }

    private fun findEditableInputNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes)

        return nodes.filter { node ->
            if (!node.isVisibleToUser || !node.isEnabled) return@filter false
            val className = node.className?.toString().orEmpty()
            val isEditableCandidate = node.isEditable || className.contains("EditText")
            if (!isEditableCandidate) return@filter false
            val rect = Rect().also { node.getBoundsInScreen(it) }
            rect.width() >= 50 && rect.height() >= 30
        }.maxByOrNull { node ->
            val rect = Rect().also { node.getBoundsInScreen(it) }
            rect.bottom
        }
    }

    private fun findComposerPlaceholderNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val screenHeight = resources.displayMetrics.heightPixels
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes)

        return nodes.filter { node ->
            if (!node.isVisibleToUser || !node.isEnabled || !node.isClickable) return@filter false
            val rect = Rect().also { node.getBoundsInScreen(it) }
            if (rect.bottom < (screenHeight * 0.65f)) return@filter false
            val text = nodeSearchableText(node)
            COMPOSER_HINT_KEYWORDS.any { text.contains(it) }
        }.maxByOrNull { node ->
            val rect = Rect().also { node.getBoundsInScreen(it) }
            rect.bottom
        }
    }

    private fun collectNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        out.add(node)
        for (i in 0 until node.childCount) {
            collectNodes(node.getChild(i), out)
        }
    }

    private fun nodeSearchableText(node: AccessibilityNodeInfo): String {
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString().orEmpty()
        } else {
            ""
        }
        return buildString {
            append(node.text?.toString().orEmpty())
            append(' ')
            append(node.contentDescription?.toString().orEmpty())
            append(' ')
            append(node.viewIdResourceName.orEmpty())
            append(' ')
            append(hint)
        }.lowercase()
    }

    private fun finishAndOptionallyReturn() {
        val shouldReturn = PromptDispatchManager.returnAfterDone
        PromptDispatchManager.finishBatch()
        Toast.makeText(this, "AI 앱 프롬프트 전송 완료!", Toast.LENGTH_SHORT).show()

        if (shouldReturn) {
            handler.postDelayed({
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                }
                startActivity(intent)
            }, 600L)
        }
        cancelPending()
    }

    companion object {
        @Volatile
        var instance: PromptAccessibilityService? = null
            private set

        private val SEND_KEYWORDS = listOf(
            "보내기", "전송", "send", "submit", "arrow_up", "ic_send", "btn_send", "send_button"
        )

        private val EXCLUDED_BUTTON_KEYWORDS = listOf(
            "음성", "마이크", "mic", "voice", "첨부", "사진", "카메라", "camera",
            "attach", "plus", "추가", "이미지", "image", "file", "파일", "갤러리"
        )

        private val COMPOSER_HINT_KEYWORDS = listOf(
            "메시지", "질문", "입력", "물어보", "프롬프트", "ask", "message", "type", "chat"
        )

        fun triggerDispatch() {
            val service = instance ?: run {
                PromptDispatchManager.stop("접근성 서비스가 연결되지 않았습니다.")
                return
            }
            service.handler.post {
                service.cancelPending()
                service.startNextTarget()
            }
        }

        fun cancelDispatch() {
            instance?.handler?.post {
                instance?.cancelPending()
            }
        }
    }
}

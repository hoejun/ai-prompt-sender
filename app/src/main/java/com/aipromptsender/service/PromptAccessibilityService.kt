package com.aipromptsender.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.aipromptsender.MainActivity
import com.aipromptsender.R
import com.aipromptsender.data.AppPreferences
import com.aipromptsender.model.TargetApp
import kotlin.math.abs

class PromptAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var activeTarget: TargetApp? = null
    private var targetLaunchTimeMs: Long = 0L
    private var targetWindowFirstSeenMs: Long = 0L
    private var targetDeadlineMs: Long = 0L
    private var didRetryLaunch: Boolean = false
    private var didTapFallbackComposer: Boolean = false
    private var pickleTapTimeMs: Long = 0L
    private var didPicklePasteFallback: Boolean = false
    private var isProcessingTarget: Boolean = false
    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var floatingParams: WindowManager.LayoutParams? = null
    private var isBubbleExpanded: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        PromptDispatchManager.isServiceConnected = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (AppPreferences(this).keepSplitScreen) {
            showFloatingBubble()
        }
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
        hideFloatingBubble()
        PromptDispatchManager.isServiceConnected = false
        if (instance == this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun showFloatingBubble() {
        if (floatingView != null) return
        val wm = windowManager ?: (getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.also {
            windowManager = it
        } ?: return

        val view = LayoutInflater.from(this).inflate(R.layout.overlay_floating_bubble, null)
        val bubble = view.findViewById<TextView>(R.id.tvFloatingBubble)
        val bubbleDismiss = view.findViewById<TextView>(R.id.tvBubbleDismiss)
        val closeBtn = view.findViewById<TextView>(R.id.tvCloseOverlay)
        val collapseBtn = view.findViewById<TextView>(R.id.btnCancelOverlay)
        val sendBtn = view.findViewById<TextView>(R.id.btnSendOverlay)
        val etPrompt = view.findViewById<EditText>(R.id.etFloatingPrompt)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dpToPx(16f).toInt()
            y = dpToPx(120f).toInt()
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        val touchSlopPx = dpToPx(10f)
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false
        var longPressed = false
        val longPressRunnable = Runnable {
            if (!moved && !isBubbleExpanded) {
                longPressed = true
                bubbleDismiss.visibility =
                    if (bubbleDismiss.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }

        bubble.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    longPressed = false
                    handler.removeCallbacks(longPressRunnable)
                    handler.postDelayed(longPressRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx) {
                        moved = true
                        handler.removeCallbacks(longPressRunnable)
                    }
                    if (moved) {
                        params.x = (initialX + dx.toInt()).coerceAtLeast(0)
                        params.y = (initialY + dy.toInt()).coerceAtLeast(dpToPx(24f).toInt())
                        try {
                            wm.updateViewLayout(view, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    if (event.actionMasked == MotionEvent.ACTION_UP && !moved && !longPressed) {
                        bubbleDismiss.visibility = View.GONE
                        setOverlayExpanded(true)
                    }
                    true
                }
                else -> false
            }
        }

        val dismissCompletely = {
            AppPreferences(this).keepSplitScreen = false
            hideFloatingBubble()
            Toast.makeText(this, "미니 플로팅 버튼을 닫았습니다.", Toast.LENGTH_SHORT).show()
        }

        bubbleDismiss.setOnClickListener { dismissCompletely() }
        closeBtn.setOnClickListener { dismissCompletely() }
        collapseBtn.setOnClickListener { setOverlayExpanded(false) }
        sendBtn.setOnClickListener {
            val basePrompt = etPrompt.text?.toString()?.trim().orEmpty()
            if (basePrompt.isEmpty()) {
                Toast.makeText(this, "보낼 프롬프트를 입력해 주세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val prefs = AppPreferences(this)
            val selectedTargets = prefs.loadTargetApps().filter { it.enabled && it.packageName.isNotBlank() }
            if (selectedTargets.isEmpty()) {
                Toast.makeText(this, "전송할 앱을 먼저 연결하고 체크해 주세요.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val trimmedSuffix = prefs.safetySuffixText.trim()
            val finalPrompt = if (prefs.safetySuffixEnabled && trimmedSuffix.isNotEmpty()) {
                "$basePrompt\n\n$trimmedSuffix"
            } else {
                basePrompt
            }
            prefs.lastPrompt = basePrompt
            if (prefs.copyToClipboard) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("AI Prompt", finalPrompt))
            }

            etPrompt.setText("")
            setOverlayExpanded(false)

            PromptDispatchManager.startBatch(
                targets = selectedTargets,
                prompt = finalPrompt,
                waitDelayMs = prefs.waitDelayMs,
                returnAfterDone = prefs.returnAfterDone,
                keepSplitScreen = prefs.keepSplitScreen
            )
            handler.postDelayed({ startNextTarget() }, 350L)
        }

        try {
            wm.addView(view, params)
            floatingView = view
            floatingParams = params
            isBubbleExpanded = false
        } catch (e: Exception) {
            floatingView = null
            floatingParams = null
            Toast.makeText(this, "플로팅 버튼 표시 실패: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun hideFloatingBubble() {
        val view = floatingView ?: return
        floatingView = null
        floatingParams = null
        isBubbleExpanded = false
        try {
            windowManager?.removeView(view)
        } catch (_: Exception) {
        }
    }

    private fun setOverlayExpanded(expanded: Boolean) {
        val view = floatingView ?: return
        val params = floatingParams ?: return
        val wm = windowManager ?: return
        if (isBubbleExpanded == expanded) return
        isBubbleExpanded = expanded

        val collapsed = view.findViewById<View>(R.id.llCollapsedBubble)
        val bubbleDismiss = view.findViewById<View>(R.id.tvBubbleDismiss)
        val panel = view.findViewById<View>(R.id.llFloatingPanel)
        val etPrompt = view.findViewById<EditText>(R.id.etFloatingPrompt)
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

        if (expanded) {
            bubbleDismiss.visibility = View.GONE
            collapsed.visibility = View.GONE
            panel.visibility = View.VISIBLE
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            try {
                wm.updateViewLayout(view, params)
            } catch (_: Exception) {
            }
            etPrompt.requestFocus()
            handler.postDelayed({
                imm?.showSoftInput(etPrompt, InputMethodManager.SHOW_IMPLICIT)
            }, 120L)
        } else {
            imm?.hideSoftInputFromWindow(etPrompt.windowToken, 0)
            panel.visibility = View.GONE
            bubbleDismiss.visibility = View.GONE
            collapsed.visibility = View.VISIBLE
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            try {
                wm.updateViewLayout(view, params)
            } catch (_: Exception) {
            }
        }
    }

    private fun cancelPending() {
        handler.removeCallbacksAndMessages(null)
        isProcessingTarget = false
        activeTarget = null
        targetLaunchTimeMs = 0L
        targetWindowFirstSeenMs = 0L
        targetDeadlineMs = 0L
        didRetryLaunch = false
        didTapFallbackComposer = false
        pickleTapTimeMs = 0L
        didPicklePasteFallback = false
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
        targetLaunchTimeMs = SystemClock.elapsedRealtime()
        targetWindowFirstSeenMs = 0L
        didRetryLaunch = false
        didTapFallbackComposer = false
        pickleTapTimeMs = 0L
        didPicklePasteFallback = false
        isProcessingTarget = false

        val keepSplitOpen = PromptDispatchManager.keepSplitScreen &&
            getRootsForPackage(next.packageName).isNotEmpty()
        if (keepSplitOpen) {
            targetWindowFirstSeenMs = targetLaunchTimeMs
            PromptDispatchManager.appendLog("[${next.label}] 열린 분할 화면에서 바로 전송 중...")
            targetDeadlineMs = targetLaunchTimeMs + PromptDispatchManager.waitDelayMs + 5000L
            handler.postDelayed({ pollForInputAndSend() }, 250L)
            return
        }

        if (next.packageName == PICKLE_PACKAGE_NAME &&
            tryLaunchWithShareIntent(next.packageName, PromptDispatchManager.currentPrompt)
        ) {
            PromptDispatchManager.appendLog("[${next.label}] 공유 기능으로 프롬프트 전달 중...")
            targetDeadlineMs = targetLaunchTimeMs + PromptDispatchManager.waitDelayMs + 5000L
            handler.postDelayed({ pollForShareSend() }, 800L)
            return
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(next.packageName)
        if (launchIntent == null) {
            PromptDispatchManager.appendLog("[${next.label}] 앱을 실행할 수 없음 (${next.packageName})")
            handler.postDelayed({ startNextTarget() }, 400L)
            return
        }

        PromptDispatchManager.appendLog("[${next.label}] 실행 중...")

        if (!launchTargetPackage(next.packageName, resetTask = false)) {
            handler.postDelayed({ startNextTarget() }, 400L)
            return
        }

        targetDeadlineMs = targetLaunchTimeMs + PromptDispatchManager.waitDelayMs + 5000L
        handler.postDelayed({ pollForInputAndSend() }, 700L)
    }

    private fun tryLaunchWithShareIntent(packageName: String, text: String): Boolean {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val resolved = shareIntent.resolveActivity(packageManager) ?: return false
        shareIntent.component = resolved
        return try {
            startActivity(shareIntent)
            true
        } catch (e: Exception) {
            activeTarget?.let { target ->
                PromptDispatchManager.appendLog("[${target.label}] 공유 실행 실패 → 일반 실행 전환")
            }
            false
        }
    }

    private fun pollForShareSend() {
        if (!PromptDispatchManager.isRunning) {
            cancelPending()
            return
        }

        val target = activeTarget ?: return
        if (isProcessingTarget) return

        val now = SystemClock.elapsedRealtime()
        val roots = getRootsForPackage(target.packageName)

        if (roots.isNotEmpty()) {
            if (targetWindowFirstSeenMs == 0L) {
                targetWindowFirstSeenMs = now
                targetDeadlineMs = maxOf(targetDeadlineMs, now + 5000L)
            }

            if (now - targetWindowFirstSeenMs >= 1200L) {
                isProcessingTarget = true
                sendAfterShareIntent(target, roots)
                return
            }
        }

        if (now < targetDeadlineMs) {
            handler.postDelayed({ pollForShareSend() }, 350L)
        } else {
            val currentPkg = rootInActiveWindow?.packageName?.toString() ?: "알 수 없음"
            PromptDispatchManager.appendLog(
                "[${target.label}] 앱 화면이 열리지 않아 건너뜀 (현재 화면: $currentPkg)"
            )
            handler.postDelayed({ startNextTarget() }, 500L)
        }
    }

    private fun sendAfterShareIntent(target: TargetApp, roots: List<AccessibilityNodeInfo>) {
        if (!PromptDispatchManager.isRunning) {
            cancelPending()
            return
        }

        val windowBounds = getPackageWindowBounds(target.packageName)
        val imeBounds = getImeBounds()
        val sendX = windowBounds.right - dpToPx(37f)
        val sendY = getPickleComposerCenterY(roots, windowBounds, imeBounds)

        val editableInput = findEditableInputNode(roots)
        val inputBounds = if (editableInput != null) {
            Rect().also { editableInput.getBoundsInScreen(it) }
        } else {
            Rect(
                windowBounds.left,
                (sendY - dpToPx(28f)).toInt(),
                (sendX - dpToPx(36f)).toInt(),
                (sendY + dpToPx(28f)).toInt()
            )
        }

        val sentByNode = tryClickSendButton(
            target = target,
            roots = roots,
            inputBounds = inputBounds,
            inputNode = editableInput,
            minPositionalCenterX = if (editableInput == null) windowBounds.right - dpToPx(60f) else null
        )
        if (sentByNode) {
            PromptDispatchManager.appendLog("[${target.label}] 전송 완료")
        } else if (target.packageName == PICKLE_PACKAGE_NAME) {
            tapCoordinate(sendX, sendY)
            PromptDispatchManager.appendLog("[${target.label}] 전송 완료 (전송 버튼 위치 터치)")
        } else {
            PromptDispatchManager.appendLog("[${target.label}] 전송 버튼을 찾지 못함 (입력만 유지)")
        }
        handler.postDelayed({ startNextTarget() }, 1600L)
    }

    private fun launchTargetPackage(packageName: String, resetTask: Boolean = false): Boolean {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        var flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        if (resetTask) {
            flags = flags or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        }
        launchIntent.addFlags(flags)

        return try {
            startActivity(launchIntent)
            true
        } catch (e: Exception) {
            activeTarget?.let { target ->
                PromptDispatchManager.appendLog("[${target.label}] 실행 실패: ${e.message}")
            }
            false
        }
    }

    private fun pollForInputAndSend() {
        if (!PromptDispatchManager.isRunning) {
            cancelPending()
            return
        }

        val target = activeTarget ?: return
        if (isProcessingTarget) return

        val now = SystemClock.elapsedRealtime()
        val roots = getRootsForPackage(target.packageName)

        if (roots.isNotEmpty()) {
            if (targetWindowFirstSeenMs == 0L) {
                targetWindowFirstSeenMs = now
                targetDeadlineMs = maxOf(targetDeadlineMs, now + 5000L)
            }

            val inputNode = findEditableInputNode(roots)
            if (inputNode != null) {
                isProcessingTarget = true
                insertTextAndSend(target, inputNode)
                return
            }

            if (!didTapFallbackComposer && now - targetWindowFirstSeenMs >= 1200L) {
                val composerCandidate = findComposerPlaceholderNode(roots)
                if (composerCandidate != null) {
                    didTapFallbackComposer = true
                    PromptDispatchManager.appendLog("[${target.label}] 입력 영역 터치 후 재탐색")
                    tapNodeOrClickableAncestor(composerCandidate)
                    handler.postDelayed({ pollForInputAndSend() }, 700L)
                    return
                }
                if (target.packageName == PICKLE_PACKAGE_NAME) {
                    val existingImeBounds = getImeBounds()
                    if (existingImeBounds != null) {
                        didTapFallbackComposer = true
                        didPicklePasteFallback = true
                        isProcessingTarget = true
                        pasteAndSendForPickle(target, existingImeBounds)
                        return
                    }
                    didTapFallbackComposer = true
                    pickleTapTimeMs = now
                    val windowBounds = getPackageWindowBounds(target.packageName)
                    val x = windowBounds.left + windowBounds.width() * 0.42f
                    val y = getPickleComposerCenterY(roots, windowBounds, null)
                    PromptDispatchManager.appendLog("[${target.label}] 입력바 좌표 터치 후 재탐색")
                    tapCoordinate(x, y)
                    targetDeadlineMs = maxOf(targetDeadlineMs, now + 4500L)
                    handler.postDelayed({ pollForInputAndSend() }, 700L)
                    return
                }
            }
        } else if (targetWindowFirstSeenMs == 0L && !didRetryLaunch && now - targetLaunchTimeMs >= 2000L) {
            didRetryLaunch = true
            PromptDispatchManager.appendLog("[${target.label}] 앱 전환 재시도 중...")
            launchTargetPackage(target.packageName, resetTask = true)
            targetDeadlineMs = maxOf(targetDeadlineMs, now + 4500L)
        }

        if (target.packageName == PICKLE_PACKAGE_NAME &&
            didTapFallbackComposer &&
            !didPicklePasteFallback &&
            pickleTapTimeMs > 0L &&
            now - pickleTapTimeMs >= 900L
        ) {
            val imeBounds = getImeBounds()
            if (imeBounds != null) {
                didPicklePasteFallback = true
                isProcessingTarget = true
                pasteAndSendForPickle(target, imeBounds)
                return
            }
        }

        if (now < targetDeadlineMs) {
            handler.postDelayed({ pollForInputAndSend() }, 400L)
        } else {
            if (targetWindowFirstSeenMs == 0L) {
                val currentPkg = rootInActiveWindow?.packageName?.toString() ?: "알 수 없음"
                PromptDispatchManager.appendLog(
                    "[${target.label}] 앱 화면이 열리지 않아 건너뜀 (현재 화면: $currentPkg)"
                )
            } else {
                val diag = describeBottomNodes(roots)
                val suffix = if (diag.isNotEmpty()) " | 하단노드: $diag" else ""
                PromptDispatchManager.appendLog(
                    "[${target.label}] 입력창을 찾지 못해 건너뜀 (화면 열림, 편집 가능 입력창 미감지)$suffix"
                )
            }
            handler.postDelayed({ startNextTarget() }, 500L)
        }
    }

    private fun insertTextAndSend(target: TargetApp, inputNode: AccessibilityNodeInfo) {
        val prompt = PromptDispatchManager.currentPrompt
        if (!inputNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            tapNode(inputNode)
        }
        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

        handler.postDelayed({
            if (!PromptDispatchManager.isRunning) {
                cancelPending()
                return@postDelayed
            }

            val rootsAfterFocus = getRootsForPackage(target.packageName)
            val targetInput = (if (rootsAfterFocus.isNotEmpty()) findEditableInputNode(rootsAfterFocus) else null)
                ?: inputNode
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

                val sendRoots = getRootsForPackage(target.packageName)
                val sent = if (sendRoots.isNotEmpty()) {
                    tryClickSendButton(target, sendRoots, inputBounds, targetInput)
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
        }, 320L)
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
        roots: List<AccessibilityNodeInfo>,
        inputBounds: Rect,
        inputNode: AccessibilityNodeInfo?,
        minPositionalCenterX: Float? = null
    ): Boolean {
        val allNodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { collectNodes(it, allNodes) }

        // Strategy A: Keyword match on clickable, visible, enabled nodes
        val keywords = buildList {
            if (target.customSendKeyword.isNotBlank()) {
                add(target.customSendKeyword.trim().lowercase())
            }
            addAll(SEND_KEYWORDS)
        }

        val keywordCandidates = allNodes.filter { node ->
            if (!node.isVisibleToUser || !node.isEnabled || !node.isClickable) return@filter false
            if (inputNode != null && node == inputNode) return@filter false
            val label = nodeSearchableText(node)
            if (BOTTOM_TAB_KEYWORDS.any { label.contains(it) }) return@filter false
            val rect = Rect().also { node.getBoundsInScreen(it) }
            if ((label.contains("메시지 보내기") || label.contains("메시지를 보내")) &&
                rect.width() > dpToPx(120f)
            ) {
                return@filter false
            }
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
        val maxVerticalDeltaPx = dpToPx(36f)
        val maxBelowInputPx = dpToPx(24f)
        val positionalCandidates = allNodes.filter { node ->
            if (!node.isVisibleToUser || !node.isEnabled || !node.isClickable) return@filter false
            if (inputNode != null && node == inputNode) return@filter false
            val label = nodeSearchableText(node)
            if (EXCLUDED_BUTTON_KEYWORDS.any { label.contains(it) }) return@filter false
            if (BOTTOM_TAB_KEYWORDS.any { label.contains(it) }) return@filter false

            val rect = Rect().also { node.getBoundsInScreen(it) }
            if (rect.width() < 24 || rect.height() < 24) return@filter false
            if (rect.top > inputBounds.bottom + maxBelowInputPx) return@filter false

            val verticallyAligned = abs(rect.centerY() - inputCenterY) <= maxVerticalDeltaPx
            val rightSide = rect.left >= inputBounds.right - 160
            val pastMinCenterX = minPositionalCenterX == null || rect.centerX() >= minPositionalCenterX
            verticallyAligned && rightSide && pastMinCenterX
        }

        val rightmost = positionalCandidates.maxByOrNull { node ->
            val rect = Rect().also { node.getBoundsInScreen(it) }
            rect.right
        }
        if (rightmost != null && tapNode(rightmost)) {
            return true
        }

        // Strategy C: IME Enter action (API 30+)
        if (inputNode != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (inputNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                return true
            }
        }

        return false
    }

    private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density

    private fun getPackageWindowBounds(packageName: String): Rect {
        val windowList = windows
        if (windowList != null) {
            val targetWindow = windowList
                .filter {
                    it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                        it.root?.packageName?.toString() == packageName
                }
                .maxByOrNull { window ->
                    val rect = Rect()
                    window.getBoundsInScreen(rect)
                    rect.width().toLong() * rect.height().toLong()
                }
            if (targetWindow != null) {
                val rect = Rect()
                targetWindow.getBoundsInScreen(rect)
                if (!rect.isEmpty) return rect
            }
        }
        return Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
    }

    private fun findBottomTabBarTop(
        roots: List<AccessibilityNodeInfo>,
        windowBounds: Rect
    ): Int? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { collectNodes(it, nodes) }
        val minOffsetFromBottom = dpToPx(36f)
        val maxOffsetFromBottom = dpToPx(130f)

        return nodes.mapNotNull { node ->
            if (!node.isVisibleToUser) return@mapNotNull null
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (text !in BOTTOM_TAB_LABELS && desc !in BOTTOM_TAB_LABELS) return@mapNotNull null

            val rect = Rect().also { node.getBoundsInScreen(it) }
            if (rect.height() < dpToPx(20f) || rect.bottom > windowBounds.bottom + 8) {
                return@mapNotNull null
            }
            val offsetFromBottom = windowBounds.bottom - rect.top
            if (offsetFromBottom < minOffsetFromBottom || offsetFromBottom > maxOffsetFromBottom) {
                return@mapNotNull null
            }
            rect.top
        }.minOrNull()
    }

    private fun getPickleComposerCenterY(
        roots: List<AccessibilityNodeInfo>,
        windowBounds: Rect,
        imeBounds: Rect?
    ): Float {
        // Only anchor above the IME when the keyboard actually overlaps this window.
        // In a top split pane, the IME sits below windowBounds.bottom!
        val imeOverlapsWindow = imeBounds != null &&
            imeBounds.top > windowBounds.top + dpToPx(80f) &&
            imeBounds.top < windowBounds.bottom
        if (imeOverlapsWindow && imeBounds != null) {
            return (imeBounds.top - dpToPx(34f)).coerceAtLeast(windowBounds.top + dpToPx(80f))
        }
        val tabBarTop = findBottomTabBarTop(roots, windowBounds)
        if (tabBarTop != null) {
            return (tabBarTop - dpToPx(34f)).coerceAtLeast(windowBounds.top + dpToPx(80f))
        }
        val isTopSplitPane = windowBounds.bottom < resources.displayMetrics.heightPixels - dpToPx(40f)
        val fallbackOffsetDp = if (isTopSplitPane) 90f else 110f
        return (windowBounds.bottom - dpToPx(fallbackOffsetDp)).coerceAtLeast(windowBounds.top + dpToPx(80f))
    }

    private fun getImeBounds(): Rect? {
        val windowList = windows ?: return null
        val imeWindow = windowList.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
        } ?: return null
        val rect = Rect()
        imeWindow.getBoundsInScreen(rect)
        return if (!rect.isEmpty && rect.top > 0) rect else null
    }

    private fun pasteAndSendForPickle(target: TargetApp, imeBounds: Rect) {
        val prompt = PromptDispatchManager.currentPrompt
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("AI Prompt", prompt))

        val windowBounds = getPackageWindowBounds(target.packageName)
        val composerX = windowBounds.left + windowBounds.width() * 0.35f
        val composerY = getPickleComposerCenterY(getRootsForPackage(target.packageName), windowBounds, imeBounds)

        val focusedInput = getRootsForPackage(target.packageName)
            .firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
        if (focusedInput != null && focusedInput.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            PromptDispatchManager.appendLog("[${target.label}] 클립보드 붙여넣기 완료")
            handler.postDelayed({ sendAfterPicklePaste(target, composerY) }, 650L)
            return
        }

        longPressCoordinate(composerX, composerY, 650L)
        handler.postDelayed({
            if (!PromptDispatchManager.isRunning) {
                cancelPending()
                return@postDelayed
            }

            val pasteNode = findPasteMenuNode()
            val suggestionNode = if (pasteNode == null) {
                findImeClipboardSuggestionNode(prompt)
            } else {
                null
            }

            val pasted = when {
                pasteNode != null -> tapNodeOrClickableAncestor(pasteNode)
                suggestionNode != null -> tapNodeOrClickableAncestor(suggestionNode)
                else -> false
            }

            if (pasted) {
                PromptDispatchManager.appendLog("[${target.label}] 붙여넣기 완료")
                handler.postDelayed({ sendAfterPicklePaste(target, composerY) }, 650L)
            } else {
                val pasteX = windowBounds.left + dpToPx(56f)
                val pasteY = (composerY - dpToPx(50f)).coerceAtLeast(windowBounds.top + dpToPx(40f))
                tapCoordinate(pasteX, pasteY)
                PromptDispatchManager.appendLog("[${target.label}] 붙여넣기 좌표 터치 완료")
                handler.postDelayed({ sendAfterPicklePaste(target, composerY) }, 650L)
            }
        }, 1150L)
    }

    private fun findPasteMenuNode(): AccessibilityNodeInfo? {
        val windowList = windows ?: return null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        for (window in windowList) {
            val root = window.root ?: continue
            root.refresh()
            collectNodes(root, nodes)
        }
        return nodes.firstOrNull { node ->
            if (!node.isVisibleToUser || !node.isEnabled) return@firstOrNull false
            val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val label = text.ifEmpty { desc }
            if (label.isEmpty() || label.length > 20) return@firstOrNull false
            label == "붙여넣기" || label == "paste" ||
                label.contains("붙여넣기") || label.contains("paste")
        }
    }

    private fun findImeClipboardSuggestionNode(prompt: String): AccessibilityNodeInfo? {
        val prefix = prompt.trim().take(8).lowercase()
        if (prefix.isEmpty()) return null
        val windowList = windows ?: return null
        val imeRoot = windowList.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
        }?.root ?: return null
        imeRoot.refresh()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(imeRoot, nodes)
        return nodes.firstOrNull { node ->
            if (!node.isVisibleToUser || !node.isEnabled || !node.isClickable) return@firstOrNull false
            val text = node.text?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            text.contains(prefix) || desc.contains(prefix)
        }
    }

    private fun sendAfterPicklePaste(target: TargetApp, composerY: Float) {
        if (!PromptDispatchManager.isRunning) {
            cancelPending()
            return
        }

        val windowBounds = getPackageWindowBounds(target.packageName)
        val sendX = windowBounds.right - dpToPx(37f)
        val safeComposerY = composerY.coerceAtMost(windowBounds.bottom - dpToPx(72f))
        val composerBounds = Rect(
            windowBounds.left,
            (safeComposerY - dpToPx(28f)).toInt(),
            (sendX - dpToPx(36f)).toInt(),
            (safeComposerY + dpToPx(28f)).toInt()
        )
        val sendRoots = getRootsForPackage(target.packageName)
        val sentByNode = if (sendRoots.isNotEmpty()) {
            tryClickSendButton(
                target = target,
                roots = sendRoots,
                inputBounds = composerBounds,
                inputNode = null,
                minPositionalCenterX = windowBounds.right - dpToPx(60f)
            )
        } else {
            false
        }

        if (!sentByNode) {
            tapCoordinate(sendX, safeComposerY)
        }
        PromptDispatchManager.appendLog("[${target.label}] 전송 완료")
        handler.postDelayed({ startNextTarget() }, 1600L)
    }

    private fun longPressCoordinate(x: Float, y: Float, durationMs: Long = 650L): Boolean {
        val path = Path().apply {
            moveTo(x, y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun tapCoordinate(x: Float, y: Float): Boolean {
        val path = Path().apply {
            moveTo(x, y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun tapNode(node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        val rect = Rect().also { node.getBoundsInScreen(it) }
        if (rect.isEmpty) return false
        return tapCoordinate(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    private fun tapNodeOrClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 4) {
            if (parent.isClickable && parent.isEnabled &&
                parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                return true
            }
            parent = parent.parent
            depth++
        }
        return tapNode(node)
    }

    private fun getRootsForPackage(packageName: String): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        val activeRoot = rootInActiveWindow
        if (activeRoot != null && activeRoot.packageName?.toString() == packageName) {
            activeRoot.refresh()
            result.add(activeRoot)
        }
        val windowList = windows ?: return result
        val sortedWindows = windowList.sortedWith(
            compareByDescending<AccessibilityWindowInfo> { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .thenByDescending { it.isActive }
        )
        for (window in sortedWindows) {
            val root = window.root ?: continue
            if (root.packageName?.toString() == packageName) {
                root.refresh()
                if (result.none { it == root }) {
                    result.add(root)
                }
            }
        }
        return result
    }

    private fun findEditableInputNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { collectNodes(it, nodes) }

        fun isEditableCandidate(node: AccessibilityNodeInfo): Boolean {
            val className = node.className?.toString().orEmpty()
            val supportsSetText = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
            val hasInputType = node.inputType != InputType.TYPE_NULL
            return node.isEditable ||
                className.contains("EditText") ||
                className.contains("AutoCompleteTextView") ||
                supportsSetText ||
                hasInputType
        }

        // Pass 1: visible, enabled editable node (restores reliable behavior for Muse/Bird)
        val visibleMatch = nodes.filter { node ->
            if (!node.isVisibleToUser || !node.isEnabled) return@filter false
            if (!isEditableCandidate(node)) return@filter false
            val rect = Rect().also { node.getBoundsInScreen(it) }
            rect.width() >= 40 && rect.height() >= 24
        }.maxByOrNull { node ->
            val rect = Rect().also { node.getBoundsInScreen(it) }
            rect.bottom
        }
        if (visibleMatch != null) return visibleMatch

        // Pass 2: focused input node ONLY if it is actually editable
        for (root in roots) {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isEnabled && isEditableCandidate(focused)) {
                val rect = Rect().also { focused.getBoundsInScreen(it) }
                if (rect.width() >= 40 && rect.height() >= 20) {
                    return focused
                }
            }
        }

        // Pass 3: enabled editable node within screen bounds even if visibility flag is false
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        return nodes.filter { node ->
            if (!node.isEnabled || !isEditableCandidate(node)) return@filter false
            val rect = Rect().also { node.getBoundsInScreen(it) }
            rect.left >= 0 && rect.top >= 0 &&
                rect.right <= screenWidth && rect.bottom <= screenHeight &&
                rect.width() >= 40 && rect.height() >= 24
        }.maxByOrNull { node ->
            val rect = Rect().also { node.getBoundsInScreen(it) }
            rect.bottom
        }
    }

    private fun findComposerPlaceholderNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val screenHeight = resources.displayMetrics.heightPixels
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { collectNodes(it, nodes) }

        return nodes.filter { node ->
            if (!node.isVisibleToUser || !node.isEnabled) return@filter false
            val className = node.className?.toString().orEmpty()
            if (className.contains("Button", ignoreCase = true) ||
                className.contains("Tab", ignoreCase = true)
            ) {
                return@filter false
            }
            val text = nodeSearchableText(node)
            if (EXCLUDED_BUTTON_KEYWORDS.any { text.contains(it) }) return@filter false
            if (COMPOSER_HINT_KEYWORDS.none { text.contains(it) }) return@filter false

            val rect = Rect().also { node.getBoundsInScreen(it) }
            if (rect.bottom < (screenHeight * 0.60f) || rect.bottom > screenHeight - 24) {
                return@filter false
            }
            rect.width() >= 60 && rect.height() >= 20
        }.maxByOrNull { node ->
            val rect = Rect().also { node.getBoundsInScreen(it) }
            rect.bottom
        }
    }

    private fun describeBottomNodes(roots: List<AccessibilityNodeInfo>): String {
        if (roots.isEmpty()) return "roots=0"
        val screenHeight = resources.displayMetrics.heightPixels
        val bottomThreshold = screenHeight * 0.65f
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { collectNodes(it, nodes) }

        val summary = nodes.mapNotNull { node ->
            if (!node.isVisibleToUser) return@mapNotNull null
            val rect = Rect().also { node.getBoundsInScreen(it) }
            if (rect.bottom < bottomThreshold || rect.width() < 24 || rect.height() < 20) {
                return@mapNotNull null
            }
            val rawLabel = sequenceOf(
                node.text?.toString(),
                node.contentDescription?.toString(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString() else null
            ).mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.firstOrNull().orEmpty()
            val shortLabel = rawLabel.replace('\n', ' ').take(18)
            val hasInterestingFlag = node.isEditable || node.isClickable || shortLabel.isNotEmpty()
            if (!hasInterestingFlag) return@mapNotNull null

            val shortClass = node.className?.toString()?.substringAfterLast('.').orEmpty()
            val flags = buildString {
                if (node.isEditable) append("ed")
                if (node.isClickable) {
                    if (isNotEmpty()) append('/')
                    append("cl")
                }
            }
            val flagPart = if (flags.isNotEmpty()) "[$flags]" else ""
            val labelPart = if (shortLabel.isNotEmpty()) ":$shortLabel" else ""
            rect.bottom to "$shortClass$flagPart$labelPart"
        }.sortedByDescending { it.first }
            .map { it.second }
            .distinct()
            .take(4)
            .joinToString(", ")

        return summary.ifEmpty { "nodes=${nodes.size}" }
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
        val shouldReturn = PromptDispatchManager.returnAfterDone && !PromptDispatchManager.keepSplitScreen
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

        private const val PICKLE_PACKAGE_NAME = "com.pickle.client"

        private val BOTTOM_TAB_LABELS = setOf("채팅", "둘러보기", "연락처")
        private val BOTTOM_TAB_KEYWORDS = listOf(
            "채팅", "둘러보기", "연락처", "나의 피클", "보관함", "프로필", "내 정보", "my pickle", "profile", "explore"
        )

        private val SEND_KEYWORDS = listOf(
            "보내기", "전송", "send", "submit", "arrow_up", "ic_send", "btn_send", "send_button"
        )

        private val EXCLUDED_BUTTON_KEYWORDS = listOf(
            "음성", "마이크", "mic", "voice", "전화", "통화", "call", "phone", "영상", "video",
            "첨부", "사진", "카메라", "camera",
            "attach", "plus", "추가", "이미지", "image", "file", "파일", "갤러리"
        )

        private val COMPOSER_HINT_KEYWORDS = listOf(
            "메시지 보내기", "메시지를 보내",
            "메시지를 입력", "메시지 입력", "질문을 입력", "질문 입력", "내용을 입력",
            "물어보세요", "무엇이든 물어", "프롬프트",
            "ask anything", "type a message", "send a message", "enter a prompt", "message..."
        )

        fun triggerDispatch(initialDelayMs: Long = 0L) {
            val service = instance ?: run {
                PromptDispatchManager.stop("접근성 서비스가 연결되지 않았습니다.")
                return
            }
            service.handler.post {
                service.cancelPending()
                if (initialDelayMs > 0L) {
                    service.handler.postDelayed({ service.startNextTarget() }, initialDelayMs)
                } else {
                    service.startNextTarget()
                }
            }
        }

        fun cancelDispatch() {
            instance?.handler?.post {
                instance?.cancelPending()
            }
        }

        fun updateFloatingBubble(show: Boolean) {
            instance?.handler?.post {
                if (show) {
                    instance?.showFloatingBubble()
                } else {
                    instance?.hideFloatingBubble()
                }
            }
        }
    }
}

package com.aipromptsender.service

import com.aipromptsender.model.TargetApp
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

object PromptDispatchManager {

    interface Listener {
        fun onLogUpdated(logs: List<String>)
        fun onRunningStateChanged(isRunning: Boolean)
        fun onKeepSplitScreenChanged(enabled: Boolean)
    }

    private val queue = ArrayDeque<TargetApp>()
    private val logs = mutableListOf<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    @Volatile
    var currentPrompt: String = ""
        private set

    @Volatile
    var waitDelayMs: Long = 3000L
        private set

    @Volatile
    var returnAfterDone: Boolean = true
        private set

    @Volatile
    var keepSplitScreen: Boolean = false
        private set

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var isServiceConnected: Boolean = false

    @Volatile
    private var listener: Listener? = null

    fun setListener(listener: Listener?) {
        this.listener = listener
        listener?.onLogUpdated(getLogsSnapshot())
        listener?.onRunningStateChanged(isRunning)
    }

    @Synchronized
    fun startBatch(
        targets: List<TargetApp>,
        prompt: String,
        waitDelayMs: Long,
        returnAfterDone: Boolean,
        keepSplitScreen: Boolean = false
    ) {
        queue.clear()
        targets.forEach { queue.addLast(it) }
        currentPrompt = prompt
        this.waitDelayMs = waitDelayMs
        this.returnAfterDone = returnAfterDone
        this.keepSplitScreen = keepSplitScreen
        isRunning = queue.isNotEmpty()
        logs.clear()
        appendLog("전송 시작: 총 ${targets.size}개 앱" + if (keepSplitScreen) " (분할 화면 유지)" else "")
        listener?.onRunningStateChanged(isRunning)
    }

    @Synchronized
    fun clearLogs() {
        logs.clear()
        listener?.onLogUpdated(emptyList())
    }

    fun notifyKeepSplitScreenChanged(enabled: Boolean) {
        keepSplitScreen = enabled
        listener?.onKeepSplitScreenChanged(enabled)
    }

    @Synchronized
    fun nextTarget(): TargetApp? {
        if (!isRunning) return null
        return if (queue.isEmpty()) null else queue.removeFirst()
    }

    @Synchronized
    fun finishBatch() {
        queue.clear()
        isRunning = false
        appendLog("모든 작업이 완료되었습니다.")
        listener?.onRunningStateChanged(false)
    }

    @Synchronized
    fun stop(reason: String = "사용자에 의해 중지됨") {
        if (isRunning || queue.isNotEmpty()) {
            queue.clear()
            isRunning = false
            appendLog("중지됨: $reason")
            listener?.onRunningStateChanged(false)
        }
    }

    @Synchronized
    fun appendLog(message: String) {
        val timestamp = timeFormat.format(Date())
        logs.add("[$timestamp] $message")
        if (logs.size > 100) {
            logs.removeAt(0)
        }
        val snapshot = logs.toList()
        listener?.onLogUpdated(snapshot)
    }

    @Synchronized
    fun getLogsSnapshot(): List<String> = logs.toList()
}

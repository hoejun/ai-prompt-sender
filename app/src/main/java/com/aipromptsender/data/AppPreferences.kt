package com.aipromptsender.data

import android.content.Context
import com.aipromptsender.R
import com.aipromptsender.model.TargetApp
import org.json.JSONArray
import org.json.JSONObject

class AppPreferences(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadTargetApps(): MutableList<TargetApp> {
        val raw = prefs.getString(KEY_TARGET_APPS, null) ?: return defaultTargetApps()
        return try {
            val array = JSONArray(raw)
            val list = mutableListOf<TargetApp>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    TargetApp(
                        id = obj.optString("id"),
                        label = obj.optString("label"),
                        packageName = obj.optString("packageName", ""),
                        enabled = obj.optBoolean("enabled", true),
                        customSendKeyword = obj.optString("customSendKeyword", ""),
                        isCustom = obj.optBoolean("isCustom", false),
                        sendMode = obj.optString("sendMode", TargetApp.SEND_MODE_AUTO)
                    )
                )
            }
            if (list.isEmpty()) defaultTargetApps() else list
        } catch (_: Exception) {
            defaultTargetApps()
        }
    }

    fun saveTargetApps(apps: List<TargetApp>) {
        val array = JSONArray()
        apps.forEach { app ->
            val obj = JSONObject().apply {
                put("id", app.id)
                put("label", app.label)
                put("packageName", app.packageName)
                put("enabled", app.enabled)
                put("customSendKeyword", app.customSendKeyword)
                put("isCustom", app.isCustom)
                put("sendMode", app.sendMode)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_TARGET_APPS, array.toString()).apply()
    }

    var safetySuffixEnabled: Boolean
        get() = prefs.getBoolean(KEY_SAFETY_SUFFIX_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_SAFETY_SUFFIX_ENABLED, value).apply()

    var safetySuffixText: String
        get() = prefs.getString(
            KEY_SAFETY_SUFFIX_TEXT,
            context.getString(R.string.safety_suffix_default)
        ) ?: context.getString(R.string.safety_suffix_default)
        set(value) = prefs.edit().putString(KEY_SAFETY_SUFFIX_TEXT, value).apply()

    var waitDelayMs: Long
        get() = prefs.getLong(KEY_WAIT_DELAY_MS, 3000L)
        set(value) = prefs.edit().putLong(KEY_WAIT_DELAY_MS, value).apply()

    var returnAfterDone: Boolean
        get() = prefs.getBoolean(KEY_RETURN_AFTER_DONE, true)
        set(value) = prefs.edit().putBoolean(KEY_RETURN_AFTER_DONE, value).apply()

    var keepSplitScreen: Boolean
        get() = prefs.getBoolean(KEY_KEEP_SPLIT_SCREEN, false)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_SPLIT_SCREEN, value).apply()

    var floatingBubbleEnabled: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_BUBBLE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_FLOATING_BUBBLE_ENABLED, value).apply()

    var copyToClipboard: Boolean
        get() = prefs.getBoolean(KEY_COPY_TO_CLIPBOARD, true)
        set(value) = prefs.edit().putBoolean(KEY_COPY_TO_CLIPBOARD, value).apply()

    var lastPrompt: String
        get() = prefs.getString(KEY_LAST_PROMPT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_PROMPT, value).apply()

    private fun defaultTargetApps(): MutableList<TargetApp> {
        return mutableListOf(
            TargetApp(id = "muse", label = "뮤즈 (Muse)", isCustom = false),
            TargetApp(id = "pickle", label = "피클 (Pickle)", isCustom = false),
            TargetApp(id = "bird", label = "버드 (Bird)", isCustom = false)
        )
    }

    companion object {
        private const val PREFS_NAME = "ai_prompt_sender_prefs"
        private const val KEY_TARGET_APPS = "target_apps_json"
        private const val KEY_SAFETY_SUFFIX_ENABLED = "safety_suffix_enabled"
        private const val KEY_SAFETY_SUFFIX_TEXT = "safety_suffix_text"
        private const val KEY_WAIT_DELAY_MS = "wait_delay_ms"
        private const val KEY_RETURN_AFTER_DONE = "return_after_done"
        private const val KEY_KEEP_SPLIT_SCREEN = "keep_split_screen"
        private const val KEY_FLOATING_BUBBLE_ENABLED = "floating_bubble_enabled"
        private const val KEY_COPY_TO_CLIPBOARD = "copy_to_clipboard"
        private const val KEY_LAST_PROMPT = "last_prompt"
    }
}

package com.aipromptsender.model

data class TargetApp(
    val id: String,
    val label: String,
    val packageName: String = "",
    val enabled: Boolean = true,
    val customSendKeyword: String = "",
    val isCustom: Boolean = false,
    val sendMode: String = SEND_MODE_AUTO
) {
    companion object {
        const val SEND_MODE_AUTO = "auto"
        const val SEND_MODE_ACCESSIBILITY = "accessibility"
        const val SEND_MODE_SHARE = "share"
    }
}

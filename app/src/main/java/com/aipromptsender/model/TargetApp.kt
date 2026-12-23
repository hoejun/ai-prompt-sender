package com.aipromptsender.model

data class TargetApp(
    val id: String,
    val label: String,
    val packageName: String = "",
    val enabled: Boolean = true,
    val customSendKeyword: String = "",
    val isCustom: Boolean = false
)

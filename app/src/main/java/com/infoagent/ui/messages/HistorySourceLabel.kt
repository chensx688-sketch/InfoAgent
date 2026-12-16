package com.infoagent.ui.messages

internal fun historySourceLabel(appSource: String?, origin: String?): String = when {
    origin == "paste" -> "粘贴导入"
    origin != "notification" -> "来源未核实"
    appSource == "wechat" -> "微信通知"
    appSource == "qq" -> "QQ 通知"
    else -> "未知应用通知"
}

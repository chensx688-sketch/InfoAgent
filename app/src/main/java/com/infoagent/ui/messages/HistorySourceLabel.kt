package com.infoagent.ui.messages

internal fun historySourceLabel(appSource: String?, origin: String?): String = when {
    origin == "paste" -> "粘贴导入"
    origin == "backup_notification" && appSource == "wechat" -> "微信 · 备份记录，仅本地"
    origin == "backup_notification" && appSource == "qq" -> "QQ · 备份记录，仅本地"
    origin == "backup" || origin == "backup_notification" -> "备份记录，仅本地"
    origin != "notification" -> "来源未核实"
    appSource == "wechat" -> "微信通知"
    appSource == "qq" -> "QQ 通知"
    else -> "未知应用通知"
}

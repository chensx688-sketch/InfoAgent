package com.infoagent.enrich

data class SearchResult(val line: String? = null, val error: String? = null) {
    val ok: Boolean get() = !line.isNullOrBlank()
}

/** 把 HTTP/网络异常翻译成用户能看懂、能据此改配置的短句 */
internal fun describeHttp(code: Int): String = when (code) {
    401, 403 -> "key 无效或无权限（HTTP $code）"
    404 -> "接口地址不对（HTTP 404）"
    429 -> "请求太频繁/额度用尽（HTTP 429）"
    else -> "接口返回 HTTP $code"
}

internal fun describeThrowable(e: Throwable): String = when (e) {
    is java.net.SocketTimeoutException -> "请求超时"
    is java.net.UnknownHostException -> "域名解析失败"
    is java.io.IOException -> "网络异常：${e.message?.take(40) ?: "IO"}"
    else -> e.message?.take(60) ?: e.javaClass.simpleName
}
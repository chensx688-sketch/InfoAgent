package com.infoagent.cloud

import android.content.Context

/**
 * OTA 源健康记忆：记住“上次成功的源”，并给失败源 30 分钟冷却。
 *
 * 目的：国内直连 github.com 经常要等 8~16 秒超时；第二次开始应优先命中上次成功的源。
 * 用 SharedPreferences 而非内存：进程被杀/每天检查也能延续。
 */
object SourceHealth {

    private const val PREFS = "ota_sources"
    private const val COOL_MS = 30 * 60_000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 排序规则：
     * 1. 未冷却的在前；冷却中的排最后（顺序稳定，冷却内仍会试，只是最后试）；
     * 2. 未冷却的里面，上次成功的排第一。
     */
    fun order(ctx: Context, urls: List<String>, kind: String): List<String> {
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        val lastGood = p.getString("last:$kind", "").orEmpty()
        return urls.map { it.trim() }
            .filter { it.startsWith("http") }
            .distinct()
            .sortedWith(
                compareBy<String>(
                    { if (p.getLong("cool:$kind:$it", 0L) > now) 1 else 0 },
                    { if (it == lastGood) 0 else 1 },
                ),
            )
    }

    fun markOk(ctx: Context, url: String, kind: String) {
        prefs(ctx).edit()
            .putString("last:$kind", url)
            .remove("cool:$kind:$url")
            .apply()
    }

    fun markFail(ctx: Context, url: String, kind: String) {
        prefs(ctx).edit()
            .putLong("cool:$kind:$url", System.currentTimeMillis() + COOL_MS)
            .apply()
    }
}
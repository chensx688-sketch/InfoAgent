package com.infoagent.enrich

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 和风天气（QWeather）客户端：城市解析 → 实况 → 逐日预报 → 生活指数。
 *
 * 兼容两种 API Host：
 * - 老接口：devapi.qweather.com / api.qweather.com（另配 geoapi.qweather.com 做城市查询）
 * - 2024 后的账号专属 Host：xxxxxx.re.qweatherapi.com（城市查询与数据同一 Host）
 *
 * 只取「能直接影响今天决策」的字段：温度区间、天气现象、风、降水概率、穿衣/紫外线/雨伞指数。
 * 湿度气压这些不取——简报里多一行没用信息，就多一行噪音。
 */
class QWeatherClient(private val http: OkHttpClient = shared()) {

    companion object {
        fun shared(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()

        private val KEEP_INDICES = setOf("穿衣", "紫外线", "雨伞", "舒适度", "交通", "旅游", "运动", "过敏")
    }

    /** 城市名 → 和风 LocationID（失败返回 null，不抛给上层） */
    fun cityId(cfg: EnrichConfig, city: String): String? = cityIdDetailed(cfg, city).first

    private fun cityIdDetailed(cfg: EnrichConfig, city: String): Pair<String?, String?> {
        val url = cityLookupUrl(cfg.weatherHost, city, cfg.weatherKey)
        val (json, httpErr) = request(url)
        if (json == null) return null to (httpErr ?: "城市查询失败")
        val code = json.optString("code")
        if (code != "200") {
            return null to when (code) {
                "401", "403" -> "天气 key 无效或无权限（code=$code）"
                "404" -> "没查到城市「$city」（code=404）"
                "429" -> "天气接口限流（code=429）"
                else -> "城市查询失败（code=$code）"
            }
        }
        val arr = json.optJSONArray("location") ?: return null to "城市查询返回格式异常"
        if (arr.length() == 0) return null to "没查到城市「$city」"
        val first = arr.optJSONObject(0) ?: return null to "城市查询返回格式异常"
        return first.optString("id").takeIf { it.isNotBlank() } to null
    }

    /**
     * 城市查询地址（P0-1）：`/geo` 前缀不是所有 host 都有。
     * - 新账号专属 host（*.re.qweatherapi.com）：/geo/v2/city/lookup
     * - 老 host（devapi / api.qweather.com）：换成 geoapi 且路径是 /v2/city/lookup（没有 /geo）
     * - 用户填了完整 URL（自建代理/Mock）：原样作为 base，拼 /v2/city/lookup
     */
    internal fun cityLookupUrl(host: String, city: String, key: String): String {
        val h = host.trim().trimEnd('/')
        val fullUrl = h.startsWith("http://") || h.startsWith("https://")
        val isLegacy = h.contains("devapi") || h.contains("api.qweather.com")
        val origin = when {
            fullUrl -> h
            isLegacy -> "https://geoapi.qweather.com"
            else -> "https://$h"
        }
        val path = when {
            fullUrl -> "/v2/city/lookup"
            isLegacy -> "/v2/city/lookup"
            else -> "/geo/v2/city/lookup"
        }
        return "$origin$path?location=${enc(city)}&key=${enc(key)}&lang=zh"
    }

    /** 实况 + 目标日预报 + 生活指数，全部拼成可直接引用的句子 */
    fun facts(cfg: EnrichConfig, place: PlaceQuery): List<String> = factsDetailed(cfg, place).lines

    /** 同 [facts]，但失败时带回可读原因（P1-4） */
    fun factsDetailed(cfg: EnrichConfig, place: PlaceQuery): WeatherResult {
        val (id, cityErr) = cityIdDetailed(cfg, place.city)
        if (id == null) return WeatherResult(error = cityErr ?: "没查到城市「${place.city}」")
        val base = base(cfg.weatherHost)
        val out = mutableListOf<String>()
        val label = place.city.ifBlank { "当地" }
        var firstError: String? = null

        fun fetch(pathQuery: String): JSONObject? {
            val (json, httpErr) = request("$base$pathQuery")
            if (json == null) {
                if (firstError == null) firstError = httpErr ?: "天气接口请求失败"
                return null
            }
            val code = json.optString("code")
            if (code.isNotBlank() && code != "200") {
                if (firstError == null) {
                    firstError = when (code) {
                        "401", "403" -> "天气 key 无效或无权限（code=$code）"
                        "429" -> "天气接口限流（code=429）"
                        else -> "天气接口返回 code=$code"
                    }
                }
                return null
            }
            return json
        }

        // 实况
        fetch("/v7/weather/now?location=$id&key=${enc(cfg.weatherKey)}&lang=zh&unit=m")
            ?.optJSONObject("now")
            ?.let { now ->
                val text = now.optString("text")
                val temp = now.optString("temp")
                val feel = now.optString("feelsLike")
                val wind = now.optString("windDir") + " " + now.optString("windScale") + " 级"
                if (temp.isNotBlank()) {
                    out.add("$label 实况：$text ${temp}℃" + (if (feel.isNotBlank() && feel != temp) "（体感 $feel℃）" else "") + "，$wind")
                }
            }

        // 目标日预报（3 天窗内才取得到）
        fetch("/v7/weather/3d?location=$id&key=${enc(cfg.weatherKey)}&lang=zh&unit=m")
            ?.optJSONArray("daily")
            ?.let { daily ->
                val target = place.date
                for (i in 0 until daily.length()) {
                    val d = daily.optJSONObject(i) ?: continue
                    if (d.optString("fxDate") != target) continue
                    val sb = StringBuilder()
                    sb.append("$target $label：")
                    sb.append(d.optString("textDay"))
                    if (d.optString("textNight").isNotBlank() && d.optString("textNight") != d.optString("textDay")) {
                        sb.append("转").append(d.optString("textNight"))
                    }
                    sb.append("，").append(d.optString("tempMin")).append("~").append(d.optString("tempMax")).append("℃")
                    val wind = d.optString("windDirDay") + " " + d.optString("windScaleDay") + " 级"
                    if (wind.isNotBlank()) sb.append("，").append(wind)
                    val pop = d.optString("precip")
                    if (d.optString("pop").isNotBlank()) sb.append("，降水概率 ").append(d.optString("pop")).append("%")
                    if (pop.isNotBlank() && pop != "0.0" && pop != "0") sb.append("（预计降水 ").append(pop).append("mm）")
                    out.add(sb.toString())
                    break
                }
            }

        // 生活指数：只留与出行/穿衣相关的几项
        fetch("/v7/indices/1d?type=0&location=$id&key=${enc(cfg.weatherKey)}&lang=zh")
            ?.optJSONArray("daily")
            ?.let { arr ->
                for (i in 0 until arr.length()) {
                    val it2 = arr.optJSONObject(i) ?: continue
                    val name = it2.optString("name")
                    if (name !in KEEP_INDICES) continue
                    val category = it2.optString("category")
                    val text = it2.optString("text").take(60)
                    if (category.isBlank()) continue
                    out.add("$label $name 指数：" + category + if (text.isNotBlank()) "（$text）" else "")
                }
            }
        return WeatherResult(
            lines = out,
            error = if (out.isEmpty()) firstError ?: "没有查到天气数据" else null,
        )
    }

    /** 允许直接写完整地址（自建代理/MockWebServer）；否则按 https 拼 */
    private fun base(host: String): String {
        val h = host.trim().trimEnd('/')
        return if (h.startsWith("http://") || h.startsWith("https://")) h else "https://$h"
    }

    /** 返回 (json, 可读错误)；HTTP 非 2xx/超时/解析失败都不再静默成 null */
    private fun request(url: String): Pair<JSONObject?, String?> = try {
        http.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                Pair(null, describeHttp(resp.code))
            } else {
                val body = resp.body?.string().orEmpty()
                when {
                    body.isBlank() -> Pair(null, "接口返回空响应")
                    else -> {
                        val json = runCatching { JSONObject(body) }.getOrNull()
                        if (json == null) Pair(null, "接口返回不是 JSON") else Pair(json, null)
                    }
                }
            }
        }
    } catch (e: Exception) {
        Pair(null, describeThrowable(e))
    }

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
}
package com.jiwenhui.aibofanquery

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.regex.Pattern

data class FanQueryResult(
    val uid: String,
    val nickname: String,
    val uniqueId: String,
    val secUid: String,
    val isMember: Boolean,
    val level: Int?,
    val clubName: String,
    val joinedDays: Int?,
    val consecutiveSignDays: Int?,
    val lightMedalCount: Int?,
    val badgeStatus: Int?,
    val payLevel: Int?,
    val totalDiamonds: String?,
    val checkedAtMillis: Long
)

data class UserLookup(
    val uid: String,
    val nickname: String,
    val uniqueId: String,
    val secUid: String,
    val payLevel: Int?,
    val totalDiamonds: String?
)

class QueryException(message: String, cause: Throwable? = null) : Exception(message, cause)

object DouyinApi {
    const val ANCHOR_NAME = "旭旭宝宝"
    const val ANCHOR_DOUYIN_ID = "renyixu1989"
    private const val ANCHOR_UID = "74810581616"

    private const val BASE_FANDOM = "https://fandom.starplaylet.com"
    private const val BASE_WEBCAST = "https://webcast.amemv.com"
    private const val UA =
        "com.ss.android.ugc.aweme/400601 (Linux; U; Android 11; zh_CN; Pixel 2 XL; Build/RP1A.201005.004.A1)"
    private val secUidPattern = Pattern.compile("MS4wLjAB[A-Za-z0-9_-]{30,}")
    private val shortLinkPattern = Pattern.compile("https?://v\\.douyin\\.com/[A-Za-z0-9_.-]+/?", Pattern.CASE_INSENSITIVE)

    fun extractSecUid(text: String): String? {
        val matcher = secUidPattern.matcher(text)
        return if (matcher.find()) matcher.group() else null
    }

    fun isDirectUid(text: String): Boolean =
        text.trim().matches(Regex("[0-9]{6,20}"))

    fun isDouyinHandle(text: String): Boolean =
        text.trim().matches(Regex("[A-Za-z0-9._-]{4,30}"))

    fun resolveShortLink(text: String): String? {
        val matcher = shortLinkPattern.matcher(text)
        if (!matcher.find()) return null
        val connection = (URL(matcher.group()).openConnection() as HttpURLConnection)
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
        try {
            connection.responseCode
            val location = connection.getHeaderField("Location").orEmpty()
            return extractSecUid(location)
        } finally {
            connection.disconnect()
        }
    }

    fun queryByUid(uidText: String, token: String): FanQueryResult {
        val uid = uidText.trim()
        if (!isDirectUid(uid)) {
            throw QueryException("请输入 6–20 位数字 UID，或粘贴用户主页/分享链接。")
        }
        val profile = fetchUserLookup(uid, token)
        return queryMembership(profile, token)
    }

    fun queryBySecUid(secUid: String, token: String): FanQueryResult {
        val profileJson = fetchLegacyProfile(secUid)
        val uid = firstNonBlank(
            profileJson.optString("uid"),
            profileJson.optString("id_str"),
            profileJson.optString("user_id"),
            profileJson.optString("id")
        )
        if (!isDirectUid(uid)) {
            throw QueryException(
                "已识别该用户主页，但抖音公开资料接口没有返回可用于粉丝团查询的数字 UID。请改填该用户的数字 UID；不能把主页解析失败当成未加入粉丝团。"
            )
        }
        val base = fetchUserLookup(uid, token)
        val merged = base.copy(
            nickname = profileJson.optString("nickname").ifBlank { base.nickname },
            uniqueId = profileJson.optString("unique_id").ifBlank { base.uniqueId },
            secUid = profileJson.optString("sec_uid").ifBlank { secUid }
        )
        return queryMembership(merged, token)
    }

    fun queryByHandle(handle: String, token: String): FanQueryResult {
        val value = handle.trim().removePrefix("@")
        if (!isDouyinHandle(value)) {
            throw QueryException("抖音号格式不正确。请复制完整主页链接，或填写数字 UID。")
        }
        // This legacy endpoint is attempted as a convenience only. It is not
        // assumed to resolve every unique_id; exact identity confirmation is
        // required before any membership result can be stated.
        val profile = try {
            fetchLegacyProfileByUniqueId(value)
        } catch (e: Exception) {
            throw QueryException(
                "当前抖音号无法通过公开资料接口唯一解析。请在抖音中打开该账号，复制主页分享链接或使用数字 UID。"
            )
        }
        val uid = firstNonBlank(
            profile.optString("uid"),
            profile.optString("id_str"),
            profile.optString("user_id"),
            profile.optString("id")
        )
        if (!isDirectUid(uid)) {
            throw QueryException(
                "已找到主页资料，但资料接口未返回数字 UID。请粘贴该用户的数字 UID 或主页分享链接。"
            )
        }
        val base = fetchUserLookup(uid, token)
        val merged = base.copy(
            nickname = profile.optString("nickname").ifBlank { base.nickname },
            uniqueId = profile.optString("unique_id").ifBlank { value },
            secUid = profile.optString("sec_uid").ifBlank { base.secUid }
        )
        return queryMembership(merged, token)
    }

    private fun queryMembership(profile: UserLookup, token: String): FanQueryResult {
        val calendar = getJson(
            "$BASE_FANDOM/ent/fandom/user/calendar/?${queryParams(mapOf(
                "business_id" to ANCHOR_UID,
                "business_type" to "4"
            ))}",
            token,
            "fandom.starplaylet.com"
        )
        val calendarCode = calendar.optInt("status_code", -1)
        if (calendarCode != 0) {
            throw statusException(calendarCode, calendar.optString("status_msg"))
        }
        val fandomId = calendar.optString("fandom_id")
        if (fandomId.isBlank()) {
            throw QueryException("旭旭宝宝粉丝团 ID 未能从抖音接口取得，暂时无法判断。")
        }

        val response = getJson(
            "$BASE_FANDOM/ent/fandom/personal/meta/?${queryParams(mapOf(
                "fandom_id" to fandomId,
                "target_user_id" to profile.uid
            ))}",
            token,
            "fandom.starplaylet.com"
        )
        val code = response.optInt("status_code", -1)
        if (code != 0) throw statusException(code, response.optString("status_msg"))

        val meta = response.optJSONObject("personal_fandom_meta") ?: JSONObject()
        val badge = response.optJSONObject("live_fans_club_badge")
        val joinedDays = meta.optIntOrNull("joined_days")
        val signDays = meta.optIntOrNull("continues_sign_days")
        val medalCount = meta.optIntOrNull("light_medal_cnt")
        val badgeStatus = badge?.optIntOrNull("fans_badge_status")
        val level = badge?.optIntOrNull("level")
        val clubName = badge?.optString("club_name").orEmpty()

        // Mirrors the researched read-only query implementation:
        // membership may be represented by joined_days, medal records or badge status.
        val member = (joinedDays ?: 0) > 0 ||
            (medalCount ?: 0) > 0 ||
            (badgeStatus ?: 0) > 0

        return FanQueryResult(
            uid = profile.uid,
            nickname = meta.optString("nick_name").ifBlank { profile.nickname.ifBlank { "抖音用户" } },
            uniqueId = profile.uniqueId,
            secUid = profile.secUid,
            isMember = member,
            level = level,
            clubName = clubName,
            joinedDays = joinedDays,
            consecutiveSignDays = signDays,
            lightMedalCount = medalCount,
            badgeStatus = badgeStatus,
            payLevel = profile.payLevel,
            totalDiamonds = profile.totalDiamonds,
            checkedAtMillis = System.currentTimeMillis()
        )
    }

    private fun fetchUserLookup(uid: String, token: String): UserLookup {
        // Pay-grade/profile fields are optional enrichment. Do not let a failure
        // here prevent the independent fan-club membership endpoint from running.
        return try {
            val json = getJson(
                payGradeUrl(uid),
                token,
                "fandom.starplaylet.com"
            )
            if (json.optInt("status_code", -1) != 0) {
                return UserLookup(uid, "", "", "", null, null)
            }
            val data = json.optJSONObject("data") ?: json
            val user = data.optJSONObject("user")
                ?: if (data.has("id") || data.has("id_str")) data else JSONObject()
            if (user.length() == 0) {
                UserLookup(uid, "", "", "", null, null)
            } else {
                val grade = user.optJSONObject("pay_grade") ?: JSONObject()
                val uidValue = firstNonBlank(user.optString("id_str"), user.optString("id"), uid)
                UserLookup(
                    uid = uidValue,
                    nickname = user.optString("nickname"),
                    uniqueId = user.optString("unique_id"),
                    secUid = user.optString("sec_uid"),
                    payLevel = grade.optIntOrNull("level"),
                    totalDiamonds = grade.optLongString("total_diamond_count")
                )
            }
        } catch (_: Exception) {
            UserLookup(uid, "", "", "", null, null)
        }
    }

    private fun fetchLegacyProfile(secUid: String): JSONObject {
        val url = "https://www.iesdouyin.com/web/api/v2/user/info/?sec_uid=${urlEncode(secUid)}"
        val response = getPlainJson(url)
        if (response.optInt("status_code", -1) != 0) {
            throw QueryException("抖音用户资料解析失败，可能是主页限制访问或链接已经失效。")
        }
        return response.optJSONObject("user_info")
            ?: throw QueryException("抖音用户资料接口没有返回用户信息。")
    }

    private fun fetchLegacyProfileByUniqueId(uniqueId: String): JSONObject {
        val url = "https://www.iesdouyin.com/web/api/v2/user/info/?unique_id=${urlEncode(uniqueId)}"
        val response = getPlainJson(url)
        if (response.optInt("status_code", -1) != 0) {
            throw QueryException("抖音号资料解析接口未返回有效用户。")
        }
        return response.optJSONObject("user_info")
            ?: throw QueryException("抖音号资料接口没有返回用户信息。")
    }

    private fun getJson(url: String, token: String, originHost: String): JSONObject {
        if (token.isBlank()) throw QueryException("还没有配置抖音查询凭证。")
        return requestJson(url) { connection ->
            connection.setRequestProperty("User-Agent", UA)
            connection.setRequestProperty("X-Tt-Token", token)
            connection.setRequestProperty("sdk-version", "2")
            connection.setRequestProperty("x-tt-ttnet-origin-host", originHost)
            connection.setRequestProperty("Accept", "application/json")
        }
    }

    private fun getPlainJson(url: String): JSONObject =
        requestJson(url) { connection ->
            connection.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 16; Mobile) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
            )
            connection.setRequestProperty("Accept", "application/json, text/plain, */*")
        }

    private inline fun requestJson(
        url: String,
        configure: (HttpURLConnection) -> Unit
    ): JSONObject {
        val connection = (URL(url).openConnection() as HttpURLConnection)
        connection.connectTimeout = 12_000
        connection.readTimeout = 18_000
        connection.requestMethod = "GET"
        connection.instanceFollowRedirects = true
        try {
            configure(connection)
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw QueryException("抖音接口 HTTP $code：${body.take(100)}")
            }
            return try {
                JSONObject(body)
            } catch (e: Exception) {
                throw QueryException("抖音接口返回内容无法识别，可能遇到风控或登录失效。", e)
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun payGradeUrl(uid: String): String =
        "$BASE_WEBCAST/webcast/user/?${queryParams(mapOf(
            "target_uid" to uid,
            "user_open_id" to uid,
            "packed_level" to "2",
            "with_host_info" to "0"
        ))}"

    private fun queryParams(extra: Map<String, String>): String {
        val values = linkedMapOf(
            "aid" to "1128",
            "app_name" to "aweme",
            "version_code" to "400600",
            "device_platform" to "android",
            "device_type" to "Pixel 2 XL",
            "device_brand" to "google",
            "os_version" to "11",
            "os_api" to "30",
            "channel" to "huawei_1128_64",
            "device_id" to "5967213509056",
            "iid" to "1765185923070852",
            "cdid" to "61eafaf6-6a6b-4423-bf00-bfa1b53b1fb5",
            "ac" to "wifi",
            "os" to "android",
            "ssmix" to "a",
            "language" to "zh",
            "manifest_version_code" to "400601",
            "resolution" to "1440*2712",
            "dpi" to "560",
            "update_version_code" to "40609900",
            "package" to "com.ss.android.ugc.aweme",
            "first_launch_timestamp" to "0",
            "cpu_support64" to "true",
            "host_abi" to "arm64-v8a",
            "is_guest_mode" to "0",
            "app_type" to "normal",
            "minor_status" to "0",
            "appTheme" to "light",
            "is_android_pad" to "0",
            "is_android_fold" to "0",
            "ts" to (System.currentTimeMillis() / 1000L).toString()
        )
        values.putAll(extra)
        return values.entries.joinToString("&") { (key, value) ->
            "${urlEncode(key)}=${urlEncode(value)}"
        }
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun firstNonBlank(vararg values: String): String =
        values.firstOrNull { it.isNotBlank() && it != "null" }.orEmpty()

    private fun statusException(code: Int, statusMessage: String): QueryException {
        val detail = statusMessage.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
        return when (code) {
            8, 20003 -> QueryException("抖音登录凭证已失效或处于游客态，请更新本机凭证。")
            20001 -> QueryException("抖音接口暂未识别该用户 UID，请检查是否误填了主页短号。")
            else -> QueryException("抖音接口返回状态码 $code$detail，不能据此判断是否加入粉丝团。")
        }
    }
}

private fun JSONObject.optIntOrNull(key: String): Int? =
    if (!has(key) || isNull(key)) null else optInt(key)

private fun JSONObject.optLongString(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key)

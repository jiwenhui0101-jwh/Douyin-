package com.jiwenhui.aibofanquery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

/**
 * 运行于抖音进程内的本地只读查询桥。
 *
 * 安全边界：
 * - 仅绑定 127.0.0.1；
 * - 必须先由爱播 APK 显式发送随机配对密钥；
 * - 登录 token 只在此对象的进程内存中短暂保留；
 * - IPC 只返回用户资料/查询结果，不返回 token；
 * - 只调用 GET 查询接口，不执行关注、私信、签到、送礼等写操作。
 */
object HostFanQueryBridge {
    const val ACTION_PAIR = "com.jiwenhui.aibofanquery.action.PAIR_LOCAL_BRIDGE"
    const val PORT = 19462
    private const val DOUYIN_PACKAGE = "com.ss.android.ugc.aweme"
    private const val BASE_FANDOM = "https://fandom.starplaylet.com"
    private const val BASE_WEBCAST = "https://webcast.amemv.com"
    private const val USER_SEARCH_PATH = "/aweme/v1/discover/search/"
    private const val SEARCH_API_CLASS = "com.ss.android.ugc.aweme.discover.api.SearchApi\$RealApi"
    private const val UA =
        "com.ss.android.ugc.aweme/400601 (Linux; U; Android 11; zh_CN; Pixel 2 XL; Build/RP1A.201005.004.A1)"

    private val secUidPattern = Pattern.compile("MS4wLjAB[A-Za-z0-9_-]{25,}")
    private val shortUrlPattern = Pattern.compile("https?://v\\.douyin\\.com/[A-Za-z0-9_.-]+/?", Pattern.CASE_INSENSITIVE)
    private val urlPattern = Pattern.compile("https?://[^\\s<>\\\"']+", Pattern.CASE_INSENSITIVE)
    private val worker = Executors.newCachedThreadPool { r ->
        Thread(r, "AiboFanQueryWorker").apply { isDaemon = true }
    }
    private val started = AtomicBoolean(false)

    @Volatile private var pairedSecret: String? = null
    @Volatile private var captureEnabled = false
    @Volatile private var capturedToken: String? = null
    @Volatile private var capturedAt = 0L
    @Volatile private var hostLoader: ClassLoader? = null
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var anchorUidCache: String? = null

    private val deviceParams = linkedMapOf(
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
        "is_android_fold" to "0"
    )

    fun start(context: Context, loader: ClassLoader) {
        hostLoader = loader
        if (!started.compareAndSet(false, true)) return
        registerPairReceiver(context)
        worker.execute { runServer() }
    }

    fun captureEnabled(): Boolean = captureEnabled

    private fun registerPairReceiver(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val secret = intent?.getStringExtra("pair_secret").orEmpty()
                if (secret.length in 32..128) {
                    pairedSecret = secret
                    captureEnabled = true
                }
            }
        }
        val filter = IntentFilter(ACTION_PAIR)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
    }

    fun observeRequest(request: Any) {
        if (!captureEnabled) return
        val urlObject = runCatching {
            request.javaClass.getMethod("url").invoke(request)
        }.getOrNull() ?: return
        val host = runCatching {
            urlObject.javaClass.getMethod("host").invoke(urlObject).toString()
        }.getOrNull().orEmpty().lowercase()
        if (host != "fandom.starplaylet.com" && host != "webcast.amemv.com") return

        val headers = runCatching {
            request.javaClass.getMethod("headers").invoke(request)
        }.getOrNull() ?: return
        val token = runCatching {
            headers.javaClass.getMethod("get", String::class.java)
                .invoke(headers, "X-Tt-Token") as? String
        }.getOrNull().orEmpty()
        if (token.length >= 40 && token.length <= 4096) {
            capturedToken = token
            capturedAt = System.currentTimeMillis()
        }
    }

    private fun runServer() {
        val server = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 12)
            }
        }.getOrNull() ?: run {
            started.set(false)
            return
        }
        listener = server
        while (!server.isClosed) {
            val client = runCatching { server.accept() }.getOrNull() ?: break
            worker.execute { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 90_000
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(client.getOutputStream(), Charsets.UTF_8))
            val line = reader.readLine()?.take(16_384) ?: return
            val response = try {
                handleMessage(JSONObject(line))
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.message ?: "本机桥接请求失败")
            }
            writer.write(response.toString())
            writer.newLine()
            writer.flush()
        }
    }

    private fun handleMessage(message: JSONObject): JSONObject {
        val supplied = message.optString("secret")
        val expected = pairedSecret.orEmpty()
        if (expected.isBlank() || !constantTimeEquals(supplied, expected)) {
            return JSONObject().put("ok", false).put("error", "本机配对未完成，请重新连接抖音。")
        }
        return when (message.optString("op")) {
            "status" -> JSONObject()
                .put("ok", true)
                .put("paired", true)
                .put("captureActive", captureEnabled)
                .put("tokenReady", !capturedToken.isNullOrBlank())
                .put("capturedAgoSeconds", if (capturedAt > 0) ((System.currentTimeMillis() - capturedAt) / 1000L) else JSONObject.NULL)
            "query" -> {
                val token = capturedToken.orEmpty()
                if (token.isBlank()) {
                    JSONObject().put("ok", false).put(
                        "error",
                        "还没有捕获到登录态。请保持抖音登录，在抖音内打开任意粉丝团/灯牌页面后，返回爱播点刷新连接。"
                    )
                } else {
                    queryFanClub(message.optString("input"), token)
                }
            }
            else -> JSONObject().put("ok", false).put("error", "未知的本机桥接指令。")
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        return java.security.MessageDigest.isEqual(
            a.toByteArray(Charsets.UTF_8),
            b.toByteArray(Charsets.UTF_8)
        )
    }

    private data class UserIdentity(
        val uid: String,
        val nickname: String,
        val uniqueId: String,
        val secUid: String
    )

    private fun queryFanClub(rawInput: String, token: String): JSONObject {
        val loader = hostLoader ?: throw IllegalStateException("抖音进程尚未就绪，请重新打开抖音。")
        val identity = resolveIdentity(rawInput, token, loader)
        val anchorUid = resolveAnchorUid(token, loader)
        val calendar = requestDouyinJson(
            "$BASE_FANDOM/ent/fandom/user/calendar/?${queryParams(mapOf(
                "business_id" to anchorUid,
                "business_type" to "4"
            ))}",
            token,
            "fandom.starplaylet.com"
        )
        val calendarCode = calendar.optInt("status_code", -1)
        if (calendarCode != 0) {
            throw IllegalStateException("取得旭旭宝宝粉丝团信息失败：${calendar.optString("status_msg").ifBlank { "状态码 $calendarCode" }}")
        }
        val fandomId = calendar.optString("fandom_id")
        if (fandomId.isBlank()) throw IllegalStateException("旭旭宝宝粉丝团 ID 为空，暂时无法查询。")

        val metaResponse = requestDouyinJson(
            "$BASE_FANDOM/ent/fandom/personal/meta/?${queryParams(mapOf(
                "fandom_id" to fandomId,
                "target_user_id" to identity.uid
            ))}",
            token,
            "fandom.starplaylet.com"
        )
        val code = metaResponse.optInt("status_code", -1)
        if (code != 0) {
            throw IllegalStateException("粉丝团接口返回状态码 $code：${metaResponse.optString("status_msg")}")
        }

        val meta = metaResponse.optJSONObject("personal_fandom_meta") ?: JSONObject()
        val badge = metaResponse.optJSONObject("live_fans_club_badge")
        val joinedDays = meta.optIntNullable("joined_days")
        val signDays = meta.optIntNullable("continues_sign_days")
        val medalCount = meta.optIntNullable("light_medal_cnt")
        val badgeStatus = badge?.optIntNullable("fans_badge_status")
        val level = badge?.optIntNullable("level")
        val member = (joinedDays ?: 0) > 0 || (medalCount ?: 0) > 0 || (badgeStatus ?: 0) > 0
        val pay = runCatching { fetchPayGrade(identity.uid, token) }.getOrNull()

        return JSONObject()
            .put("ok", true)
            .put("uid", identity.uid)
            .put("nickname", meta.optString("nick_name").ifBlank { identity.nickname.ifBlank { "抖音用户" } })
            .put("uniqueId", identity.uniqueId)
            .put("secUid", identity.secUid)
            .put("isMember", member)
            .put("level", level ?: JSONObject.NULL)
            .put("clubName", badge?.optString("club_name").orEmpty())
            .put("joinedDays", joinedDays ?: JSONObject.NULL)
            .put("consecutiveSignDays", signDays ?: JSONObject.NULL)
            .put("lightMedalCount", medalCount ?: JSONObject.NULL)
            .put("badgeStatus", badgeStatus ?: JSONObject.NULL)
            .put("payLevel", pay?.optIntNullable("payLevel") ?: JSONObject.NULL)
            .put("totalDiamonds", pay?.optString("totalDiamonds") ?: JSONObject.NULL)
            .put("checkedAtMillis", System.currentTimeMillis())
    }

    private fun resolveIdentity(raw: String, token: String, loader: ClassLoader): UserIdentity {
        val value = raw.trim()
        if (value.isBlank()) throw IllegalArgumentException("请输入对方的抖音号、UID 或主页/分享链接。")

        val secInText = secUidPattern.matcher(value)
        if (secInText.find()) return identityBySecUid(secInText.group())

        val foundUrl = urlPattern.matcher(value)
        if (foundUrl.find()) {
            val resolved = resolveOfficialUrl(foundUrl.group())
            val sec = secUidFromUrl(resolved)
                ?: secUidPattern.matcher(resolved).let { if (it.find()) it.group() else null }
            if (sec != null) return identityBySecUid(sec)
            throw IllegalArgumentException("链接已打开，但没有找到用户主页标识。请粘贴抖音个人主页分享链接。")
        }

        val handle = value.removePrefix("@").trim()
        if (handle.matches(Regex("[A-Za-z0-9._-]{4,30}"))) {
            // 先尝试旧公开资料接口，失败再调用抖音进程内的用户搜索。
            val legacy = runCatching { fetchLegacyProfile("unique_id", handle) }.getOrNull()
            if (legacy != null && legacy.optString("unique_id").equals(handle, true)) {
                val uid = firstNonBlank(legacy.optString("uid"), legacy.optString("id_str"), legacy.optString("id"))
                if (uid.isDigitsOnly()) {
                    return UserIdentity(uid, legacy.optString("nickname"), legacy.optString("unique_id"), legacy.optString("sec_uid"))
                }
            }
            return searchExactHandle(handle, loader)
        }

        if (handle.matches(Regex("[0-9]{6,20}"))) {
            // 纯数字输入先核对它是否其实是数字抖音号/short_id，确认失败后才按数字 UID 处理。
            val legacy = runCatching { fetchLegacyProfile("unique_id", handle) }.getOrNull()
            if (legacy != null) {
                val matched = legacy.optString("unique_id") == handle || legacy.optString("short_id") == handle
                val uid = firstNonBlank(legacy.optString("uid"), legacy.optString("id_str"), legacy.optString("id"))
                if (matched && uid.isDigitsOnly()) {
                    return UserIdentity(uid, legacy.optString("nickname"), legacy.optString("unique_id"), legacy.optString("sec_uid"))
                }
            }
            return identityByUid(handle, token)
        }

        throw IllegalArgumentException("无法识别输入。请填写抖音号、6–20 位数字 UID，或粘贴抖音主页分享链接。")
    }

    private fun identityByUid(uid: String, token: String): UserIdentity {
        val response = requestDouyinJson(
            "$BASE_WEBCAST/webcast/user/?${queryParams(mapOf(
                "target_uid" to uid,
                "user_open_id" to uid,
                "packed_level" to "2",
                "with_host_info" to "0"
            ))}",
            token,
            "webcast.amemv.com"
        )
        if (response.optInt("status_code", -1) != 0) {
            throw IllegalArgumentException("UID 没有解析到有效用户资料，请核对数字是否正确。")
        }
        val data = response.optJSONObject("data") ?: response
        val user = data.optJSONObject("user") ?: data
        val resolvedUid = firstNonBlank(user.optString("id_str"), user.optString("id"), uid)
        return UserIdentity(
            resolvedUid,
            user.optString("nickname"),
            user.optString("unique_id"),
            user.optString("sec_uid")
        )
    }

    private fun identityBySecUid(secUid: String): UserIdentity {
        val profile = fetchLegacyProfile("sec_uid", secUid)
            ?: throw IllegalArgumentException("已识别主页，但抖音资料接口没有返回数字 UID。请改用抖音号搜索。")
        val uid = firstNonBlank(profile.optString("uid"), profile.optString("id_str"), profile.optString("id"))
        if (!uid.isDigitsOnly()) {
            throw IllegalArgumentException("主页资料没有返回可用的数字 UID，请改用抖音号。")
        }
        return UserIdentity(
            uid,
            profile.optString("nickname"),
            profile.optString("unique_id"),
            profile.optString("sec_uid").ifBlank { secUid }
        )
    }

    private fun searchExactHandle(handle: String, loader: ClassLoader): UserIdentity {
        val root = searchUsers(handle, loader)
        val users = root.optJSONArray("users") ?: JSONArray()
        for (i in 0 until users.length()) {
            val user = users.optJSONObject(i) ?: continue
            val uniqueId = firstNonBlank(user.optString("unique_id"), user.optString("display_id"))
            if (!uniqueId.equals(handle, true)) continue
            val uid = firstNonBlank(user.optString("uid"), user.optString("id_str"), user.optString("id"))
            if (!uid.isDigitsOnly()) continue
            return UserIdentity(uid, user.optString("nickname"), uniqueId, user.optString("sec_uid"))
        }
        throw IllegalArgumentException("抖音搜索没有找到抖音号完全匹配的账号。请检查抖音号是否正确，或改粘贴主页分享链接。")
    }

    private fun resolveAnchorUid(token: String, loader: ClassLoader): String {
        anchorUidCache?.let { return it }
        val legacy = runCatching { fetchLegacyProfile("unique_id", "renyixu1989") }.getOrNull()
        val legacyUid = legacy?.let {
            firstNonBlank(it.optString("uid"), it.optString("id_str"), it.optString("id"))
                .takeIf { id -> id.isDigitsOnly() && it.optString("unique_id").equals("renyixu1989", true) }
        }
        val uid = legacyUid ?: run {
            val root = searchUsers("renyixu1989", loader)
            val users = root.optJSONArray("users") ?: JSONArray()
            (0 until users.length()).mapNotNull { users.optJSONObject(it) }.firstNotNullOfOrNull { user ->
                val uniqueId = firstNonBlank(user.optString("unique_id"), user.optString("display_id"))
                val id = firstNonBlank(user.optString("uid"), user.optString("id_str"), user.optString("id"))
                id.takeIf { uniqueId.equals("renyixu1989", true) && it.isDigitsOnly() }
            }
        } ?: throw IllegalStateException("无法自动解析旭旭宝宝的数字 UID，暂时不能查询。")
        anchorUidCache = uid
        return uid
    }

    private fun searchUsers(keyword: String, loader: ClassLoader): JSONObject {
        val apiClass = Class.forName(SEARCH_API_CLASS, false, loader)
        val holderField = apiClass.declaredFields.firstOrNull {
            Modifier.isStatic(it.modifiers) && it.type != apiClass
        } ?: throw IllegalStateException("抖音用户搜索 API 实例未定位。")
        holderField.isAccessible = true
        val holder = holderField.get(null) ?: throw IllegalStateException("抖音搜索 API 尚未初始化，请先在抖音中打开搜索页。")
        val apiField = holder.javaClass.declaredFields.firstOrNull {
            Modifier.isStatic(it.modifiers) && it.type == apiClass
        } ?: throw IllegalStateException("抖音搜索 API 对象未找到。")
        apiField.isAccessible = true
        val api = apiField.get(null) ?: throw IllegalStateException("抖音搜索 API 对象为空。")
        val callMethod = apiClass.declaredMethods.firstOrNull { method ->
            val p = method.parameterTypes
            p.size == 2 && p[0] == String::class.java && Map::class.java.isAssignableFrom(p[1]) &&
                method.returnType.name.endsWith(".Call")
        } ?: throw IllegalStateException("抖音搜索请求方法未定位。")

        val params = linkedMapOf<String, String>()
        params["keyword"] = keyword
        params["type"] = "1"
        params["cursor"] = "0"
        params["count"] = "10"
        params["search_source"] = "normal_search"
        params["init_search_source"] = "normal_search"
        params["search_scene"] = "douyin_search"
        params["search_request_id"] = UUID.randomUUID().toString().replace("-", "").uppercase()
        val call = callMethod.invoke(api, USER_SEARCH_PATH, params)
            ?: throw IllegalStateException("抖音搜索请求对象创建失败。")
        val execute = call.javaClass.methods.firstOrNull { it.name == "execute" && it.parameterCount == 0 }
            ?: throw IllegalStateException("抖音搜索执行方法未定位。")
        val response = execute.invoke(call) ?: throw IllegalStateException("抖音搜索没有返回响应。")
        val body = response.javaClass.methods.firstOrNull { it.name == "body" && it.parameterCount == 0 }
            ?.invoke(response)
            ?: findFieldValue(response, "body")
            ?: throw IllegalStateException("抖音搜索响应体为空。")
        val text = runCatching {
            body.javaClass.methods.firstOrNull { it.name == "string" && it.parameterCount == 0 }?.invoke(body)?.toString()
        }.getOrNull() ?: body.toString()
        val root = JSONObject(text)
        val outUsers = JSONArray()
        val list = root.optJSONArray("user_list") ?: JSONArray()
        for (i in 0 until list.length()) {
            val card = list.optJSONObject(i) ?: continue
            val user = extractSearchUser(card) ?: continue
            outUsers.put(user)
        }
        return JSONObject().put("users", outUsers)
    }

    private fun extractSearchUser(card: JSONObject): JSONObject? {
        card.optJSONObject("user_info")?.let { return it }
        val dynamic = card.optJSONObject("dynamic_patch")
        val raw = dynamic?.optString("raw_data").orEmpty()
        if (raw.isNotBlank()) {
            runCatching { JSONObject(raw).optJSONObject("user_info") }.getOrNull()?.let { return it }
        }
        val rawData = card.optString("raw_data")
        if (rawData.isNotBlank()) {
            runCatching { JSONObject(rawData).optJSONObject("user_info") }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun findFieldValue(instance: Any, name: String): Any? {
        var type: Class<*>? = instance.javaClass
        while (type != null) {
            val field = runCatching { type.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                return runCatching { field.isAccessible = true; field.get(instance) }.getOrNull()
            }
            type = type.superclass
        }
        return null
    }

    private fun fetchLegacyProfile(kind: String, value: String): JSONObject? {
        val url = "https://www.iesdouyin.com/web/api/v2/user/info/?$kind=${urlEncode(value)}"
        return runCatching {
            val root = requestPlainJson(url)
            if (root.optInt("status_code", -1) != 0) null else root.optJSONObject("user_info")
        }.getOrNull()
    }

    private fun resolveOfficialUrl(input: String): String {
        var current = input.trim().trimEnd('，', ',', '.', '。', ')', '）', ']')
        repeat(6) {
            val uri = URI(current)
            val host = (uri.host ?: "").lowercase()
            val allowed = setOf("v.douyin.com", "www.douyin.com", "douyin.com", "m.douyin.com", "www.iesdouyin.com", "iesdouyin.com")
            if (host !in allowed) throw IllegalArgumentException("只接受抖音官方分享链接。")
            val conn = (URL(current).openConnection() as HttpURLConnection)
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: throw IllegalArgumentException("抖音短链没有返回跳转地址。")
                    current = URI(current).resolve(location).toString()
                } else {
                    return current
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalArgumentException("抖音分享短链跳转次数过多。")
    }

    private fun secUidFromUrl(value: String): String? {
        val matcher = secUidPattern.matcher(value)
        if (matcher.find()) return matcher.group()
        val path = runCatching { URI(value).rawPath.orEmpty() }.getOrDefault("")
        val profile = Regex("/(?:user|share/user)/([^/?#]+)", RegexOption.IGNORE_CASE).find(path)
        if (profile != null && profile.groupValues[1].startsWith("MS4w")) return profile.groupValues[1]
        val query = runCatching { URI(value).rawQuery.orEmpty() }.getOrDefault("")
        val q = Regex("(?:^|&)sec_uid=([^&]+)").find(query)?.groupValues?.get(1)
        return q?.let { URLDecoder.decode(it, "UTF-8") }?.takeIf { it.startsWith("MS4w") }
    }

    private fun requestPlainJson(url: String): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 12_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16; Mobile) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
        connection.setRequestProperty("Accept", "application/json, text/plain, */*")
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("用户资料 HTTP $code")
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun fetchPayGrade(uid: String, token: String): JSONObject? {
        val response = requestDouyinJson(
            "$BASE_WEBCAST/webcast/user/?${queryParams(mapOf(
                "target_uid" to uid,
                "user_open_id" to uid,
                "packed_level" to "2",
                "with_host_info" to "0"
            ))}",
            token,
            "webcast.amemv.com"
        )
        if (response.optInt("status_code", -1) != 0) return null
        val data = response.optJSONObject("data") ?: response
        val user = data.optJSONObject("user") ?: data
        val grade = user.optJSONObject("pay_grade") ?: JSONObject()
        return JSONObject()
            .put("payLevel", grade.optIntNullable("level") ?: JSONObject.NULL)
            .put("totalDiamonds", grade.optString("total_diamond_count").takeIf { it.isNotBlank() } ?: JSONObject.NULL)
    }

    private fun requestDouyinJson(url: String, token: String, originHost: String): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 12_000
        connection.readTimeout = 18_000
        connection.requestMethod = "GET"
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", UA)
        connection.setRequestProperty("X-Tt-Token", token)
        connection.setRequestProperty("sdk-version", "2")
        connection.setRequestProperty("x-tt-ttnet-origin-host", originHost)
        connection.setRequestProperty("Accept", "application/json")
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("抖音接口 HTTP $code")
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun queryParams(extra: Map<String, String>): String {
        val values = LinkedHashMap(deviceParams)
        values["ts"] = (System.currentTimeMillis() / 1000L).toString()
        values.putAll(extra)
        return values.entries.joinToString("&") { (key, value) ->
            "${urlEncode(key)}=${urlEncode(value)}"
        }
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
    private fun firstNonBlank(vararg values: String): String = values.firstOrNull { it.isNotBlank() && it != "null" }.orEmpty()
    private fun String.isDigitsOnly(): Boolean = isNotEmpty() && all { it in '0'..'9' }

    private fun JSONObject.optIntNullable(key: String): Int? =
        if (!has(key) || isNull(key)) null else optInt(key)
}

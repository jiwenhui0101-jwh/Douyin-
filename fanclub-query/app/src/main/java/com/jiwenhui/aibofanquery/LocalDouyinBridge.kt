package com.jiwenhui.aibofanquery

import android.content.Context
import android.content.Intent
import android.util.Base64
import org.json.JSONObject
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom

/** Client side of the authenticated loopback bridge. The raw token is never received here. */
object LocalDouyinBridge {
    private const val PREFS = "aibo_local_bridge"
    private const val SECRET_KEY = "pair_secret"
    private const val DOUYIN_PACKAGE = "com.ss.android.ugc.aweme"
    private const val PORT = 19462
    private const val ACTION_PAIR = "com.jiwenhui.aibofanquery.action.PAIR_LOCAL_BRIDGE"

    fun connect(context: Context): String {
        DiagnosticLog.add(
            context,
            "connect",
            "manual bridge status check started; target=$DOUYIN_PACKAGE port=$PORT android_sdk=${android.os.Build.VERSION.SDK_INT} device=${android.os.Build.MANUFACTURER}/${android.os.Build.MODEL}"
        )
        val secret = getOrCreateSecret(context)
        val reply = requestStatusWithPairing(context, secret)
        if (!reply.optBoolean("ok")) {
            val error = reply.optString("error", "本机桥接返回失败。")
            DiagnosticLog.add(context, "connect", "bridge_reply_error=$error")
            throw QueryException(error)
        }
        recordRemoteDiagnostics(context, reply)
        val tokenReady = reply.optBoolean("tokenReady")
        val status = if (tokenReady) {
            "已连接抖音，桥接正常，登录态已捕获。"
        } else {
            diagnoseCaptureBlock(reply.optJSONObject("diag") ?: JSONObject())
        }
        DiagnosticLog.add(context, "connect", "success token_ready=$tokenReady capture_active=${reply.optBoolean("captureActive")}")
        return status
    }

    fun status(context: Context): String = connect(context)

    private fun diagnoseCaptureBlock(diag: JSONObject): String {
        val process = diag.optString("processName", "unknown")
        val packageReady = diag.optBoolean("packageReady")
        val attachHook = diag.optBoolean("attachHookInstalled")
        val attachSeen = diag.optBoolean("attachInvoked")
        val receiverReady = diag.optBoolean("pairReceiverReady")
        val server = diag.optString("serverStatus", "unknown")
        val tokenHook = diag.optString("tokenHookStatus", "unknown")
        val byteDanceHook = diag.optString("byteDanceRetrofitHookStatus", "not_attempted")
        val captureActive = diag.optBoolean("captureEnabled")
        val requests = diag.optLong("observedRequestCount")
        val domainRequests = diag.optLong("douyinDomainRequestCount")
        val authHeaders = diag.optLong("requestWithAuthHeaderCount")
        return when {
            process.isBlank() || process == "unknown" ->
                "桥接有响应，但没有模块进程信息；请检查 LSPosed 是否将模块作用域勾选到抖音。"
            !packageReady ->
                "模块已出现，但抖音主包尚未就绪；请彻底结束抖音后重新打开。"
            !attachHook ->
                "模块已加载，但 Application.attach Hook 安装失败；请复制诊断日志检查 Hook 错误。"
            !attachSeen ->
                "Application.attach Hook 已安装但尚未触发；抖音进程可能没有重新启动。"
            !receiverReady ->
                "抖音进程已启动，但本机配对广播接收器注册失败；请复制诊断日志。"
            !server.startsWith("listening_") ->
                "抖音进程已启动，但本机桥接服务未正常监听；请复制诊断日志查看端口错误。"
            !tokenHook.startsWith("installed") ->
                "本机桥接正常，但 OkHttp 请求 Hook 未安装成功（$tokenHook）；当前不能捕获登录态。"
            !captureActive ->
                "OkHttp Hook 已安装，但本次授权监听尚未开启；请重新点击连接检测。"
            requests == 0L && byteDanceHook.startsWith("installed") ->
                "OkHttp Hook 暂无请求，但字节自研 Retrofit/TTNet Hook 已安装；请在抖音里实际刷新个人主页或粉丝牌页面后再检测。"
            requests == 0L ->
                "Hook 已安装但尚未观察到网络请求；OkHttp 状态：$tokenHook；字节自研网络 Hook：$byteDanceHook。请复制日志。"
            domainRequests == 0L ->
                "已观察到 $requests 个 OkHttp 请求，但没有命中抖音/字节系域名；请复制日志核对当前网络栈。"
            authHeaders == 0L ->
                "已观察到 $domainRequests 个抖音/字节系请求，但没有发现 X-Tt-Token 请求头；可能该页面请求使用其他网络栈或凭证方式。"
            else ->
                "已观察到抖音系请求和登录请求头，但凭证未通过有效长度或来源域名检查；请复制完整诊断日志。"
        }
    }

    fun query(context: Context, input: String): FanQueryResult {
        DiagnosticLog.add(context, "query", "started input_type=${DiagnosticLog.classifyInput(input)} input_length=${input.length}")
        val secret = getOrCreateSecret(context)
        val status = requestStatusWithPairing(context, secret)
        if (!status.optBoolean("ok")) {
            val error = status.optString("error", "本机桥接状态检查失败。")
            DiagnosticLog.add(context, "query", "preflight_failed=$error")
            throw QueryException(error)
        }
        recordRemoteDiagnostics(context, status)
        if (!status.optBoolean("tokenReady")) {
            val message = diagnoseCaptureBlock(status.optJSONObject("diag") ?: JSONObject())
            DiagnosticLog.add(context, "query", "blocked reason=no_captured_token")
            throw QueryException(message)
        }
        val response = request(secret, JSONObject().put("op", "query").put("input", input), context)
        // Include the module-side events produced during this query, not only preflight status.
        recordRemoteDiagnostics(context, response)
        if (!response.optBoolean("ok")) {
            val error = response.optString("error").ifBlank { "粉丝团查询失败。" }
            DiagnosticLog.add(context, "query", "remote_query_failed=$error")
            throw QueryException(error)
        }
        DiagnosticLog.add(
            context,
            "query",
            "success user_uid_digits=${response.optString("uid").length} membership=${response.optBoolean("isMember")} badge_level_present=${response.has("level") && !response.isNull("level")}"
        )
        return FanQueryResult(
            uid = response.optString("uid"),
            nickname = response.optString("nickname"),
            uniqueId = response.optString("uniqueId"),
            secUid = response.optString("secUid"),
            isMember = response.optBoolean("isMember"),
            level = response.intOrNull("level"),
            clubName = response.optString("clubName"),
            joinedDays = response.intOrNull("joinedDays"),
            consecutiveSignDays = response.intOrNull("consecutiveSignDays"),
            lightMedalCount = response.intOrNull("lightMedalCount"),
            badgeStatus = response.intOrNull("badgeStatus"),
            payLevel = response.intOrNull("payLevel"),
            totalDiamonds = response.optString("totalDiamonds").takeIf { it.isNotBlank() && it != "null" },
            checkedAtMillis = response.optLong("checkedAtMillis", System.currentTimeMillis())
        )
    }

    private fun requestStatusWithPairing(context: Context, secret: String): JSONObject {
        var lastException: Exception? = null
        var lastReply: JSONObject? = null
        for (attempt in 1..8) {
            context.sendBroadcast(
                Intent(ACTION_PAIR)
                    .setPackage(DOUYIN_PACKAGE)
                    .putExtra("pair_secret", secret)
            )
            DiagnosticLog.add(context, "pair", "pair broadcast sent attempt=$attempt")
            // Give a backgrounded Douyin process a brief window to receive the pairing broadcast.
            Thread.sleep(200)
            try {
                val reply = request(secret, JSONObject().put("op", "status"), context)
                lastReply = reply
                if (reply.optBoolean("ok")) return reply
                val error = reply.optString("error")
                if (!error.contains("配对未完成")) {
                    throw QueryException(error.ifBlank { "抖音本机状态请求失败。" })
                }
            } catch (e: QueryException) {
                if (e.message.orEmpty().contains("配对未完成")) {
                    lastException = e
                } else {
                    throw e
                }
            } catch (e: Exception) {
                lastException = e
            }
            if (attempt < 8) Thread.sleep((150L + attempt * 100L).coerceAtMost(900L))
        }
        val serverReplyError = lastReply?.optString("error").orEmpty()
        val cause = lastException
        val message = when {
            cause is ConnectException ->
                "本机端口 127.0.0.1:$PORT 连接被拒绝。请确认抖音正在运行，并在 LSPosed 中启用本模块的抖音主进程作用域。"
            cause is SocketTimeoutException ->
                "本机端口 127.0.0.1:$PORT 连续连接超时。抖音后台进程可能暂时休眠或服务尚未就绪；请先把抖音切到前台，再回爱播重试。"
            cause != null -> "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}"
            serverReplyError.isNotBlank() -> serverReplyError
            else -> "未收到抖音进程状态响应。"
        }
        DiagnosticLog.add(context, "pair", "pairing_or_server_unavailable=$message")
        throw QueryException(
            "无法连接抖音进程（127.0.0.1:$PORT）：$message。请检查 LSPosed 是否已将本模块作用域应用到抖音，并彻底结束后重新打开抖音。",
            cause
        )
    }

    private fun recordRemoteDiagnostics(context: Context, response: JSONObject) {
        val diag = response.optJSONObject("diag") ?: JSONObject()
        DiagnosticLog.add(
            context,
            "module",
            "process=${diag.optString("processName", "unknown")} sdk=${diag.optInt("androidSdk", -1)} package_ready=${diag.optBoolean("packageReady")} attach_hook=${diag.optBoolean("attachHookInstalled")} attach_seen=${diag.optBoolean("attachInvoked")} server=${diag.optString("serverStatus", "unknown")} server_thread_alive=${diag.optBoolean("serverThreadAlive")} server_listener_bound=${diag.optBoolean("serverListenerBound")} server_starts=${diag.optInt("serverStartCount")} server_accepts=${diag.optLong("serverAcceptedCount")} server_uptime_s=${diag.opt("serverUptimeSeconds")} last_accept_age_s=${diag.opt("lastServerAcceptAgeSeconds")} pair_receiver=${diag.optBoolean("pairReceiverReady")} token_hook=${diag.optString("tokenHookStatus", "unknown")} bytedance_retrofit_hook=${diag.optString("byteDanceRetrofitHookStatus", "not_attempted")} capture_active=${diag.optBoolean("captureEnabled")} token_ready=${diag.optBoolean("tokenReady")} token_age_s=${diag.opt("tokenAgeSeconds")} okhttp_requests=${diag.optLong("observedRequestCount")} douyin_domain_requests=${diag.optLong("douyinDomainRequestCount")} auth_header_requests=${diag.optLong("requestWithAuthHeaderCount")} ipc_requests=${diag.optLong("ipcRequestCount")} token_captures=${diag.optInt("tokenCaptureCount")} last_capture=${diag.optString("lastCaptureResult", "unknown")} last_source=${diag.optString("lastCaptureSource", "none")} last_request=${diag.optString("lastObservedRequest", "none")}"
        )
        val lastError = diag.optString("lastError")
        if (lastError.isNotBlank()) DiagnosticLog.add(context, "module_error", lastError)
        val events = diag.optJSONArray("events")
        if (events != null) {
            for (i in 0 until events.length()) {
                DiagnosticLog.add(context, "module_event", events.optString(i))
            }
        }
    }

    private fun request(secret: String, message: JSONObject, context: Context): JSONObject {
        val socket = Socket()
        var connected = false
        try {
            DiagnosticLog.add(context, "socket", "connect_start host=127.0.0.1 port=$PORT op=${message.optString("op")}")
            try {
                socket.connect(InetSocketAddress("127.0.0.1", PORT), 2_500)
                connected = true
                DiagnosticLog.add(context, "socket", "connected host=127.0.0.1 port=$PORT")
            } catch (e: SocketTimeoutException) {
                DiagnosticLog.add(context, "socket_connect_timeout", "SocketTimeoutException: ${e.message.orEmpty()}")
                // Keep this exception unwrapped so requestStatusWithPairing can retry the connection.
                throw e
            } catch (e: ConnectException) {
                DiagnosticLog.add(context, "socket_error", "ConnectException: ${e.message.orEmpty()}")
                // Keep this exception unwrapped so requestStatusWithPairing can retry.
                throw e
            }

            socket.soTimeout = 90_000
            val payload = JSONObject(message.toString()).put("secret", secret)
            val writer = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)
            writer.write(payload.toString())
            writer.newLine()
            writer.flush()
            val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
            val line = reader.readLine() ?: throw QueryException("抖音本机桥接连接成功，但没有返回数据。")
            DiagnosticLog.add(context, "socket", "response_received bytes=${line.length} op=${message.optString("op")}")
            return JSONObject(line)
        } catch (e: QueryException) {
            throw e
        } catch (e: SocketTimeoutException) {
            if (!connected) throw e
            DiagnosticLog.add(context, "socket_read_timeout", "SocketTimeoutException: ${e.message.orEmpty()}")
            throw QueryException("已连接抖音本机桥接，但等待响应超时：${e.message.orEmpty()}", e)
        } catch (e: ConnectException) {
            throw e
        } catch (e: Exception) {
            DiagnosticLog.add(context, "socket_error", "${e.javaClass.simpleName}: ${e.message.orEmpty()}")
            throw QueryException("本机桥接通信异常：${e.javaClass.simpleName}: ${e.message.orEmpty()}", e)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun getOrCreateSecret(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(SECRET_KEY, null)?.let { return it }
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val secret = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        prefs.edit().putString(SECRET_KEY, secret).apply()
        DiagnosticLog.add(context, "pair", "new local pairing secret generated; value_not_logged=true")
        return secret
    }

    private fun JSONObject.intOrNull(key: String): Int? =
        if (!has(key) || isNull(key)) null else optInt(key)
}

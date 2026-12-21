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
        DiagnosticLog.add(context, "connect", "manual bridge status check started; target=$DOUYIN_PACKAGE port=$PORT")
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
            "已连接抖音，桥接正常，但尚未捕获登录态。请在抖音里打开一次旭旭宝宝的粉丝团/灯牌页面，再回来刷新。"
        }
        DiagnosticLog.add(context, "connect", "success token_ready=$tokenReady capture_active=${reply.optBoolean("captureActive")}")
        return status
    }

    fun status(context: Context): String = connect(context)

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
            val message = "本机桥接已经连接，但还没有捕获抖音登录态。请在抖音内打开一次粉丝团/灯牌页面，再回来刷新连接。"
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
            if (attempt < 8) Thread.sleep(250)
        }
        val serverReplyError = lastReply?.optString("error").orEmpty()
        val cause = lastException
        val message = when {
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
            "process=${diag.optString("processName", "unknown")} package_ready=${diag.optBoolean("packageReady")} attach_hook=${diag.optBoolean("attachHookInstalled")} attach_seen=${diag.optBoolean("attachInvoked")} server=${diag.optString("serverStatus", "unknown")} pair_receiver=${diag.optBoolean("pairReceiverReady")} token_hook=${diag.optString("tokenHookStatus", "unknown")} capture_active=${diag.optBoolean("captureEnabled")} token_ready=${diag.optBoolean("tokenReady")} token_age_s=${diag.opt("tokenAgeSeconds")} observed_requests=${diag.optLong("observedRequestCount")} token_captures=${diag.optInt("tokenCaptureCount")}"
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
        try {
            DiagnosticLog.add(context, "socket", "connect_start host=127.0.0.1 port=$PORT op=${message.optString("op")}")
            socket.connect(InetSocketAddress("127.0.0.1", PORT), 2_500)
            socket.soTimeout = 90_000
            DiagnosticLog.add(context, "socket", "connected host=127.0.0.1 port=$PORT")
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
            DiagnosticLog.add(context, "socket_error", "SocketTimeoutException: ${e.message.orEmpty()}")
            throw QueryException("本机桥接响应超时：${e.message.orEmpty()}", e)
        } catch (e: ConnectException) {
            DiagnosticLog.add(context, "socket_error", "ConnectException: ${e.message.orEmpty()}")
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

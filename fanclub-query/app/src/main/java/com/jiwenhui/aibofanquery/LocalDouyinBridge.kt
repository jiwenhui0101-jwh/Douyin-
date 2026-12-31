package com.jiwenhui.aibofanquery

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Client side of the authenticated loopback bridge. The raw token is never received here. */
object LocalDouyinBridge {
    private const val PREFS = "aibo_local_bridge"
    private const val SECRET_KEY = "pair_secret"
    private const val DOUYIN_PACKAGE = "com.ss.android.ugc.aweme"
    private const val ACTION_PAIR = "com.jiwenhui.aibofanquery.action.PAIR_LOCAL_BRIDGE"
    private const val ACTION_COMMAND = "com.jiwenhui.aibofanquery.action.COMMAND_LOCAL_BRIDGE"
    private const val ACTION_RESULT = "com.jiwenhui.aibofanquery.action.RESULT_LOCAL_BRIDGE"

    fun connect(context: Context): String {
        DiagnosticLog.add(
            context,
            "connect",
            "manual bridge status check started; target=$DOUYIN_PACKAGE transport=broadcast android_sdk=${Build.VERSION.SDK_INT} device=${Build.MANUFACTURER}/${Build.MODEL}"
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

    private class BroadcastReplyTimeoutException(message: String) : Exception(message)

    private fun requestStatusWithPairing(context: Context, secret: String): JSONObject {
        var lastException: Exception? = null
        for (attempt in 1..3) {
            sendBridgeBroadcast(context,
                Intent(ACTION_PAIR)
                    .setPackage(DOUYIN_PACKAGE)
                    .putExtra("pair_secret", secret)
            )
            DiagnosticLog.add(context, "pair", "pair broadcast sent attempt=$attempt")
            Thread.sleep(120)
            try {
                val reply = request(secret, JSONObject().put("op", "status"), context)
                if (reply.optBoolean("ok")) return reply
                throw QueryException(reply.optString("error").ifBlank { "抖音进程状态请求失败。" })
            } catch (e: BroadcastReplyTimeoutException) {
                lastException = e
                DiagnosticLog.add(context, "pair", "broadcast_status_timeout attempt=$attempt")
            }
            if (attempt < 3) Thread.sleep(250L * attempt)
        }
        val message = lastException?.message ?: "未收到抖音进程状态响应。"
        DiagnosticLog.add(context, "pair", "pairing_or_broadcast_unavailable=$message")
        throw QueryException(
            "无法通过应用间广播连接抖音进程：$message。请确认 LSPosed 已将爱播模块作用域勾选到抖音主进程，并重启抖音。",
            lastException
        )
    }

    private fun recordRemoteDiagnostics(context: Context, response: JSONObject) {
        val diag = response.optJSONObject("diag") ?: JSONObject()
        DiagnosticLog.add(
            context,
            "module",
            "process=${diag.optString("processName", "unknown")} sdk=${diag.optInt("androidSdk", -1)} package_ready=${diag.optBoolean("packageReady")} attach_hook=${diag.optBoolean("attachHookInstalled")} attach_seen=${diag.optBoolean("attachInvoked")} transport=${diag.optString("bridgeTransport", "unknown")} server=${diag.optString("serverStatus", "unknown")} server_thread_alive=${diag.optBoolean("serverThreadAlive")} server_listener_bound=${diag.optBoolean("serverListenerBound")} server_starts=${diag.optInt("serverStartCount")} server_accepts=${diag.optLong("serverAcceptedCount")} server_uptime_s=${diag.opt("serverUptimeSeconds")} last_accept_age_s=${diag.opt("lastServerAcceptAgeSeconds")} pair_receiver=${diag.optBoolean("pairReceiverReady")} token_hook=${diag.optString("tokenHookStatus", "unknown")} bytedance_retrofit_hook=${diag.optString("byteDanceRetrofitHookStatus", "not_attempted")} capture_active=${diag.optBoolean("captureEnabled")} token_ready=${diag.optBoolean("tokenReady")} token_age_s=${diag.opt("tokenAgeSeconds")} okhttp_requests=${diag.optLong("observedRequestCount")} douyin_domain_requests=${diag.optLong("douyinDomainRequestCount")} auth_header_requests=${diag.optLong("requestWithAuthHeaderCount")} ipc_requests=${diag.optLong("ipcRequestCount")} token_captures=${diag.optInt("tokenCaptureCount")} last_capture=${diag.optString("lastCaptureResult", "unknown")} last_source=${diag.optString("lastCaptureSource", "none")} last_request=${diag.optString("lastObservedRequest", "none")}"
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
        val requestId = UUID.randomUUID().toString()
        val latch = CountDownLatch(1)
        val responseText = AtomicReference<String?>(null)
        val appContext = context.applicationContext ?: context

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != ACTION_RESULT) return
                if (intent.getStringExtra("request_id") != requestId) return
                if (intent.getStringExtra("pair_secret") != secret) {
                    DiagnosticLog.add(appContext, "broadcast", "reply_rejected reason=pair_secret_mismatch")
                    return
                }
                val payload = intent.getStringExtra("payload")
                responseText.set(
                    payload ?: JSONObject().put("ok", false).put("error", "抖音进程返回了空广播结果。").toString()
                )
                latch.countDown()
            }
        }

        val filter = IntentFilter(ACTION_RESULT)
        var registered = false
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                appContext.registerReceiver(receiver, filter)
            }
            registered = true

            sendBridgeBroadcast(appContext,
                Intent(ACTION_COMMAND)
                    .setPackage(DOUYIN_PACKAGE)
                    .putExtra("pair_secret", secret)
                    .putExtra("request_id", requestId)
                    .putExtra("payload", message.toString())
            )
            DiagnosticLog.add(appContext, "broadcast", "command_sent request_id_present=true op=${message.optString("op")}")

            val timeoutMs = if (message.optString("op") == "query") 120_000L else 7_000L
            val completed = try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw QueryException("等待抖音广播响应时被中断。", e)
            }
            if (!completed) {
                DiagnosticLog.add(appContext, "broadcast_timeout", "op=${message.optString("op")} wait_ms=$timeoutMs")
                throw BroadcastReplyTimeoutException("等待抖音进程广播回复超时（${timeoutMs / 1000} 秒）。")
            }

            val raw = responseText.get() ?: throw QueryException("收到抖音广播，但响应内容为空。")
            DiagnosticLog.add(appContext, "broadcast", "reply_received bytes=${raw.length} op=${message.optString("op")}")
            return JSONObject(raw)
        } catch (e: BroadcastReplyTimeoutException) {
            throw e
        } catch (e: QueryException) {
            throw e
        } catch (e: Exception) {
            DiagnosticLog.add(appContext, "broadcast_error", "${e.javaClass.simpleName}: ${e.message.orEmpty()}")
            throw QueryException("应用间广播桥接异常：${e.javaClass.simpleName}: ${e.message.orEmpty()}", e)
        } finally {
            if (registered) runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    /**
     * Android 14+ can defer runtime-registered broadcasts while the target app is cached.
     * Request immediate delivery for the short-lived Douyin IPC command channel.
     */
    private fun sendBridgeBroadcast(context: Context, intent: Intent) {
        // The receiver lives inside Douyin's process. Give this short IPC message
        // foreground delivery priority so it is less likely to wait while Douyin is
        // backgrounded (the common single-window app-switching case).
        intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        if (Build.VERSION.SDK_INT >= 34) {
            val options = BroadcastOptions.makeBasic()
                .setDeferralPolicy(BroadcastOptions.DEFERRAL_POLICY_NONE)
            context.sendBroadcast(intent, null, options.toBundle())
            DiagnosticLog.add(
                context,
                "broadcast_policy",
                "receiver_foreground=true deferral=none api=${Build.VERSION.SDK_INT}"
            )
        } else {
            context.sendBroadcast(intent)
            DiagnosticLog.add(
                context,
                "broadcast_policy",
                "receiver_foreground=true deferral=platform_default api=${Build.VERSION.SDK_INT}"
            )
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

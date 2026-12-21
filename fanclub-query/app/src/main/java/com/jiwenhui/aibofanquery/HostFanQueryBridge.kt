package com.jiwenhui.aibofanquery

import android.app.BroadcastOptions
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
import java.net.SocketException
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
    const val ACTION_COMMAND = "com.jiwenhui.aibofanquery.action.COMMAND_LOCAL_BRIDGE"
    const val ACTION_RESULT = "com.jiwenhui.aibofanquery.action.RESULT_LOCAL_BRIDGE"
    const val PORT = 19462
    private const val DOUYIN_PACKAGE = "com.ss.android.ugc.aweme"
    private const val AIBO_PACKAGE = "com.jiwenhui.aibofanquery"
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
    private val serverLifecycleLock = Any()

    @Volatile private var pairedSecret: String? = null
    @Volatile private var captureEnabled = false
    @Volatile private var capturedToken: String? = null
    @Volatile private var capturedAt = 0L
    @Volatile private var hostLoader: ClassLoader? = null
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var serverThread: Thread? = null
    @Volatile private var serverStartedAt: Long = 0L
    @Volatile private var serverStartCount: Int = 0
    @Volatile private var serverAcceptedCount: Long = 0L
    @Volatile private var lastServerAcceptAt: Long = 0L
    @Volatile private var anchorUidCache: String? = null

    // Diagnostics deliberately exclude auth tokens, pairing secrets, UIDs and profile data.
    @Volatile private var moduleProcessName: String = "unknown"
    @Volatile private var packageReady: Boolean = false
    @Volatile private var attachHookInstalled: Boolean = false
    @Volatile private var attachInvoked: Boolean = false
    @Volatile private var tokenHookStatus: String = "not_attempted"
    @Volatile private var byteDanceRetrofitHookStatus: String = "not_attempted"
    @Volatile private var serverStatus: String = "not_started"
    @Volatile private var pairReceiverReady: Boolean = false
    @Volatile private var lastError: String = ""
    // Separate local bridge traffic from outgoing Douyin HTTP requests.
    @Volatile private var observedRequestCount: Long = 0L
    @Volatile private var ipcRequestCount: Long = 0L
    @Volatile private var douyinDomainRequestCount: Long = 0L
    @Volatile private var requestWithAuthHeaderCount: Long = 0L
    @Volatile private var capturedTokenCount: Int = 0
    @Volatile private var lastObservedRequest: String = "none"
    @Volatile private var lastCaptureResult: String = "not_attempted"
    @Volatile private var lastCaptureSource: String = "none"
    private val diagnosticEvents = mutableListOf<String>()

    fun recordModuleLoaded(processName: String) {
        moduleProcessName = processName
        recordDiagnostic("module_loaded", "process=$processName")
    }

    fun recordPackageReady(packageName: String) {
        if (packageName == DOUYIN_PACKAGE) packageReady = true
        recordDiagnostic("package_ready", "package=$packageName process=$moduleProcessName")
    }

    fun recordAttachHookInstalled(installed: Boolean) {
        attachHookInstalled = installed
        recordDiagnostic("attach_hook", if (installed) "installed" else "not_installed")
    }

    fun recordAttachInvoked() {
        attachInvoked = true
        recordDiagnostic("application_attach", "invoked")
    }

    fun recordTokenHookStatus(status: String) {
        tokenHookStatus = status
        recordDiagnostic("token_hook", status)
    }

    fun recordByteDanceRetrofitHookStatus(status: String) {
        byteDanceRetrofitHookStatus = status
        recordDiagnostic("bytedance_retrofit_hook", status)
    }

    fun recordDiagnostic(event: String, detail: String = "") {
        val safe = redactDiagnostic(detail).take(500)
        val line = "${System.currentTimeMillis()} $event" + if (safe.isBlank()) "" else " $safe"
        synchronized(diagnosticEvents) {
            diagnosticEvents.add(line)
            while (diagnosticEvents.size > 40) diagnosticEvents.removeAt(0)
        }
    }

    fun recordFailure(stage: String, throwable: Throwable) {
        val detail = "${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}"
        lastError = "$stage: ${redactDiagnostic(detail).take(500)}"
        recordDiagnostic("error", lastError)
    }

    private fun redactDiagnostic(value: String): String {
        var safe = value
        safe = safe.replace(
            Regex("(?i)(x-tt-token|cookie|set-cookie|pair_secret|authorization|token)[=: ]+[^&\\s,]+"),
            "$1=<redacted>"
        )
        safe = safe.replace(
            Regex("(?i)(uid|sec_uid|target_user_id|user_id|fandom_id)[=: ]+[^&\\s,]+"),
            "$1=<redacted>"
        )
        safe = safe.replace(Regex("https?://[^\\s,]+", RegexOption.IGNORE_CASE), "<url-redacted>")
        return safe
    }

    private fun diagnosticsJson(): JSONObject {
        val events = JSONArray()
        synchronized(diagnosticEvents) {
            diagnosticEvents.forEach { events.put(it) }
        }
        return JSONObject()
            .put("processName", moduleProcessName)
            .put("packageReady", packageReady)
            .put("attachHookInstalled", attachHookInstalled)
            .put("attachInvoked", attachInvoked)
            .put("bridgeTransport", "broadcast")
            .put("serverStatus", serverStatus)
            .put("serverThreadAlive", serverThread?.isAlive == true)
            .put("serverListenerBound", listener?.let { it.isBound && !it.isClosed } == true)
            .put("serverStartCount", serverStartCount)
            .put("serverAcceptedCount", serverAcceptedCount)
            .put("serverUptimeSeconds", if (serverStartedAt > 0L && serverStatus.startsWith("listening_")) ((System.currentTimeMillis() - serverStartedAt) / 1000L) else JSONObject.NULL)
            .put("lastServerAcceptAgeSeconds", if (lastServerAcceptAt > 0L) ((System.currentTimeMillis() - lastServerAcceptAt) / 1000L) else JSONObject.NULL)
            .put("pairReceiverReady", pairReceiverReady)
            .put("tokenHookStatus", tokenHookStatus)
            .put("byteDanceRetrofitHookStatus", byteDanceRetrofitHookStatus)
            .put("captureEnabled", captureEnabled)
            .put("tokenReady", !capturedToken.isNullOrBlank())
            .put("tokenAgeSeconds", if (capturedAt > 0L) ((System.currentTimeMillis() - capturedAt) / 1000L) else JSONObject.NULL)
            .put("tokenCaptureCount", capturedTokenCount)
            .put("observedRequestCount", observedRequestCount)
            .put("ipcRequestCount", ipcRequestCount)
            .put("douyinDomainRequestCount", douyinDomainRequestCount)
            .put("requestWithAuthHeaderCount", requestWithAuthHeaderCount)
            .put("lastObservedRequest", lastObservedRequest)
            .put("lastCaptureResult", lastCaptureResult)
            .put("lastCaptureSource", lastCaptureSource)
            .put("androidSdk", Build.VERSION.SDK_INT)
            .put("lastError", lastError)
            .put("events", events)
    }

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
        recordDiagnostic("bridge_start", "called")
        try {
            if (started.compareAndSet(false, true)) {
                if (!pairReceiverReady) registerPairReceiver(context.applicationContext ?: context)
                serverStatus = "broadcast_ready"
                recordDiagnostic("bridge_transport", "mode=explicit_broadcast_request_reply")
            } else {
                recordDiagnostic("bridge_start", "already_started")
            }
        } catch (t: Throwable) {
            started.set(false)
            serverStatus = "start_failed"
            recordFailure("bridge_start", t)
            throw t
        }
    }

    fun captureEnabled(): Boolean = captureEnabled

    private fun registerPairReceiver(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    ACTION_PAIR -> {
                        val secret = intent.getStringExtra("pair_secret").orEmpty()
                        if (secret.length in 32..128) {
                            val current = pairedSecret
                            if (current.isNullOrBlank() || constantTimeEquals(current, secret)) {
                                pairedSecret = secret
                                captureEnabled = true
                                recordDiagnostic("pair_received", "secret_length_valid=true")
                            } else {
                                recordDiagnostic("pair_received", "rejected_existing_pair_mismatch=true")
                            }
                        } else {
                            recordDiagnostic("pair_received", "rejected_secret_length=${secret.length}")
                        }
                    }
                    ACTION_COMMAND -> {
                        val app = ctx?.applicationContext ?: ctx
                        if (app != null && intent != null) dispatchBroadcastCommand(app, intent)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_PAIR)
            addAction(ACTION_COMMAND)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, filter)
            }
            pairReceiverReady = true
            recordDiagnostic("pair_receiver", "registered")
        } catch (t: Throwable) {
            pairReceiverReady = false
            recordFailure("pair_receiver_register", t)
            throw t
        }
    }

    /**
     * Explicit broadcast request/response IPC. Authentication uses the app-generated
     * pairing secret; the Douyin token never leaves this process.
     */
    private fun dispatchBroadcastCommand(context: Context, intent: Intent) {
        val secret = intent.getStringExtra("pair_secret").orEmpty()
        val requestId = intent.getStringExtra("request_id").orEmpty()
        val payload = intent.getStringExtra("payload").orEmpty()
        if (secret.length !in 32..128 || requestId.isBlank() || payload.isBlank() || payload.length > 32_768) {
            recordDiagnostic("broadcast_command_rejected", "reason=invalid_fields request_id_present=${requestId.isNotBlank()} payload_length=${payload.length}")
            return
        }

        val current = pairedSecret
        if (!current.isNullOrBlank() && !constantTimeEquals(current, secret)) {
            recordDiagnostic("broadcast_command_rejected", "reason=pair_secret_mismatch")
            return
        }
        pairedSecret = secret
        captureEnabled = true

        val op = runCatching { JSONObject(payload).optString("op", "unknown") }.getOrDefault("invalid")
        recordDiagnostic("broadcast_command_received", "op=$op request_id_present=true")
        runCatching {
            worker.execute {
                val response = try {
                    ipcRequestCount++
                    recordDiagnostic("ipc_request", "count=$ipcRequestCount op=$op transport=broadcast")
                    handleMessage(JSONObject(payload).put("secret", secret))
                } catch (t: Throwable) {
                    recordFailure("broadcast_ipc_handle", t)
                    JSONObject().put("ok", false).put("error", t.message ?: "本机广播桥接请求失败")
                }

                sendAiboReply(context,
                    Intent(ACTION_RESULT)
                        .setPackage(AIBO_PACKAGE)
                        .putExtra("request_id", requestId)
                        .putExtra("pair_secret", secret)
                        .putExtra("payload", response.toString())
                )
                recordDiagnostic("broadcast_reply_sent", "op=$op ok=${response.optBoolean("ok")}")
            }
        }.onFailure {
            recordFailure("broadcast_dispatch", it)
            val response = JSONObject().put("ok", false).put("error", "抖音进程无法调度广播查询任务。")
            sendAiboReply(context,
                Intent(ACTION_RESULT)
                    .setPackage(AIBO_PACKAGE)
                    .putExtra("request_id", requestId)
                    .putExtra("pair_secret", secret)
                    .putExtra("payload", response.toString())
            )
        }
    }

    /** Deliver the IPC reply without cached-process broadcast deferral on Android 14+. */
    private fun sendAiboReply(context: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= 34) {
            val options = BroadcastOptions.makeBasic()
                .setDeferralPolicy(BroadcastOptions.DEFERRAL_POLICY_NONE)
            context.sendBroadcast(intent, null, options.toBundle())
            recordDiagnostic("broadcast_reply_policy", "deferral=none api=${Build.VERSION.SDK_INT}")
        } else {
            context.sendBroadcast(intent)
            recordDiagnostic("broadcast_reply_policy", "deferral=platform_default api=${Build.VERSION.SDK_INT}")
        }
    }

    /**
     * Called for every hooked OkHttp Request.Builder.build(). Only sanitized host/path
     * metadata is recorded. Auth values are never logged or returned over IPC.
     */
    /** Observe standard OkHttp requests without recording any header values. */
    fun observeRequest(request: Any) {
        val urlObject = runCatching {
            request.javaClass.methods.firstOrNull { it.name == "url" && it.parameterCount == 0 }?.invoke(request)
        }.getOrNull()
        val host = runCatching {
            urlObject?.javaClass?.methods?.firstOrNull { it.name == "host" && it.parameterCount == 0 }
                ?.invoke(urlObject)?.toString()
        }.getOrNull().orEmpty().lowercase()
        val rawPath = runCatching {
            urlObject?.javaClass?.methods?.firstOrNull { it.name == "encodedPath" && it.parameterCount == 0 }
                ?.invoke(urlObject)?.toString()
        }.getOrNull().orEmpty()
        val headers = runCatching {
            request.javaClass.getMethod("headers").invoke(request)
        }.getOrNull()
        if (headers == null) {
            recordObservedRequest("okhttp", host, rawPath, "", false, false, false)
            return
        }
        val token = runCatching {
            headers.javaClass.getMethod("get", String::class.java)
                .invoke(headers, "X-Tt-Token") as? String
        }.getOrNull().orEmpty()
        val cookiePresent = runCatching {
            (headers.javaClass.getMethod("get", String::class.java)
                .invoke(headers, "Cookie") as? String).isNullOrBlank().not()
        }.getOrDefault(false)
        val authorizationPresent = runCatching {
            (headers.javaClass.getMethod("get", String::class.java)
                .invoke(headers, "Authorization") as? String).isNullOrBlank().not()
        }.getOrDefault(false)
        recordObservedRequest("okhttp", host, rawPath, token, cookiePresent, authorizationPresent, true)
    }

    /**
     * Douyin also uses ByteDance's own Retrofit/TTNet request model.
     * Inspect only host, sanitized path, and auth-header presence; never log header values.
     */
    fun observeByteDanceRequest(request: Any) {
        val rawUrl = runCatching {
            request.javaClass.methods.firstOrNull { it.name == "getUrl" && it.parameterCount == 0 }
                ?.invoke(request)?.toString()
        }.getOrNull().orEmpty()
        val uri = runCatching { URI(rawUrl) }.getOrNull()
        val host = (uri?.host ?: runCatching {
            request.javaClass.methods.firstOrNull { it.name == "getHost" && it.parameterCount == 0 }
                ?.invoke(request)?.toString()
        }.getOrNull().orEmpty()).orEmpty().lowercase()
        val rawPath = uri?.rawPath ?: runCatching {
            request.javaClass.methods.firstOrNull { it.name == "getPath" && it.parameterCount == 0 }
                ?.invoke(request)?.toString()
        }.getOrNull().orEmpty()
        val headers = runCatching {
            request.javaClass.methods.firstOrNull { it.name == "getHeaders" && it.parameterCount == 0 }
                ?.invoke(request)
        }.getOrNull()
        if (headers !is Iterable<*>) {
            recordObservedRequest("bytedance_retrofit", host, rawPath, "", false, false, false)
            return
        }
        var token = ""
        var cookiePresent = false
        var authorizationPresent = false
        headers.forEach { header ->
            if (header != null) {
                val name = runCatching {
                    header.javaClass.methods.firstOrNull { it.name == "getName" && it.parameterCount == 0 }
                        ?.invoke(header)?.toString()
                }.getOrNull().orEmpty()
                when {
                    name.equals("X-Tt-Token", ignoreCase = true) -> {
                        token = runCatching {
                            header.javaClass.methods.firstOrNull { it.name == "getValue" && it.parameterCount == 0 }
                                ?.invoke(header)?.toString()
                        }.getOrNull().orEmpty()
                    }
                    name.equals("Cookie", ignoreCase = true) -> {
                        cookiePresent = runCatching {
                            header.javaClass.methods.firstOrNull { it.name == "getValue" && it.parameterCount == 0 }
                                ?.invoke(header)?.toString()?.isNotBlank() == true
                        }.getOrDefault(false)
                    }
                    name.equals("Authorization", ignoreCase = true) -> {
                        authorizationPresent = runCatching {
                            header.javaClass.methods.firstOrNull { it.name == "getValue" && it.parameterCount == 0 }
                                ?.invoke(header)?.toString()?.isNotBlank() == true
                        }.getOrDefault(false)
                    }
                }
            }
        }
        recordObservedRequest("bytedance_retrofit", host, rawPath, token, cookiePresent, authorizationPresent, true)
    }

    private fun recordObservedRequest(
        source: String,
        host: String,
        rawPath: String,
        token: String,
        cookiePresent: Boolean,
        authorizationPresent: Boolean,
        headersAvailable: Boolean
    ) {
        observedRequestCount++
        val safePath = rawPath
            .replace(Regex("/[0-9]{5,}"), "/<id>")
            .replace(Regex("/[A-Za-z0-9_-]{20,}"), "/<id>")
            .take(120)
            .ifBlank { "<path_unavailable>" }
        if (!headersAvailable) {
            lastObservedRequest = "source=$source host=${host.ifBlank { "unknown" }} path=$safePath headers=unavailable"
            recordDiagnostic("network_request", "count=$observedRequestCount $lastObservedRequest")
            lastCaptureResult = "headers_unavailable"
            return
        }

        val trustedHost = isTrustedDouyinHost(host)
        if (trustedHost) douyinDomainRequestCount++
        val tokenPresent = token.isNotBlank()
        val authHeaderPresent = tokenPresent || cookiePresent || authorizationPresent
        if (trustedHost && authHeaderPresent) requestWithAuthHeaderCount++

        lastObservedRequest = "source=$source host=${host.ifBlank { "unknown" }} path=$safePath x_tt_token_present=$tokenPresent cookie_present=$cookiePresent authorization_present=$authorizationPresent capture_active=$captureEnabled"
        recordDiagnostic("network_request", "count=$observedRequestCount $lastObservedRequest trusted_host=$trustedHost")

        if (!captureEnabled) {
            lastCaptureResult = "waiting_for_explicit_pairing"
            return
        }
        if (!tokenPresent) {
            if (trustedHost) {
                lastCaptureResult = if (cookiePresent || authorizationPresent) {
                    "alternate_auth_header_present_no_x_tt_token"
                } else {
                    "trusted_request_without_x_tt_token"
                }
                recordDiagnostic(
                    "token_not_found",
                    "host=$host path=$safePath reason=x_tt_token_absent cookie_present=$cookiePresent authorization_present=$authorizationPresent"
                )
            }
            return
        }
        if (!trustedHost) {
            lastCaptureResult = "rejected_untrusted_host"
            recordDiagnostic("token_not_captured", "reason=untrusted_host host=$host")
            return
        }
        if (!isTrustedFanHost(host)) {
            lastCaptureResult = "ignored_non_fandom_host"
            recordDiagnostic("token_not_captured", "reason=non_fandom_host host=$host")
            return
        }
        captureToken(token, host, safePath)
    }

    private fun isTrustedFanHost(host: String): Boolean =
        host == "fandom.starplaylet.com" || host.endsWith(".starplaylet.com")

    private fun isTrustedDouyinHost(host: String): Boolean =
        host == "fandom.starplaylet.com" ||
            host == "starplaylet.com" ||
            host.endsWith(".starplaylet.com") ||
            host == "amemv.com" ||
            host.endsWith(".amemv.com") ||
            host == "snssdk.com" ||
            host.endsWith(".snssdk.com") ||
            host == "douyin.com" ||
            host.endsWith(".douyin.com")

    private fun captureToken(value: String?, sourceHost: String, sourcePath: String) {
        if (!captureEnabled) {
            lastCaptureResult = "capture_not_enabled"
            return
        }
        if (!isTrustedFanHost(sourceHost)) {
            lastCaptureResult = "rejected_untrusted_host"
            recordDiagnostic("token_not_captured", "reason=untrusted_host host=$sourceHost")
            return
        }
        val token = value.orEmpty().trim()
        if (token.isBlank()) {
            lastCaptureResult = "empty_header"
            recordDiagnostic("token_not_captured", "reason=empty_header host=$sourceHost")
            return
        }
        if (token.length !in 40..4096) {
            lastCaptureResult = "invalid_header_length"
            recordDiagnostic("token_not_captured", "reason=length_out_of_range host=$sourceHost length=${token.length}")
            return
        }
        val firstCapture = capturedToken.isNullOrBlank()
        capturedToken = token
        capturedAt = System.currentTimeMillis()
        capturedTokenCount++
        lastCaptureResult = "captured"
        lastCaptureSource = "$sourceHost$sourcePath"
        if (firstCapture) {
            recordDiagnostic("token_capture", "captured=true source_host=$sourceHost source_path=$sourcePath length=${token.length}")
        } else {
            recordDiagnostic("token_refresh", "source_host=$sourceHost source_path=$sourcePath length=${token.length}")
        }
    }

    /**
     * Keep the loopback listener recoverable. A valid pairing broadcast is also a
     * lightweight opportunity to restart the listener if its accept thread exited.
     */
    private fun ensureServerRunning(reason: String) {
        synchronized(serverLifecycleLock) {
            val currentThread = serverThread
            val currentListener = listener
            if (currentThread?.isAlive == true) {
                recordDiagnostic(
                    "server_recovery",
                    "action=keep reason=$reason thread_alive=true listener_bound=${currentListener?.let { it.isBound && !it.isClosed } == true} status=$serverStatus"
                )
                return
            }

            runCatching { currentListener?.close() }
            listener = null
            started.set(true)
            serverStatus = "starting"
            serverStartCount += 1
            val nextThread = Thread({ runServer() }, "AiboFanQueryServer").apply {
                isDaemon = true
            }
            serverThread = nextThread
            recordDiagnostic(
                "server_recovery",
                "action=start reason=$reason start_count=$serverStartCount previous_thread_alive=false"
            )
            nextThread.start()
        }
    }

    private fun runServer() {
        val currentThread = Thread.currentThread()
        var boundServer: ServerSocket? = null
        try {
            val server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 12)
            }
            boundServer = server
            synchronized(serverLifecycleLock) {
                if (serverThread !== currentThread) {
                    runCatching { server.close() }
                    return
                }
                listener = server
                serverStartedAt = System.currentTimeMillis()
                serverStatus = "listening_127.0.0.1:$PORT"
                recordDiagnostic("server", "$serverStatus thread_alive=true")
            }

            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (e: SocketException) {
                    if (server.isClosed) break
                    recordFailure("server_accept_socket", e)
                    continue
                } catch (t: Throwable) {
                    if (server.isClosed) break
                    recordFailure("server_accept", t)
                    runCatching { Thread.sleep(100) }
                    continue
                }
                serverAcceptedCount += 1
                lastServerAcceptAt = System.currentTimeMillis()
                recordDiagnostic("server_client_accepted", "count=$serverAcceptedCount")
                runCatching { worker.execute { handleClient(client) } }
                    .onFailure {
                        recordFailure("server_dispatch_client", it)
                        runCatching { client.close() }
                    }
            }
        } catch (t: Throwable) {
            synchronized(serverLifecycleLock) {
                if (serverThread === currentThread) serverStatus = "bind_failed"
            }
            recordFailure("server_bind_or_run_127001_$PORT", t)
        } finally {
            runCatching { boundServer?.close() }
            synchronized(serverLifecycleLock) {
                if (serverThread === currentThread) {
                    listener = null
                    if (serverStatus.startsWith("listening_") || serverStatus == "starting") {
                        serverStatus = "stopped"
                    }
                    started.set(false)
                    serverThread = null
                    recordDiagnostic("server_thread_exit", "status=$serverStatus restart_ready=true")
                }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 90_000
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(client.getOutputStream(), Charsets.UTF_8))
            val line = reader.readLine()?.take(16_384) ?: return
            val response = try {
                val message = JSONObject(line)
                ipcRequestCount++
                recordDiagnostic("ipc_request", "count=$ipcRequestCount op=${message.optString("op", "unknown")}")
                handleMessage(message)
            } catch (e: Exception) {
                recordFailure("ipc_handle", e)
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
            "status" -> {
                recordDiagnostic("status_requested", "paired=true")
                JSONObject()
                    .put("ok", true)
                    .put("paired", true)
                    .put("captureActive", captureEnabled)
                    .put("tokenReady", !capturedToken.isNullOrBlank())
                    .put("capturedAgoSeconds", if (capturedAt > 0) ((System.currentTimeMillis() - capturedAt) / 1000L) else JSONObject.NULL)
                    .put("diag", diagnosticsJson())
            }
            "query" -> {
                val token = capturedToken.orEmpty()
                recordDiagnostic("query_requested", "input_type=${classifyInput(message.optString("input"))}")
                if (token.isBlank()) {
                    recordDiagnostic("query_blocked", "reason=no_captured_login_token")
                    JSONObject()
                        .put("ok", false)
                        .put("error", "桥接已连接，但尚未捕获登录态。保持抖音登录，打开一次旭旭宝宝直播间的粉丝团/灯牌页面，再回到这里刷新连接。")
                        .put("diag", diagnosticsJson())
                } else {
                    try {
                        queryFanClub(message.optString("input"), token)
                            .put("diag", diagnosticsJson())
                    } catch (t: Throwable) {
                        recordFailure("fanclub_query", t)
                        JSONObject()
                            .put("ok", false)
                            .put("error", t.message ?: t.javaClass.simpleName)
                            .put("diag", diagnosticsJson())
                    }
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

    private fun classifyInput(value: String): String = when {
        value.contains("http://", true) || value.contains("https://", true) -> "douyin_url"
        secUidPattern.matcher(value).find() -> "sec_uid_or_profile_url"
        value.trim().removePrefix("@").matches(Regex("[0-9]{6,20}")) -> "numeric_douyin_id_or_uid"
        value.trim().removePrefix("@").matches(Regex("[A-Za-z0-9._-]{4,30}")) -> "douyin_unique_id"
        else -> "unrecognized"
    }

    private fun queryFanClub(rawInput: String, token: String): JSONObject {
        recordDiagnostic("query_stage", "resolve_target_identity")
        val loader = hostLoader ?: throw IllegalStateException("抖音进程尚未就绪，请重新打开抖音。")
        val identity = resolveIdentity(rawInput, token, loader)
        recordDiagnostic("query_stage", "target_identity_resolved uid_digits=${identity.uid.length} nickname_present=${identity.nickname.isNotBlank()}")
        recordDiagnostic("query_stage", "resolve_anchor_xuxu")
        val anchorUid = resolveAnchorUid(token, loader)
        recordDiagnostic("query_stage", "anchor_resolved uid_digits=${anchorUid.length}")
        recordDiagnostic("query_stage", "request_fandom_calendar")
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
        recordDiagnostic("fandom_calendar", "status=0 fandom_id_present=${fandomId.isNotBlank()}")
        if (fandomId.isBlank()) throw IllegalStateException("旭旭宝宝粉丝团 ID 为空，暂时无法查询。")

        recordDiagnostic("query_stage", "request_target_fandom_membership_meta")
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
        // Separate confirmed membership from a badge-only record.
        val isAnchor = identity.uid == anchorUid
        val member = (joinedDays ?: 0) > 0 || isAnchor
        val badgeOnly = !member && ((medalCount ?: 0) > 0 || badge != null)
        recordDiagnostic("fandom_meta", "status=0 meta_present=${metaResponse.has("personal_fandom_meta")} badge_present=${badge != null} level_present=${level != null} joined_days_present=${joinedDays != null} badge_status_present=${badgeStatus != null} is_anchor=$isAnchor badge_only=$badgeOnly")
        val pay = runCatching { fetchPayGrade(identity.uid, token) }
            .onFailure { recordFailure("pay_grade_optional", it) }
            .getOrNull()
        recordDiagnostic("query_result", "membership=$member level_present=${level != null} pay_level_present=${pay?.optIntNullable("payLevel") != null}")

        return JSONObject()
            .put("ok", true)
            .put("uid", identity.uid)
            .put("nickname", meta.optString("nick_name").ifBlank { identity.nickname.ifBlank { "抖音用户" } })
            .put("uniqueId", identity.uniqueId)
            .put("secUid", identity.secUid)
            .put("isMember", member)
            .put("badgeOnly", badgeOnly)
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
        recordDiagnostic("identity_input", "type=${classifyInput(value)} length=${value.length}")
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

        // Numeric IDs must be checked before the general unique_id pattern,
        // because an all-digit string also matches [A-Za-z0-9._-].
        if (handle.matches(Regex("[0-9]{6,20}"))) {
            // A numeric input can be either a numeric Douyin ID (unique_id/short_id) or a UID.
            // Resolve an exact account-handle match first; never treat a Douyin ID as target_uid.
            val legacy = runCatching { fetchLegacyProfile("unique_id", handle) }.getOrNull()
            if (legacy != null) {
                val legacyIds = listOf(
                    legacy.optString("unique_id"),
                    legacy.optString("short_id"),
                    legacy.optString("display_id")
                )
                val matchedId = legacyIds.firstOrNull { it.trim().equals(handle, true) }
                val uid = firstNonBlank(legacy.optString("uid"), legacy.optString("id_str"), legacy.optString("id"))
                if (matchedId != null && uid.isDigitsOnly()) {
                    recordDiagnostic("identity_resolved", "source=legacy_numeric_handle uid_digits=${uid.length}")
                    return UserIdentity(
                        uid,
                        legacy.optString("nickname"),
                        firstNonBlank(legacy.optString("unique_id"), matchedId),
                        legacy.optString("sec_uid")
                    )
                }
            }

            recordDiagnostic("identity_numeric_search", "source=in_app_exact_search started=true")
            val searched = runCatching { searchExactHandle(handle, loader) }
                .onSuccess {
                    recordDiagnostic("identity_resolved", "source=in_app_numeric_handle_search uid_digits=${it.uid.length}")
                }
                .onFailure {
                    recordDiagnostic("identity_numeric_search", "exact_match=false error=${it.javaClass.simpleName}")
                }
                .getOrNull()
            if (searched != null) return searched

            // Only use the number as a UID after exact numeric Douyin-ID lookup found no match.
            recordDiagnostic("identity_numeric_fallback", "source=uid_lookup")
            return runCatching { identityByUid(handle, token) }.getOrElse { error ->
                recordDiagnostic("identity_uid_lookup", "matched=false error=${error.javaClass.simpleName}")
                throw IllegalArgumentException(
                    "这个数字没有匹配到精确的抖音号，也没有作为 UID 查询成功。请核对号码，或粘贴对方的抖音主页分享链接。"
                )
            }
        }

        if (handle.matches(Regex("[A-Za-z0-9._-]{4,30}"))) {
            // Try the legacy profile endpoint first, then Douyin's in-process search API.
            val legacy = runCatching { fetchLegacyProfile("unique_id", handle) }.getOrNull()
            if (legacy != null && legacy.optString("unique_id").equals(handle, true)) {
                val uid = firstNonBlank(legacy.optString("uid"), legacy.optString("id_str"), legacy.optString("id"))
                if (uid.isDigitsOnly()) {
                    return UserIdentity(uid, legacy.optString("nickname"), legacy.optString("unique_id"), legacy.optString("sec_uid"))
                }
            }
            return searchExactHandle(handle, loader)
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
        val matches = mutableListOf<UserIdentity>()
        for (i in 0 until users.length()) {
            val user = users.optJSONObject(i) ?: continue
            val identifiers = listOf(
                user.optString("unique_id"),
                user.optString("short_id"),
                user.optString("display_id")
            ).map { it.trim() }
            val matchedId = identifiers.firstOrNull { it.equals(handle, true) } ?: continue
            val uid = firstNonBlank(user.optString("uid"), user.optString("id_str"), user.optString("id"))
            if (!uid.isDigitsOnly()) continue
            matches.add(
                UserIdentity(
                    uid,
                    user.optString("nickname"),
                    firstNonBlank(user.optString("unique_id"), matchedId),
                    user.optString("sec_uid")
                )
            )
        }

        val distinctMatches = matches.distinctBy { it.uid }
        if (distinctMatches.size == 1) return distinctMatches.single()
        if (distinctMatches.size > 1) {
            throw IllegalArgumentException("这个数字匹配到多个账号，无法安全确定目标。请粘贴对方的抖音主页分享链接。")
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
            if (root.optInt("status_code", -1) != 0) {
                recordDiagnostic("legacy_profile", "kind=$kind status=${root.optInt("status_code", -1)}")
                null
            } else {
                root.optJSONObject("user_info")
            }
        }.onFailure {
            recordDiagnostic("legacy_profile", "kind=$kind failed=${it.javaClass.simpleName}")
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
            recordDiagnostic("api_response", "host=$originHost http=$code bytes=${body.length}")
            if (code !in 200..299) throw IllegalStateException("抖音接口 HTTP $code")
            return JSONObject(body).also {
                recordDiagnostic("api_json", "host=$originHost status=${it.optInt("status_code", -1)}")
            }
        } catch (t: Throwable) {
            recordFailure("api_request_$originHost", t)
            throw t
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

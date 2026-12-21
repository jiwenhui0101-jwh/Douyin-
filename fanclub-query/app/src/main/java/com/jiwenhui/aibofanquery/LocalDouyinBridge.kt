package com.jiwenhui.aibofanquery

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import android.util.Base64

/** Client side of the authenticated loopback bridge. The raw token is never received here. */
object LocalDouyinBridge {
    private const val PREFS = "aibo_local_bridge"
    private const val SECRET_KEY = "pair_secret"
    private const val DOUYIN_PACKAGE = "com.ss.android.ugc.aweme"
    private const val PORT = 19462
    private const val ACTION_PAIR = "com.jiwenhui.aibofanquery.action.PAIR_LOCAL_BRIDGE"

    fun connect(context: Context): String {
        val secret = getOrCreateSecret(context)
        context.sendBroadcast(
            Intent(ACTION_PAIR)
                .setPackage(DOUYIN_PACKAGE)
                .putExtra("pair_secret", secret)
        )
        val reply = request(secret, JSONObject().put("op", "status"))
        if (!reply.optBoolean("ok")) throw QueryException(reply.optString("error", "本机连接失败。"))
        return when {
            reply.optBoolean("tokenReady") -> "已连接抖音，登录态已就绪。"
            else -> "已连接抖音，正在等待登录态。请打开抖音内任意粉丝团/灯牌页面，再回来刷新连接。"
        }
    }

    fun status(context: Context): String = connect(context)

    fun query(context: Context, input: String): FanQueryResult {
        val secret = getOrCreateSecret(context)
        context.sendBroadcast(
            Intent(ACTION_PAIR)
                .setPackage(DOUYIN_PACKAGE)
                .putExtra("pair_secret", secret)
        )
        val response = request(secret, JSONObject().put("op", "query").put("input", input))
        if (!response.optBoolean("ok")) {
            throw QueryException(response.optString("error").ifBlank { "查询失败，请检查抖音连接状态。" })
        }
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

    private fun request(secret: String, message: JSONObject): JSONObject {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress("127.0.0.1", PORT), 2_500)
            socket.soTimeout = 90_000
            val payload = JSONObject(message.toString()).put("secret", secret)
            val writer = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)
            writer.write(payload.toString())
            writer.newLine()
            writer.flush()
            val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
            val line = reader.readLine() ?: throw QueryException("抖音本机桥接没有返回数据。")
            return JSONObject(line)
        } catch (e: QueryException) {
            throw e
        } catch (_: Exception) {
            throw QueryException("无法连接抖音进程。请先在 LSPosed 中启用“爱播粉丝团查询”，勾选抖音作用域并重启抖音，再返回点击连接。")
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
        return secret
    }

    private fun JSONObject.intOrNull(key: String): Int? =
        if (!has(key) || isNull(key)) null else optInt(key)
}

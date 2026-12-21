package com.jiwenhui.aibofanquery

import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local, user-copyable troubleshooting log.
 * Never records cookies, X-Tt-Token, pairing secrets, raw query input, UID or profile data.
 */
object DiagnosticLog {
    private const val TAG = "AiboFanQueryDiag"
    private const val PREFS = "aibo_fan_query_diagnostics"
    private const val KEY_LOG = "events"
    private const val MAX_CHARS = 24_000
    private val lock = Any()

    fun add(context: Context, stage: String, detail: String) {
        try {
            val safe = redact(detail).take(700)
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val line = "$timestamp [$stage] $safe"
            synchronized(lock) {
                val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val old = prefs.getString(KEY_LOG, "").orEmpty()
                // Important: append the first line when the store is empty.
                val combined = (if (old.isBlank()) line else "$old\n$line").takeLast(MAX_CHARS)
                if (!prefs.edit().putString(KEY_LOG, combined).commit()) {
                    Log.e(TAG, "SharedPreferences commit returned false at stage=$stage")
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to write diagnostic event at stage=$stage", t)
        }
    }

    fun read(context: Context): String = try {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LOG, "").orEmpty()
    } catch (t: Throwable) {
        Log.e(TAG, "Unable to read diagnostic events", t)
        "[诊断日志读取失败：\${t.javaClass.simpleName}]"
    }

    fun clear(context: Context) {
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_LOG).commit()
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to clear diagnostic events", t)
        }
    }

    fun selfTest(context: Context): String {
        val marker = "write_read_\${System.currentTimeMillis()}"
        add(context, "self_test", marker)
        val current = read(context)
        return if (current.contains(marker)) {
            "日志写入和读取正常（当前 \${current.length} 个字符）。"
        } else {
            "日志自检失败：写入后没有读到本次测试记录。"
        }
    }

    fun classifyInput(value: String): String = when {
        value.contains("http://", true) || value.contains("https://", true) -> "抖音链接"
        value.contains("MS4wLjAB") -> "主页标识"
        value.trim().removePrefix("@").matches(Regex("[0-9]{6,20}")) -> "数字抖音号或UID"
        value.trim().removePrefix("@").matches(Regex("[A-Za-z0-9._-]{4,30}")) -> "抖音唯一号"
        else -> "未识别格式"
    }

    private fun redact(value: String): String {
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
}

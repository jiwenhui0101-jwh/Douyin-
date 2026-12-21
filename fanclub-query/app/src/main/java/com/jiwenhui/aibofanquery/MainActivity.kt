package com.jiwenhui.aibofanquery

import android.os.Bundle
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Ink = Color(0xFF10121B)
private val Panel = Color(0xFF1B1F2D)
private val Panel2 = Color(0xFF22283A)
private val Accent = Color(0xFFFFC857)
private val SoftText = Color(0xFFB9C0D0)
private val Good = Color(0xFF57D6A0)
private val Bad = Color(0xFFFF7777)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep Douyin's activity visible underneath this translucent Aibo task.
        // A visible activity behind a translucent activity is a visible process on Android,
        // avoiding cached-process freezing of Douyin's in-process LSPosed receiver.
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0f)
        window.decorView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        DiagnosticLog.add(this, "activity", "window_translucent=true task_affinity=com.ss.android.ugc.aweme")
        setContent {
            val colors = darkColorScheme(
                primary = Accent,
                onPrimary = Ink,
                secondary = Color(0xFF92A9FF),
                background = Ink,
                surface = Panel,
                onSurface = Color(0xFFF4F5F8),
                onBackground = Color(0xFFF4F5F8),
                error = Bad
            )
            MaterialTheme(colorScheme = colors) {
                Surface(modifier = Modifier.fillMaxSize(), color = Ink.copy(alpha = 0.86f)) {
                    FanQueryScreen()
                }
            }
        }
    }
}

@Composable
private fun FanQueryScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var connectionStatus by remember { mutableStateOf("尚未连接抖音") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<FanQueryResult?>(null) }
    var diagnostics by remember { mutableStateOf(DiagnosticLog.read(context)) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Ink.copy(alpha = 0.84f))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(Accent, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text("爱", color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Black)
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("爱播 · 粉丝团查询", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("只查询旭旭宝宝粉丝团", color = SoftText, fontSize = 12.sp)
            }
            Text(
                "只读查询",
                color = Good,
                fontSize = 11.sp,
                modifier = Modifier
                    .background(Color(0xFF17382F), RoundedCornerShape(30.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Panel.copy(alpha = 0.94f)),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("查询目标", color = SoftText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("旭旭宝宝", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text("抖音号  @${DouyinApi.ANCHOR_DOUYIN_ID}", color = Accent, fontSize = 13.sp)
                Text("主播 UID 会根据抖音号自动解析，不再依赖硬编码数字。", color = SoftText, fontSize = 12.sp)
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Panel.copy(alpha = 0.94f)),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("输入要查询的用户", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        error = ""
                        info = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4,
                    placeholder = {
                        Text("输入数字 UID、抖音号，或粘贴主页/分享链接", color = SoftText)
                    },
                    supportingText = {
                        Text("支持抖音号、数字 UID、个人主页链接和抖音分享短链；会自动解析数字 UID。", color = SoftText)
                    },
                    shape = RoundedCornerShape(12.dp)
                )
                Button(
                    onClick = {
                        error = ""
                        info = ""
                        result = null
                        if (input.isBlank()) {
                            error = "请先输入要查询的抖音用户。"
                        } else {
                            DiagnosticLog.add(context, "ui", "query_clicked input_type=${DiagnosticLog.classifyInput(input)}")
                            busy = true
                            scope.launch {
                                try {
                                    val found = withContext(Dispatchers.IO) {
                                        LocalDouyinBridge.query(context, input.trim())
                                    }
                                    result = found
                                    connectionStatus = "已连接抖音，查询完成。"
                                } catch (e: Exception) {
                                    error = e.message ?: "查询失败，请检查抖音连接状态。"
                                    DiagnosticLog.add(context, "ui", "query_failed ${e.javaClass.simpleName}: ${e.message.orEmpty()}")
                                } finally {
                                    diagnostics = DiagnosticLog.read(context)
                                    busy = false
                                }
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(13.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(19.dp),
                            color = Ink,
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("正在查询…", fontWeight = FontWeight.Bold)
                    } else {
                        androidx.compose.material3.Icon(Icons.Default.Search, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("查询旭旭宝宝粉丝团", fontWeight = FontWeight.Bold)
                    }
                }
                if (error.isNotBlank()) {
                    Text(error, color = Bad, fontSize = 13.sp)
                }
                if (info.isNotBlank()) {
                    Text(info, color = SoftText, fontSize = 12.sp)
                }
            }
        }

        if (result != null) {
            QueryResultCard(result!!)
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Panel.copy(alpha = 0.94f)),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Icon(
                        Icons.Default.Security,
                        contentDescription = null,
                        tint = Accent
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("本机抖音自动连接", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
                Text(
                    "需要 Root + LSPosed，并在 LSPosed 中启用本模块、勾选抖音作用域。连接后由抖音进程本机完成只读查询；原始登录凭证只在抖音进程内存中使用，不会传到爱播 APK。",
                    color = SoftText,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                Button(
                    onClick = {
                        DiagnosticLog.add(context, "ui", "connect_check_clicked")
                        diagnostics = DiagnosticLog.read(context)
                        busy = true
                        error = ""
                        info = ""
                        connectionStatus = "正在检测抖音本机桥接…"
                        scope.launch {
                            try {
                                connectionStatus = withContext(Dispatchers.IO) {
                                    LocalDouyinBridge.connect(context)
                                }
                                info = connectionStatus
                            } catch (e: Exception) {
                                connectionStatus = "桥接未连接"
                                error = e.message ?: "连接抖音失败。"
                                DiagnosticLog.add(context, "ui", "connect_check_failed ${e.javaClass.simpleName}: ${e.message.orEmpty()}")
                            } finally {
                                diagnostics = DiagnosticLog.read(context)
                                busy = false
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Ink)
                ) {
                    androidx.compose.material3.Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("连接检测 / 刷新登录态")
                }
                Text(
                    connectionStatus,
                    color = if (connectionStatus.startsWith("已连接")) Good else Accent,
                    fontSize = 12.sp
                )
                Text(
                    "使用顺序：先打开抖音并登录，再打开爱播。爱播会以半透明窗口覆盖在抖音上，不用分屏；请不要从最近任务中清除抖音。先点击连接检测，再进入粉丝团/灯牌页面捕获登录态，返回爱播直接查询。",
                    color = SoftText,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
                OutlinedButton(
                    onClick = {
                        val logText = DiagnosticLog.read(context).ifBlank { "暂无诊断记录，请先点击连接检测或执行一次查询。" }
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        if (clipboard != null) {
                            clipboard.setPrimaryClip(ClipData.newPlainText("爱播粉丝团查询诊断日志", logText))
                            Toast.makeText(context, "诊断日志已复制，可以粘贴发给我。", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "系统剪贴板不可用。", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    androidx.compose.material3.Icon(Icons.Default.ContentPaste, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("复制诊断日志")
                }
                OutlinedButton(
                    onClick = {
                        val message = DiagnosticLog.selfTest(context)
                        diagnostics = DiagnosticLog.read(context)
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("日志写入自检")
                }
                OutlinedButton(
                    onClick = {
                        DiagnosticLog.clear(context)
                        diagnostics = ""
                        Toast.makeText(context, "旧诊断日志已清空。", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("清空旧诊断日志")
                }
                if (diagnostics.isNotBlank()) {
                    Text(
                        "最近诊断记录（复制按钮会复制完整日志）：",
                        color = SoftText,
                        fontSize = 11.sp
                    )
                    Text(
                        diagnostics.lines().takeLast(12).joinToString("\n"),
                        color = Color(0xFF8993A9),
                        fontSize = 9.sp,
                        lineHeight = 12.sp
                    )
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Panel2.copy(alpha = 0.92f)),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("结果说明", fontWeight = FontWeight.Bold)
                Text("• 只有粉丝团接口成功返回后，才会给出“已加入 / 未查到加入记录”。", color = SoftText, fontSize = 12.sp)
                Text("• 灯牌等级、加入天数、连续签到和消费等级以接口实际返回为准。", color = SoftText, fontSize = 12.sp)
                Text("• 如果凭证失效、用户 UID 解析失败或接口报错，会显示错误原因，不会误报成非粉丝。", color = SoftText, fontSize = 12.sp)
            }
        }

        Text(
            "Aibo Fan Query 0.2.12 · Translucent Background IPC + 0.2.8 UID",
            color = Color(0xFF70798D),
            fontSize = 11.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 4.dp)
        )
    }
}

@Composable
private fun QueryResultCard(data: FanQueryResult) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Panel.copy(alpha = 0.94f)),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Icon(
                    if (data.isMember) Icons.Default.CheckCircle else Icons.Default.Star,
                    contentDescription = null,
                    tint = if (data.isMember) Good else SoftText
                )
                Spacer(Modifier.width(8.dp))
                Text("查询结果", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
            Text(
                data.nickname,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold
            )
            if (data.uniqueId.isNotBlank()) {
                Text("@${data.uniqueId}", color = Accent, fontSize = 13.sp)
            }
            Text("UID：${data.uid}", color = SoftText, fontSize = 12.sp)
            Divider(color = Color(0xFF343B50))
            Text(
                if (data.isMember) "已确认加入旭旭宝宝粉丝团" else if ((data.lightMedalCount ?: 0) > 0 || (data.badgeStatus ?: 0) > 0 || data.level != null) "检测到灯牌资料，但未确认加入粉丝团" else "接口未查到加入记录",
                color = if (data.isMember) Good else SoftText,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                "灯牌等级：${data.level?.let { "等级 $it" } ?: "接口未返回"}",
                color = if (data.level != null) Accent else SoftText,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
            if (data.clubName.isNotBlank()) DetailRow("粉丝团名称", data.clubName)
            DetailRow("加入天数", data.joinedDays?.let { "$it 天" } ?: "未返回")
            DetailRow("连续签到", data.consecutiveSignDays?.let { "$it 天" } ?: "未返回")
            DetailRow("灯牌记录数", data.lightMedalCount?.toString() ?: "未返回")
            DetailRow(
                "灯牌状态码",
                data.badgeStatus?.toString() ?: "未返回"
            )
            Divider(color = Color(0xFF343B50))
            DetailRow("抖音消费等级", data.payLevel?.let { "Lv.$it" } ?: "未返回")
            DetailRow("累计音浪/钻石字段", data.totalDiamonds ?: "未返回")
            Text(
                "查询时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(data.checkedAtMillis))}",
                color = SoftText,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = SoftText, fontSize = 12.sp)
        Spacer(Modifier.width(12.dp))
        Text(value, color = Color(0xFFF4F5F8), fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

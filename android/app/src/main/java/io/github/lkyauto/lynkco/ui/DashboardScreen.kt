package io.github.lkyauto.lynkco.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lkyauto.lynkco.state.ShareMode

@Composable
fun DashboardScreen(
    uiState: UiState,
    viewModel: MainViewModel,
    onNavigateCalibration: () -> Unit,
    onNavigateHistory: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // PIN circuit breaker alert banner
        if (uiState.config.pinCircuitBreakerTripped) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "PIN 自动解锁安全熔断已触发",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        "上次自动 PIN 解锁失败（${uiState.config.pinCircuitBreakerReason.ifBlank { "密码不匹配或锁屏异常" }}），已自动降级为锁屏跳过防止多天累计输错锁机。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(onClick = { viewModel.resetPinCircuitBreaker() }) {
                        Text("我已核对密码，解除熔断")
                    }
                }
            }
        }

        // Top status summary card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("今日任务概览", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { viewModel.refreshAll() }) { Text("刷新") }
                }
                Text(
                    text = when {
                        uiState.todayDone.done -> "今日已完成（签到：${uiState.todayDone.signStatus} / 分享：${uiState.todayDone.shareStatus}）"
                        uiState.todayShareDone -> "今日已分享，签到未完成"
                        else -> "今日待执行"
                    },
                    color = if (uiState.todayDone.done || uiState.todayShareDone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                    fontWeight = FontWeight.SemiBold
                )
                val shizukuText = when {
                    uiState.shizukuRunning && uiState.shizukuGranted -> "在线已授权"
                    uiState.shizukuRunning -> "在线未授权"
                    else -> "未运行（请启动 Shizuku）"
                }
                Text("Shizuku 状态：$shizukuText", style = MaterialTheme.typography.bodyMedium)
                Text("下次定时唤醒：${uiState.nextTriggerText}", style = MaterialTheme.typography.bodyMedium)
                val keepAliveText = when {
                    !uiState.config.keepAliveEnabled -> "按需冷启动（未常驻）"
                    uiState.isKeepAliveRunning -> "常驻通知保活运行中"
                    else -> "已开启常驻保活（待启动）"
                }
                Text("后台保活：$keepAliveText", style = MaterialTheme.typography.bodySmall)

                val shareLabel = when (uiState.config.shareMode) {
                    ShareMode.SMART_OCR_FIRST -> "智能模式（OCR 优先 + 标定兜底）"
                    ShareMode.OCR_ONLY -> "纯离线 OCR 模式"
                    ShareMode.CALIBRATED_ONLY -> "纯 4 点标定模式"
                    ShareMode.LINK_BROWSER -> "链接浏览器分享"
                    ShareMode.SIGN_ONLY -> "仅签到模式"
                }
                val calBadge = if (uiState.calibrationProfile?.isComplete() == true) "已标定 4/4" else "未标定"
                val shareSummary = when (uiState.config.shareMode) {
                    ShareMode.SMART_OCR_FIRST, ShareMode.OCR_ONLY, ShareMode.CALIBRATED_ONLY -> "$shareLabel · $calBadge"
                    ShareMode.LINK_BROWSER -> "$shareLabel · 无需标定"
                    ShareMode.SIGN_ONLY -> shareLabel
                }
                Text("分享策略：$shareSummary", style = MaterialTheme.typography.bodySmall)
            }
        }

        // Live progress indicator
        if (uiState.isRunning) {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("自动化任务执行中...", fontWeight = FontWeight.SemiBold)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("当前阶段：${uiState.liveStage}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Quick action buttons
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("快捷操作", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        modifier = Modifier.weight(1f),
                        enabled = !uiState.isRunning,
                        onClick = { viewModel.runWorkflowNow(forceRun = false, signOnlyOverride = false) }
                    ) {
                        Text("立即执行")
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        enabled = !uiState.isRunning,
                        onClick = { viewModel.runWorkflowNow(forceRun = true, signOnlyOverride = false) }
                    ) {
                        Text("强制重跑")
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        enabled = !uiState.isRunning,
                        onClick = { viewModel.runWorkflowNow(forceRun = true, signOnlyOverride = true) }
                    ) {
                        Text("仅签到执行")
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = onNavigateCalibration
                    ) {
                        Text("微信 4 点标定")
                    }
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !uiState.isRunning &&
                        !uiState.todayShareDone &&
                        uiState.config.shareMode != ShareMode.SIGN_ONLY,
                    onClick = {
                        viewModel.runWorkflowNow(
                            forceRun = false,
                            signOnlyOverride = false,
                            shareOnlyOverride = true
                        )
                    }
                ) {
                    Text(
                        when {
                            uiState.todayShareDone -> "今日已分享"
                            uiState.config.shareMode == ShareMode.SIGN_ONLY -> "单独分享（请先配置分享方式）"
                            else -> "单独分享"
                        }
                    )
                }
            }
        }

        // Recent runs preview
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("最近执行记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    TextButton(onClick = onNavigateHistory) { Text("查看全部") }
                }
                if (uiState.recentRuns.isEmpty()) {
                    Text("暂无执行记录，点击上方「立即执行」进行首次运行。", style = MaterialTheme.typography.bodySmall)
                } else {
                    uiState.recentRuns.take(3).forEach { rec ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "${rec.startedAtIso.take(19).replace('T', ' ')}  [${rec.status}]",
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    "签到：${rec.signStatus.ifBlank { "-" }} · 分享：${rec.shareStatus.ifBlank { "-" }} · 清障：${rec.popupsDismissed}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (rec.coPoints.isNotBlank() || rec.energy.isNotBlank()) {
                                    Text(
                                        "Co 积分：${rec.coPoints.ifBlank { "-" }} · 能量体：${rec.energy.ifBlank { "-" }}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                if (rec.error.isNotBlank()) {
                                    Text(
                                        rec.error,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

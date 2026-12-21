package io.github.lkyauto.lynkco.ui

import android.app.TimePickerDialog
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.lkyauto.lynkco.state.BarkMethod
import io.github.lkyauto.lynkco.state.BouncerTrigger
import io.github.lkyauto.lynkco.state.ScheduleTimes
import io.github.lkyauto.lynkco.state.ShareMode
import io.github.lkyauto.lynkco.state.UnlockMode

@Composable
fun SettingsScreen(
    uiState: UiState,
    viewModel: MainViewModel,
    onOpenRulesEditor: () -> Unit
) {
    val context = LocalContext.current
    val cfg = uiState.config
    val oemGuide = remember { OemGuideHelper.guideForManufacturer(Build.MANUFACTURER) }

    var scheduleTimes by remember { mutableStateOf(cfg.effectiveScheduleTimes()) }
    var pinStr by remember { mutableStateOf(cfg.unlockPin) }
    var chatStr by remember { mutableStateOf(cfg.wechatTargetChat) }
    var barkKey by remember { mutableStateOf(cfg.barkKey) }
    var barkGroup by remember { mutableStateOf(cfg.barkGroup) }
    var feishuUrl by remember { mutableStateOf(cfg.feishuWebhook) }
    var dingUrl by remember { mutableStateOf(cfg.dingtalkWebhook) }
    var wecomUrl by remember { mutableStateOf(cfg.wecomWebhook) }

    fun saveTextInputs(showToast: Boolean = true) {
        viewModel.updateConfig {
            it.copy(
                unlockPin = pinStr.filter(Char::isDigit).take(12),
                wechatTargetChat = chatStr.trim().ifEmpty { "文件传输助手" },
                barkKey = barkKey.trim(),
                barkGroup = barkGroup.trim().ifEmpty { "lynkco" },
                feishuWebhook = feishuUrl.trim(),
                dingtalkWebhook = dingUrl.trim(),
                wecomWebhook = wecomUrl.trim()
            )
        }
        if (showToast) {
            viewModel.setBanner("配置已保存并加密落盘")
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("配置与规则管理", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

        // Schedule
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("定时调度", fontWeight = FontWeight.Bold)
                Text(
                    "当前已生效闹钟：${uiState.nextTriggerText}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("开启每日定时", modifier = Modifier.weight(1f))
                    Switch(
                        checked = cfg.scheduleEnabled,
                        onCheckedChange = { v -> viewModel.updateConfig { it.copy(scheduleEnabled = v) } }
                    )
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = scheduleTimes.size < ScheduleTimes.MAX_TIMES,
                    onClick = {
                        TimePickerDialog(
                            context,
                            { _, hour, minute ->
                                val time = ScheduleTimes.format(hour, minute)
                                if (time !in scheduleTimes) {
                                    scheduleTimes = (scheduleTimes + time).sorted()
                                }
                            },
                            6, 30, true
                        ).show()
                    }
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text("添加每日时间（${scheduleTimes.size}/${ScheduleTimes.MAX_TIMES}）")
                }
                scheduleTimes.forEach { time ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        tonalElevation = 2.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                time,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            IconButton(
                                enabled = scheduleTimes.size > 1,
                                onClick = { scheduleTimes = scheduleTimes - time }
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "删除 $time")
                            }
                        }
                    }
                }
                val scheduleDirty = scheduleTimes != cfg.effectiveScheduleTimes()
                if (scheduleDirty) {
                    Text(
                        "时间已修改，请点击下方「应用定时时间」立即写入系统闹钟",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        modifier = Modifier.weight(1f),
                        enabled = scheduleDirty,
                        onClick = { viewModel.applyScheduleTimes(scheduleTimes) }
                    ) {
                        Text("应用定时时间")
                    }
                    OutlinedButton(onClick = { viewModel.clearTodayDoneOnly() }) {
                        Text("清今日锁")
                    }
                }
                Text(
                    "多个时间共用同一任务；任一时间成功后其余自动跳过，锁屏跳过不记完成，下个时间继续。",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("常驻通知栏保活（国产 ROM 推荐）", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            "开启后挂一条静音低优先级通知让进程常驻，防止划掉任务卡后被国产系统清理；Pixel / 原生系统一般无需开启。",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(
                        checked = cfg.keepAliveEnabled,
                        onCheckedChange = { v -> viewModel.toggleKeepAlive(v) }
                    )
                }
                if (cfg.keepAliveEnabled) {
                    Text(
                        if (uiState.isKeepAliveRunning) {
                            "状态：常驻前台保活服务运行中（定时闹钟与冷启动 Shizuku 5 秒等待已同步加固）"
                        } else {
                            "状态：已启用常驻保活（若通知栏未出现，请确认已授予「通知」与「忽略电池优化」权限）"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.isKeepAliveRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = cfg.retryOnceOnTransientError,
                        onCheckedChange = { v -> viewModel.updateConfig { it.copy(retryOnceOnTransientError = v) } }
                    )
                    Text("非锁屏类临时异常 30 分钟后自动重试 1 次", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = cfg.notifyOnSkip,
                        onCheckedChange = { v -> viewModel.updateConfig { it.copy(notifyOnSkip = v) } }
                    )
                    Text("当日已完成跳过时也发送轻量提示", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Unlock settings
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("解锁与自动息屏", fontWeight = FontWeight.Bold)
                listOf(
                    UnlockMode.ABORT to "锁屏跳过（安全默认）",
                    UnlockMode.SWIPE to "无密码上滑解锁",
                    UnlockMode.PIN to "PIN 自动解锁（单次尝试 + 跨天熔断）"
                ).forEach { (mode, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = cfg.unlockMode == mode,
                            onClick = { viewModel.updateConfig { it.copy(unlockMode = mode) } }
                        )
                        Text(label, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (cfg.unlockMode == UnlockMode.PIN) {
                    OutlinedTextField(
                        value = pinStr,
                        onValueChange = { s -> pinStr = s.filter(Char::isDigit).take(12) },
                        label = { Text("锁屏数字 PIN（Keystore 加密保存）") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = cfg.bouncerTrigger == BouncerTrigger.SWIPE_UP,
                            onCheckedChange = { swipe ->
                                viewModel.updateConfig {
                                    it.copy(bouncerTrigger = if (swipe) BouncerTrigger.SWIPE_UP else BouncerTrigger.KEYCODE_ENTER)
                                }
                            }
                        )
                        Text("上滑呼出密码框（取消则用确认键）", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = cfg.pressEnterAfterPin,
                            onCheckedChange = { v -> viewModel.updateConfig { it.copy(pressEnterAfterPin = v) } }
                        )
                        Text("输完 PIN 后按回车确认", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            saveTextInputs(showToast = false)
                            viewModel.testUnlockIn5Seconds()
                        }) {
                            Text("保存并 5 秒实测解锁")
                        }
                        if (cfg.pinCircuitBreakerTripped) {
                            Button(onClick = { viewModel.resetPinCircuitBreaker() }) {
                                Text("解除熔断")
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = cfg.lockAfterRun,
                        onCheckedChange = { v -> viewModel.updateConfig { it.copy(lockAfterRun = v) } }
                    )
                    Text("自动解锁的任务完成后自动息屏", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Share strategy settings
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("分享策略", fontWeight = FontWeight.Bold)
                listOf(
                    ShareMode.SMART_OCR_FIRST to "智能模式（离线 OCR 优先 + 标定兜底）",
                    ShareMode.OCR_ONLY to "纯离线 OCR 模式",
                    ShareMode.CALIBRATED_ONLY to "纯 4 点标定坐标模式",
                    ShareMode.LINK_BROWSER to "链接浏览器分享（复制链接后打开网页）",
                    ShareMode.SIGN_ONLY to "仅签到模式（不分享）"
                ).forEach { (mode, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = cfg.shareMode == mode,
                            onClick = { viewModel.updateConfig { it.copy(shareMode = mode) } }
                        )
                        Text(label, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (cfg.shareMode == ShareMode.LINK_BROWSER) {
                    Text(
                        "复制链接后优先点击系统“在浏览器中打开”预览；无法识别时再通过 Shizuku 读取并校验领克链接，失败会安全中止。",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (cfg.shareMode != ShareMode.SIGN_ONLY && cfg.shareMode != ShareMode.LINK_BROWSER) {
                    OutlinedTextField(
                        value = chatStr,
                        onValueChange = { v -> chatStr = v },
                        label = { Text("目标聊天名称") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = cfg.allowStep1CalibratedFallback,
                            onCheckedChange = { v -> viewModel.updateConfig { it.copy(allowStep1CalibratedFallback = v) } }
                        )
                        Text("我已置顶目标聊天，允许步骤 1 在 OCR 漏字时回退标定点 1", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // External push channels
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("多渠道推送通知（所有密钥本地加密）", fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = barkKey,
                    onValueChange = { v -> barkKey = v },
                    label = { Text("Bark Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = barkGroup,
                        onValueChange = { v -> barkGroup = v },
                        label = { Text("Bark 分组") },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    OutlinedButton(onClick = {
                        val next = if (cfg.barkMethod == BarkMethod.GET) BarkMethod.POST else BarkMethod.GET
                        viewModel.updateConfig { it.copy(barkMethod = next) }
                    }) {
                        Text("方式: ${cfg.barkMethod.name}")
                    }
                    OutlinedButton(onClick = {
                        saveTextInputs(showToast = false)
                        viewModel.testNotificationChannel("bark")
                    }) {
                        Text("测试")
                    }
                }

                WebhookRow("飞书 Webhook", feishuUrl, { feishuUrl = it }) {
                    saveTextInputs(showToast = false)
                    viewModel.testNotificationChannel("feishu")
                }

                WebhookRow("钉钉 Webhook", dingUrl, { dingUrl = it }) {
                    saveTextInputs(showToast = false)
                    viewModel.testNotificationChannel("dingtalk")
                }

                WebhookRow("企业微信 Webhook", wecomUrl, { wecomUrl = it }) {
                    saveTextInputs(showToast = false)
                    viewModel.testNotificationChannel("wecom")
                }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { saveTextInputs(showToast = true) }
                ) {
                    Text("保存全部输入配置")
                }
            }
        }

        // Rules, OEM Guide & Onboarding entry
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("维护与帮助", fontWeight = FontWeight.Bold)
                Text("机型保活指引：${oemGuide.brandTitle}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                Text(oemGuide.shizukuTips, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onOpenRulesEditor) { Text("规则 JSON 热更新") }
                    OutlinedButton(onClick = { viewModel.openOnboarding() }) { Text("重新打开开箱向导") }
                }
                OutlinedButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }) {
                    Text("系统无障碍设置（受限 ROM 手动兜底）")
                }
            }
        }
    }
}

@Composable
private fun WebhookRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    onTest: () -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.weight(1f),
            singleLine = true
        )
        OutlinedButton(onClick = onTest) { Text("测试") }
    }
}

package io.github.lkyauto.lynkco.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import io.github.lkyauto.lynkco.shizuku.ShizukuBridge
import io.github.lkyauto.lynkco.state.BouncerTrigger
import io.github.lkyauto.lynkco.state.ScheduleTimes
import io.github.lkyauto.lynkco.state.ShareMode
import io.github.lkyauto.lynkco.state.UnlockMode

@Composable
fun OnboardingFlow(
    uiState: UiState,
    viewModel: MainViewModel,
    onRequestNotificationPermission: () -> Unit,
    onOpenCalibration: () -> Unit,
    onCompleted: () -> Unit
) {
    val context = LocalContext.current
    var step by remember { mutableIntStateOf(1) }
    val oemGuide = remember { OemGuideHelper.guideForManufacturer(Build.MANUFACTURER) }
    var showRebootTips by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "零 PC 开箱向导（步骤 $step / 4）",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        LinearProgressIndicator(
            progress = { step / 4f },
            modifier = Modifier.fillMaxWidth()
        )

        when (step) {
            1 -> {
                val statusLabel = when {
                    !uiState.shizukuInstalled -> "未安装 Shizuku"
                    !uiState.shizukuRunning -> "已安装，但 Shizuku 服务未启动"
                    !uiState.shizukuGranted -> "Shizuku 已启动，等待授权"
                    else -> "Shizuku 已就绪"
                }
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("第 1 步 · 连接 Shizuku", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("当前状态：$statusLabel", color = MaterialTheme.colorScheme.primary)
                        Text(
                            "本应用通过 Shizuku 获取 shell（UID 2000）权限实现无线零 PC 自动化，全程本地运行且不上传任何数据。",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                val launch = context.packageManager.getLaunchIntentForPackage(ShizukuBridge.SHIZUKU_PACKAGE)
                                if (launch != null) {
                                    context.startActivity(launch)
                                } else {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/zh-hans/download/"))
                                    )
                                }
                            }) {
                                Text(if (uiState.shizukuInstalled) "打开 Shizuku" else "下载 Shizuku")
                            }
                            if (uiState.shizukuRunning && !uiState.shizukuGranted) {
                                Button(onClick = { viewModel.requestShizukuPermission() }) {
                                    Text("一键授权")
                                }
                            }
                            OutlinedButton(onClick = { viewModel.refreshAll() }) {
                                Text("刷新状态")
                            }
                        }

                        if (uiState.shizukuGranted) {
                            OutlinedButton(onClick = { viewModel.probeShizukuCapabilities() }) {
                                Text("执行 ROM 能力实测探针")
                            }
                        }

                        uiState.capabilityProbe?.let { probe ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("探针结果", fontWeight = FontWeight.SemiBold)
                                    Text(probe.detail, style = MaterialTheme.typography.bodySmall)
                                    if (!probe.canWriteSecureSettings || !probe.canInjectInput) {
                                        TextButton(onClick = {
                                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                        }) {
                                            Text("前往系统无障碍设置开启兜底服务")
                                        }
                                    }
                                }
                            }
                        }

                        TextButton(onClick = { showRebootTips = !showRebootTips }) {
                            Text(if (showRebootTips) "收起重启后无线调试激活说明" else "查看非 Root 重启后如何通过无线调试激活 Shizuku")
                        }
                        if (showRebootTips) {
                            Text(
                                "1. 开启系统「开发者选项」→ 开启「无线调试」。\n" +
                                    "2. 打开 Shizuku → 点击「通过无线调试启动」→ 首次需点「配对」输入通知栏 6 位配对码。\n" +
                                    "3. 后续手机重启后，只需再次打开 Shizuku 点「启动」即可（若忘记激活，定时触发时本应用也会立刻发送通知提醒）。",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            2 -> {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("第 2 步 · 定时与后台保活权限", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                        PermissionRow(
                            title = "通知权限（结果与离线告警）",
                            granted = uiState.hasNotificationPermission,
                            onAction = onRequestNotificationPermission
                        )
                        PermissionRow(
                            title = "精确闹钟权限（每日准时唤醒）",
                            granted = uiState.canScheduleExactAlarms,
                            onAction = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                }
                            }
                        )
                        PermissionRow(
                            title = "忽略电池优化（防止夜间被杀）",
                            granted = uiState.ignoringBatteryOptimizations,
                            onAction = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                }.onFailure {
                                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                }
                            }
                        )

                        Spacer(Modifier.height(4.dp))
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("已识别机型指引：${oemGuide.brandTitle}", fontWeight = FontWeight.SemiBold)
                                oemGuide.keepAliveSteps.forEach { line ->
                                    Text("• $line", style = MaterialTheme.typography.bodySmall)
                                }
                                Text("Shizuku 提示：${oemGuide.shizukuTips}", style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        OutlinedButton(onClick = { viewModel.refreshAll() }) {
                            Text("重新检测权限状态")
                        }
                    }
                }
            }

            3 -> {
                val cfg = uiState.config
                var hourText by remember { mutableStateOf(cfg.scheduleHour.toString().padStart(2, '0')) }
                var minText by remember { mutableStateOf(cfg.scheduleMinute.toString().padStart(2, '0')) }
                var pinInput by remember { mutableStateOf(cfg.unlockPin) }
                var targetChat by remember { mutableStateOf(cfg.wechatTargetChat) }
                var barkInput by remember { mutableStateOf(cfg.barkKey) }

                fun persistStep3Inputs() {
                    val h = hourText.toIntOrNull()?.coerceIn(0, 23) ?: cfg.scheduleHour
                    val m = minText.toIntOrNull()?.coerceIn(0, 59) ?: cfg.scheduleMinute
                    viewModel.updateConfig {
                        it.copy(
                            scheduleHour = h,
                            scheduleMinute = m,
                            scheduleTimes = listOf(ScheduleTimes.format(h, m)),
                            unlockPin = pinInput.filter(Char::isDigit).take(12),
                            pinCircuitBreakerTripped = false,
                            wechatTargetChat = targetChat.trim().ifEmpty { "文件传输助手" },
                            barkKey = barkInput.trim()
                        )
                    }
                }

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("第 3 步 · 定时、解锁与微信分享配置", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("每日定时执行", modifier = Modifier.weight(1f))
                            Switch(
                                checked = cfg.scheduleEnabled,
                                onCheckedChange = { v -> viewModel.updateConfig { it.copy(scheduleEnabled = v) } }
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = hourText,
                                onValueChange = { s -> hourText = s.filter(Char::isDigit).take(2) },
                                label = { Text("时 (0-23)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = minText,
                                onValueChange = { s -> minText = s.filter(Char::isDigit).take(2) },
                                label = { Text("分 (0-59)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                        }

                        Text("锁屏处理模式", fontWeight = FontWeight.SemiBold)
                        listOf(
                            UnlockMode.ABORT to "锁屏跳过（默认，最安全，不保存密码）",
                            UnlockMode.SWIPE to "无密码上滑解锁",
                            UnlockMode.PIN to "PIN 自动解锁（单次尝试 + 首次失败跨天熔断）"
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
                                value = pinInput,
                                onValueChange = { s -> pinInput = s.filter(Char::isDigit).take(12) },
                                label = { Text("数字锁屏 PIN（Keystore 本地加密保存）") },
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
                                Text("上滑呼出密码框（取消勾选则用确认键，适合 Pixel）", style = MaterialTheme.typography.bodySmall)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = cfg.pressEnterAfterPin,
                                    onCheckedChange = { enter -> viewModel.updateConfig { it.copy(pressEnterAfterPin = enter) } }
                                )
                                Text("输完 PIN 后按回车确认（输满自动解锁的机型请关闭）", style = MaterialTheme.typography.bodySmall)
                            }
                            OutlinedButton(onClick = {
                                persistStep3Inputs()
                                viewModel.testUnlockIn5Seconds()
                            }) {
                                Text("保存并 5 秒后息屏实测解锁")
                            }
                        }

                        Spacer(Modifier.height(4.dp))
                        Text("分享模式", fontWeight = FontWeight.SemiBold)
                        listOf(
                            ShareMode.SMART_OCR_FIRST to "智能模式：离线中文 OCR 优先 + 已标定坐标兜底",
                            ShareMode.OCR_ONLY to "纯 OCR 模式（零标定，不触碰坐标）",
                            ShareMode.CALIBRATED_ONLY to "纯 4 点标定坐标模式",
                            ShareMode.LINK_BROWSER to "链接浏览器分享（复制链接后打开网页，无需微信）",
                            ShareMode.SIGN_ONLY to "仅签到模式（跳过分享）"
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
                                "复制链接后优先点击系统“在浏览器中打开”预览，无法识别时再读取并校验链接；失败会安全中止。",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        if (cfg.shareMode != ShareMode.SIGN_ONLY && cfg.shareMode != ShareMode.LINK_BROWSER) {
                            OutlinedTextField(
                                value = targetChat,
                                onValueChange = { v -> targetChat = v },
                                label = { Text("微信目标聊天名称（推荐置顶「文件传输助手」）") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            OutlinedButton(onClick = {
                                persistStep3Inputs()
                                onOpenCalibration()
                            }) {
                                Text("保存并去完成微信 4 点标定（可选兜底）")
                            }
                        }

                        OutlinedTextField(
                            value = barkInput,
                            onValueChange = { v -> barkInput = v },
                            label = { Text("可选：Bark Key（默认已开启本地系统通知，可留空）") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                persistStep3Inputs()
                                viewModel.setBanner("第 3 步配置已加密保存")
                            }
                        ) {
                            Text("保存本页输入配置")
                        }
                    }
                }
            }

            4 -> {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("第 4 步 · 一键试跑验收", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "点击下方按钮立即试跑一次，实时观察领克签到与分享闭环。也可先完成向导稍后在主页执行。",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (uiState.isRunning) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text("正在执行阶段：${uiState.liveStage}", color = MaterialTheme.colorScheme.primary)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !uiState.isRunning,
                                onClick = { viewModel.runWorkflowNow(forceRun = true, signOnlyOverride = false) }
                            ) {
                                Text("执行完整测试")
                            }
                            OutlinedButton(
                                enabled = !uiState.isRunning,
                                onClick = { viewModel.runWorkflowNow(forceRun = true, signOnlyOverride = true) }
                            ) {
                                Text("仅测试签到")
                            }
                        }
                        uiState.lastRunResult?.let { rec ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("最近试跑结果：${rec.status}", fontWeight = FontWeight.SemiBold)
                                    Text("签到：${rec.signStatus} ${rec.signDetail}", style = MaterialTheme.typography.bodySmall)
                                    Text("分享：${rec.shareStatus} ${rec.shareDetail}", style = MaterialTheme.typography.bodySmall)
                                    if (rec.error.isNotBlank()) {
                                        Text("错误：${rec.error}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (step > 1) {
                OutlinedButton(onClick = { step-- }) { Text("上一步") }
            } else {
                TextButton(onClick = onCompleted) { Text("跳过向导") }
            }

            if (step < 4) {
                Button(onClick = { step++ }) { Text("下一步") }
            } else {
                Button(onClick = onCompleted) { Text("完成引导并进入主页") }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                if (granted) "已就绪" else "未开启",
                style = MaterialTheme.typography.bodySmall,
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
        }
        if (!granted) {
            OutlinedButton(onClick = onAction) {
                Text("去开启")
            }
        }
    }
}

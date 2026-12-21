package io.github.lkyauto.lynkco.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.lkyauto.lynkco.AppContainer
import io.github.lkyauto.lynkco.a11y.LynkCoAccessibilityService
import io.github.lkyauto.lynkco.calibration.CalibrationPoint
import io.github.lkyauto.lynkco.calibration.CalibrationProfile
import io.github.lkyauto.lynkco.calibration.WeChatStep
import io.github.lkyauto.lynkco.engine.WorkflowRunOptions
import io.github.lkyauto.lynkco.scheduler.AutomationForegroundService
import io.github.lkyauto.lynkco.scheduler.DailyAlarmScheduler
import io.github.lkyauto.lynkco.shizuku.ShizukuCapabilityProbe
import io.github.lkyauto.lynkco.state.AppConfig
import io.github.lkyauto.lynkco.state.DailyDoneCheck
import io.github.lkyauto.lynkco.state.RunRecord
import io.github.lkyauto.lynkco.state.ScheduleTimes
import io.github.lkyauto.lynkco.state.ShareMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class UiState(
    val config: AppConfig = AppConfig(),
    val todayDone: DailyDoneCheck = DailyDoneCheck(false, LocalDate.now().toString()),
    val todayShareDone: Boolean = false,
    val shizukuInstalled: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuGranted: Boolean = false,
    val manualA11yConnected: Boolean = false,
    val capabilityProbe: ShizukuCapabilityProbe? = null,
    val hasNotificationPermission: Boolean = true,
    val canScheduleExactAlarms: Boolean = true,
    val ignoringBatteryOptimizations: Boolean = false,
    val nextTriggerText: String = "未开启定时",
    val isKeepAliveRunning: Boolean = false,
    val isRunning: Boolean = false,
    val liveStage: String = "",
    val lastRunResult: RunRecord? = null,
    val recentRuns: List<RunRecord> = emptyList(),
    val calibrationProfile: CalibrationProfile? = null,
    val currentScreenSize: Pair<Int, Int> = 0 to 0,
    val calibrationCaptureFiles: Map<Int, Long> = emptyMap(),
    val calibrationOcrPreview: String = "",
    val activeRulesRaw: String = "",
    val hasRulesOverride: Boolean = false,
    val rulesWarnings: List<String> = emptyList(),
    val statusBanner: String = "",
    val showOnboardingOverride: Boolean = false
)

class MainViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val configMutex = Mutex()
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        refreshAll()
    }

    fun refreshAll() {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = container.appContext
            val cfg = container.configStore.load()
            val requireShare = cfg.shareMode != ShareMode.SIGN_ONLY
            val today = LocalDate.now()
            val todayCheck = container.dailyDoneStore.isDoneToday(today, requireShare)
            val todayShareDone = container.dailyDoneStore.isShareDoneToday(today)
            val recent = container.runArchiveStore.listRecent()
            val cal = container.calibrationStore.load()
            val rulesRaw = container.rulesRepository.readActiveRawJson()
            val rulesParsed = runCatching { container.rulesRepository.load() }.getOrNull()
            val shizukuInstalled = container.shizukuBridge.isShizukuInstalled()
            val shizukuRunning = container.shizukuBridge.isBinderAlive()
            val shizukuGranted = container.shizukuBridge.hasShizukuPermission()
            val a11yConnected = LynkCoAccessibilityService.backend.isConnected

            val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            val exactAlarmOk = container.alarmScheduler.canScheduleExactAlarms()
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val batteryIgnored = pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: false

            val screenSize = readPhysicalDisplaySize(ctx)

            val nextText = if (cfg.scheduleEnabled) {
                val trigger = DailyAlarmScheduler.computeNextTrigger(cfg, ZonedDateTime.now())
                if (trigger != null) {
                    val dt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(trigger), ZoneId.systemDefault())
                    val count = cfg.effectiveScheduleTimes().size
                    val suffix = if (count > 1) "（每日 $count 个时间）" else ""
                    dt.format(DateTimeFormatter.ofPattern("MM-dd HH:mm")) + suffix
                } else {
                    "未开启定时"
                }
            } else {
                "未开启定时"
            }

            val captureMap = WeChatStep.entries.associate { step ->
                val f = container.calibrationSession.getCaptureFile(step)
                step.index to (if (f.exists()) f.lastModified() else 0L)
            }

            _state.update {
                it.copy(
                    config = cfg,
                    todayDone = todayCheck,
                    todayShareDone = todayShareDone,
                    shizukuInstalled = shizukuInstalled,
                    shizukuRunning = shizukuRunning,
                    shizukuGranted = shizukuGranted,
                    manualA11yConnected = a11yConnected,
                    hasNotificationPermission = notifGranted,
                    canScheduleExactAlarms = exactAlarmOk,
                    ignoringBatteryOptimizations = batteryIgnored,
                    nextTriggerText = nextText,
                    isKeepAliveRunning = AutomationForegroundService.isKeepAliveActive,
                    recentRuns = recent,
                    calibrationProfile = cal,
                    currentScreenSize = screenSize,
                    calibrationCaptureFiles = captureMap,
                    activeRulesRaw = rulesRaw,
                    hasRulesOverride = container.rulesRepository.hasOverride(),
                    rulesWarnings = rulesParsed?.warnings.orEmpty()
                )
            }
        }
    }

    fun clearBanner() {
        _state.update { it.copy(statusBanner = "") }
    }

    fun setBanner(msg: String) {
        _state.update { it.copy(statusBanner = msg) }
    }

    fun openOnboarding() {
        _state.update { it.copy(showOnboardingOverride = true) }
    }

    fun finishOnboarding() {
        updateConfig { it.copy(onboardingCompleted = true) }
        _state.update { it.copy(showOnboardingOverride = false) }
    }

    fun requestShizukuPermission() {
        runCatching { container.shizukuBridge.requestPermission() }
            .onFailure { setBanner("请求 Shizuku 授权失败: ${it.message}") }
    }

    fun probeShizukuCapabilities() {
        viewModelScope.launch(Dispatchers.IO) {
            setBanner("正在通过 Shizuku 探测安全设置与模拟点击能力...")
            val probe = container.shizukuBridge.probeCapabilities(LynkCoAccessibilityService.backend.isConnected)
            _state.update {
                it.copy(
                    capabilityProbe = probe,
                    shizukuRunning = probe.shizukuRunning,
                    shizukuGranted = probe.permissionGranted,
                    statusBanner = probe.detail
                )
            }
        }
    }

    fun updateConfig(transform: (AppConfig) -> AppConfig) {
        viewModelScope.launch(Dispatchers.IO) {
            configMutex.withLock {
                val updated = container.configStore.update(transform)
                if (updated.scheduleEnabled) {
                    container.alarmScheduler.scheduleNextDaily(updated)
                } else {
                    container.alarmScheduler.cancelAll()
                }
                AutomationForegroundService.syncKeepAlive(container.appContext, updated.keepAliveEnabled)
            }
            refreshAll()
        }
    }

    fun toggleKeepAlive(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            var startedOk = true
            configMutex.withLock {
                val updated = container.configStore.update { it.copy(keepAliveEnabled = enabled) }
                startedOk = AutomationForegroundService.syncKeepAlive(container.appContext, updated.keepAliveEnabled)
            }
            delay(250L)
            val msg = when {
                !enabled -> "已关闭常驻通知栏保活（恢复平时零驻留、闹钟冷启动模式）"
                startedOk -> "已开启常驻通知栏保活（静音低优先级通知，防止国产 ROM 清理后台）"
                else -> "配置已保存，但系统暂未允许启动常驻通知；请检查通知权限与忽略电池优化"
            }
            setBanner(msg)
            refreshAll()
        }
    }

    fun resetPinCircuitBreaker() {
        viewModelScope.launch(Dispatchers.IO) {
            container.unlockController.resetPinCircuitBreaker()
            setBanner("已解除 PIN 自动解锁熔断，下次锁屏时可正常单次尝试")
            refreshAll()
        }
    }

    fun testUnlockIn5Seconds() {
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = container.configStore.load()
            if (!container.shizukuBridge.isShizukuAliveAndAuthorized()) {
                setBanner("请先启动并授权 Shizuku 后再进行解锁实测")
                return@launch
            }
            setBanner("5 秒后将自动息屏并实测解锁，请勿触碰屏幕...")
            delay(5_000L)
            container.unlockController.resetPinCircuitBreaker()
            runCatching {
                container.deviceController.sleepScreen()
                delay(1_800L)
                val lockedState = container.deviceController.checkLockStatus()
                if (!lockedState.isLocked) {
                    error("设备息屏后未进入锁屏状态（可能锁屏延迟未生效或 ROM 限制按键），无法验证解锁")
                }
                val outcome = container.unlockController.unlockIfNeeded(container.configStore.load())
                if (!outcome.attempted) {
                    error("未触发实际解锁动作：${outcome.detail}")
                }
                setBanner("解锁实测成功：${outcome.detail}")
            }.onFailure { err ->
                setBanner("解锁实测未通过：${err.message}")
            }
            refreshAll()
        }
    }

    fun runWorkflowNow(
        forceRun: Boolean = false,
        signOnlyOverride: Boolean = false,
        shareOnlyOverride: Boolean = false
    ) {
        if (_state.value.isRunning) {
            setBanner("已有任务正在运行，请等待完成")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isRunning = true, liveStage = "INIT", statusBanner = "任务已启动...") }
            try {
                val engine = container.createWorkflowEngine { stage ->
                    _state.update { it.copy(liveStage = stage) }
                }
                val record = engine.run(
                    WorkflowRunOptions(
                        forceRun = forceRun,
                        signOnlyOverride = signOnlyOverride,
                        sendNotifications = true,
                        triggeredByAlarm = false,
                        shareOnlyOverride = shareOnlyOverride
                    )
                )
                val summary = when (record.status) {
                    "success" -> if (shareOnlyOverride) {
                        "单独分享成功"
                    } else {
                        "执行成功：签到(${record.signStatus}) / 分享(${record.shareStatus})"
                    }
                    "skipped" -> if (shareOnlyOverride) "今日已分享，已按当日锁跳过" else "今日已完成，已按当日锁跳过"
                    else -> "执行失败：${record.error}"
                }
                _state.update { it.copy(lastRunResult = record, statusBanner = summary) }
            } catch (e: Throwable) {
                _state.update { it.copy(statusBanner = "运行异常：${e.message}") }
            } finally {
                _state.update { it.copy(isRunning = false, liveStage = "") }
                refreshAll()
            }
        }
    }

    fun testNotificationChannel(channel: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = container.configStore.load()
            val res = container.notificationDispatcher.testChannel(cfg, channel)
            val msg = when {
                res.sent -> "[$channel] 测试推送发送成功"
                res.skipped -> "[$channel] 未填写 Key / Webhook，已跳过"
                else -> "[$channel] 测试推送失败：${res.error}"
            }
            setBanner(msg)
        }
    }

    fun startCalibrationNotificationGuide(openLynkCo: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            container.calibrationSession.startNotificationGuide(1)
            if (openLynkCo && container.shizukuBridge.isShizukuAliveAndAuthorized()) {
                runCatching { container.deviceController.startApp("com.lynkco.customer") }
            }
            setBanner("已开启通知栏 4 步截屏引导：在微信对应界面下拉通知栏点击「截取步骤 X/4」即可")
            refreshAll()
        }
    }

    fun cancelCalibrationNotificationGuide() {
        container.calibrationSession.cancelNotificationGuide()
        setBanner("已结束微信标定截屏引导")
    }

    fun importCalibrationImage(step: WeChatStep, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val target = container.calibrationSession.getCaptureFile(step)
                container.appContext.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                } ?: error("无法读取所选图片")
                setBanner("已导入步骤 ${step.index} 截图")
            }.onFailure { e ->
                setBanner("导入截图失败: ${e.message}")
            }
            refreshAll()
        }
    }

    fun getCalibrationCaptureFile(step: WeChatStep): File =
        container.calibrationSession.getCaptureFile(step)

    fun testOcrOnCalibrationStep(step: WeChatStep) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = container.calibrationSession.getCaptureFile(step)
            if (!file.exists() || file.length() == 0L) {
                _state.update { it.copy(calibrationOcrPreview = "请先截取或导入步骤 ${step.index}/4 截图后再试测 OCR") }
                return@launch
            }
            _state.update { it.copy(calibrationOcrPreview = "正在运行离线中文 OCR 识别...") }
            runCatching {
                val bytes = file.readBytes()
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                val w = opts.outWidth.coerceAtLeast(1080)
                val h = opts.outHeight.coerceAtLeast(2400)
                val lines = container.ocrEngine.recognizePng(bytes)
                val cfg = container.configStore.load()
                val targetChat = cfg.wechatTargetChat.trim().ifEmpty { "文件传输助手" }
                val hit = when (step) {
                    WeChatStep.SELECT_CHAT -> io.github.lkyauto.lynkco.ocr.WeChatOcrLocator.findTargetChat(lines, targetChat, h)
                    WeChatStep.CONFIRM_SEND -> io.github.lkyauto.lynkco.ocr.WeChatOcrLocator.findConfirmSendButton(lines, w, h)
                    WeChatStep.STAY_IN_WECHAT -> io.github.lkyauto.lynkco.ocr.WeChatOcrLocator.findStayInWeChatButton(lines, h)
                    WeChatStep.OPEN_SHARED_CARD -> io.github.lkyauto.lynkco.ocr.WeChatOcrLocator.findSharedCard(lines, "", h)
                }
                val sample = lines.take(10).joinToString(" | ") { it.text }.ifBlank { "(未识出任何文字)" }
                val verdict = if (hit != null) {
                    "✓ 离线 OCR 已精准命中：「${hit.text}」(${hit.bounds.centerX}, ${hit.bounds.centerY})"
                } else if (step == WeChatStep.SELECT_CHAT && WeChatStep.isSymbolicOrShortChatName(targetChat)) {
                    "✗ 离线 OCR 未命中「$targetChat」（符号/短昵称容易漏识）→ 请点选下方标定点并开启「允许步骤 1 回退标定点 1」"
                } else {
                    "✗ 离线 OCR 未命中本步目标，建议完成标定点兜底"
                }
                _state.update { it.copy(calibrationOcrPreview = "$verdict\n识别样例：$sample") }
            }.onFailure { e ->
                _state.update { it.copy(calibrationOcrPreview = "OCR 试测异常：${e.message}") }
            }
        }
    }

    fun clearCalibrationOcrPreview() {
        _state.update { it.copy(calibrationOcrPreview = "") }
    }

    fun saveCalibrationPoints(points: Map<Int, CalibrationPoint>, imageWidth: Int, imageHeight: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val screen = _state.value.currentScreenSize
            val calW = if (imageWidth > 0) imageWidth else screen.first.coerceAtLeast(1080)
            val calH = if (imageHeight > 0) imageHeight else screen.second.coerceAtLeast(2400)
            val profile = CalibrationProfile(
                points = points,
                calibratedWidth = calW,
                calibratedHeight = calH,
                updatedAtIso = OffsetDateTime.now().toString()
            )
            container.calibrationStore.save(profile)
            setBanner("已保存微信 4 点标定（基准分辨率 ${calW}x${calH}）")
            refreshAll()
        }
    }

    fun clearCalibration() {
        viewModelScope.launch(Dispatchers.IO) {
            container.calibrationStore.clear()
            container.calibrationSession.clearCaptures()
            setBanner("已清除本机微信标定数据")
            refreshAll()
        }
    }

    fun saveRulesOverride(rawJson: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val parsed = container.rulesRepository.saveOverride(rawJson)
                val warn = if (parsed.warnings.isNotEmpty()) {
                    "（注意：${parsed.warnings.size} 条微信硬编码坐标已自动剥离）"
                } else {
                    ""
                }
                setBanner("规则热更新保存成功$warn")
            }.onFailure { e ->
                setBanner("规则校验失败，未保存：${e.message}")
            }
            refreshAll()
        }
    }

    fun resetRulesToDefault() {
        viewModelScope.launch(Dispatchers.IO) {
            container.rulesRepository.resetToDefault()
            setBanner("已恢复内置默认规则")
            refreshAll()
        }
    }

    fun clearTodayDoneOnly() {
        viewModelScope.launch(Dispatchers.IO) {
            container.dailyDoneStore.clearToday()
            setBanner("已清除今日完成锁（历史记录已保留），下次定时闹钟将正常唤醒执行")
            refreshAll()
        }
    }

    fun applyScheduleTime(hour: Int, minute: Int) {
        applyScheduleTimes(listOf(ScheduleTimes.format(hour, minute)))
    }

    fun applyScheduleTimes(times: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            val normalized = ScheduleTimes.normalize(times, 6, 30)
            var nextDesc = "未开启定时"
            configMutex.withLock {
                val updated = container.configStore.update {
                    it.copy(scheduleEnabled = true, scheduleTimes = normalized)
                }
                val triggerAt = container.alarmScheduler.scheduleNextDaily(updated)
                if (triggerAt != null) {
                    val dt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(triggerAt), ZoneId.systemDefault())
                    nextDesc = dt.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                }
                if (updated.keepAliveEnabled) {
                    AutomationForegroundService.syncKeepAlive(container.appContext, true)
                }
            }
            setBanner("定时已生效！每日 ${normalized.size} 个时间，下次精准唤醒：$nextDesc")
            refreshAll()
        }
    }

    fun clearRunHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            container.runArchiveStore.clearAll()
            container.dailyDoneStore.clearToday()
            setBanner("已清理全部历史运行归档与今日完成锁")
            refreshAll()
        }
    }

    suspend fun exportDiagnosticZip(runId: String): File = withContext(Dispatchers.IO) {
        val outDir = File(container.appContext.cacheDir, "exports").apply { mkdirs() }
        val outZip = File(outDir, "lynkco_diag_${runId}.zip")
        container.runArchiveStore.exportDiagnosticZip(runId, outZip)
    }

    fun getRunDir(runId: String): File = container.runArchiveStore.getRunDir(runId)

    private fun readPhysicalDisplaySize(ctx: Context): Pair<Int, Int> {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.maximumWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.getRealMetrics(dm)
                if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                    return dm.widthPixels to dm.heightPixels
                }
            }
        }
        val fallback = ctx.resources.displayMetrics
        return fallback.widthPixels to fallback.heightPixels
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(container) as T
        }
    }
}

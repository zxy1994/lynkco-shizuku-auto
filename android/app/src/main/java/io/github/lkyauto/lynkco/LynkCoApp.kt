package io.github.lkyauto.lynkco

import android.app.Application
import io.github.lkyauto.lynkco.calibration.WeChatCalibrationSession
import io.github.lkyauto.lynkco.scheduler.AutomationForegroundService
import io.github.lkyauto.lynkco.scheduler.AutomationServiceHooks
import io.github.lkyauto.lynkco.scheduler.DailyAlarmScheduler
import io.github.lkyauto.lynkco.scheduler.KeepAliveStatus
import io.github.lkyauto.lynkco.ui.OemGuideHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class LynkCoApp : Application() {

    private var _container: AppContainer? = null
    val container: AppContainer
        get() = checkNotNull(_container) { "AppContainer is only initialized in the main process" }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val procName = runCatching { getProcessName() }.getOrNull()
        // CRITICAL: Never initialize UI/container/stores inside Shizuku's remote UserService process
        if (!OemGuideHelper.isMainProcess(packageName, procName)) {
            return
        }

        val c = AppContainer(this)
        _container = c

        WeChatCalibrationSession.activeSessionProvider = { c.calibrationSession }

        AutomationServiceHooks.runWorkflow = { _, options, onProgress ->
            c.createWorkflowEngine(onStageProgress = onProgress).run(options)
        }
        AutomationServiceHooks.onAlarmStartedReschedule = {
            c.alarmScheduler.scheduleNextDaily(c.configStore.load())
        }
        AutomationServiceHooks.onTransientFailureRetry = { _, _, _ ->
            val cfg = c.configStore.load()
            if (cfg.retryOnceOnTransientError) {
                c.alarmScheduler.scheduleTransientRetry(cfg)
            }
        }
        AutomationServiceHooks.getKeepAliveStatus = {
            val cfg = c.configStore.load()
            val summary = if (cfg.scheduleEnabled) {
                val triggerAt = DailyAlarmScheduler.computeNextTrigger(cfg, ZonedDateTime.now())
                if (triggerAt != null) {
                    val dt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(triggerAt), ZoneId.systemDefault())
                    val count = cfg.effectiveScheduleTimes().size
                    val suffix = if (count > 1) "（每日 $count 个时间，防杀后台已开启）" else "（防杀后台已开启）"
                    "下次定时：${dt.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))}$suffix"
                } else {
                    "每日定时未开启（仅保持后台常驻）"
                }
            } else {
                "每日定时未开启（仅保持后台常驻）"
            }
            KeepAliveStatus(enabled = cfg.keepAliveEnabled, scheduleSummary = summary)
        }
        AutomationServiceHooks.onSystemReschedule = {
            val cfg = c.configStore.load()
            if (cfg.scheduleEnabled) {
                c.alarmScheduler.scheduleNextDaily(cfg)
            }
            AutomationForegroundService.syncKeepAlive(this, cfg.keepAliveEnabled)
            runCatching { c.accessibilityGuard.recoverPendingCleanupIfNeeded() }
        }

        appScope.launch {
            val cfg = c.configStore.load()
            if (cfg.onboardingCompleted && cfg.scheduleEnabled) {
                c.alarmScheduler.scheduleNextDaily(cfg)
            }
            if (cfg.keepAliveEnabled) {
                AutomationForegroundService.syncKeepAlive(this@LynkCoApp, true)
            }
            runCatching { c.accessibilityGuard.recoverPendingCleanupIfNeeded() }
        }
    }
}

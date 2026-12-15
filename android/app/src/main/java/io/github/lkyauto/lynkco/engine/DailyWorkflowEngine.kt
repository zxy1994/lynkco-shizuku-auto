package io.github.lkyauto.lynkco.engine

import io.github.lkyauto.lynkco.notify.NotificationDispatcher
import io.github.lkyauto.lynkco.notify.NotifyPriority
import io.github.lkyauto.lynkco.ocr.OcrEngine
import io.github.lkyauto.lynkco.ocr.OcrLine
import io.github.lkyauto.lynkco.rules.MatchedNode
import io.github.lkyauto.lynkco.rules.RulesDocument
import io.github.lkyauto.lynkco.rules.RulesRepository
import io.github.lkyauto.lynkco.rules.SelectorEngine
import io.github.lkyauto.lynkco.rules.SelectorRule
import io.github.lkyauto.lynkco.rules.UiNode
import io.github.lkyauto.lynkco.shizuku.AccessibilityGuard
import io.github.lkyauto.lynkco.shizuku.AccessibilitySession
import io.github.lkyauto.lynkco.state.DailyDoneStore
import io.github.lkyauto.lynkco.state.EncryptedConfigStore
import io.github.lkyauto.lynkco.state.RunArchiveStore
import io.github.lkyauto.lynkco.state.RunRecord
import io.github.lkyauto.lynkco.state.SecretMasker
import io.github.lkyauto.lynkco.state.ShareMode
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

data class WorkflowRunOptions(
    val forceRun: Boolean = false,
    val signOnlyOverride: Boolean = false,
    val sendNotifications: Boolean = true,
    val triggeredByAlarm: Boolean = false,
    val isRetryRun: Boolean = false,
    val shareOnlyOverride: Boolean = false
)

class DailyWorkflowEngine(
    private val device: DeviceController,
    private val a11yGuard: AccessibilityGuard,
    private val unlockController: UnlockController,
    private val rulesRepository: RulesRepository,
    private val weChatShareExecutor: WeChatShareExecutor,
    private val configStore: EncryptedConfigStore,
    private val dailyDoneStore: DailyDoneStore,
    private val runArchiveStore: RunArchiveStore,
    private val notificationDispatcher: NotificationDispatcher,
    private val clockDate: () -> LocalDate = { LocalDate.now() },
    private val nowIso: () -> String = { OffsetDateTime.now().toString() },
    private val delayFn: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    private val linkBrowserShareExecutor: LinkBrowserShareExecutor = LinkBrowserShareExecutor(device, delayFn),
    private val onStageProgress: (String) -> Unit = {},
    private val executionMutex: Mutex = Mutex(),
    private val ocrEngine: OcrEngine? = null,
    private val shizukuReadyTimeoutMs: Long = 5_000L,
    private val shizukuPollIntervalMs: Long = 250L
) {
    suspend fun run(options: WorkflowRunOptions = WorkflowRunOptions()): RunRecord {
        if (!executionMutex.tryLock()) {
            val today = clockDate()
            return RunRecord(
                runId = "busy_${today}_${System.currentTimeMillis()}",
                startedAtIso = nowIso(),
                status = "busy",
                error = "已有自动化任务正在执行，已跳过并发触发"
            )
        }
        try {
            return runLocked(options)
        } finally {
            executionMutex.unlock()
        }
    }

    private suspend fun runLocked(options: WorkflowRunOptions): RunRecord {
        val config = configStore.load()
        val effectiveShareOnly = options.shareOnlyOverride
        val effectiveSignOnly = !effectiveShareOnly &&
            (options.signOnlyOverride || config.shareMode == ShareMode.SIGN_ONLY)
        val today = clockDate()
        val runId = "run_${today}_${System.currentTimeMillis()}"
        val startedAt = nowIso()

        val states = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val xmlFiles = mutableListOf<String>()
        val pngFiles = mutableListOf<String>()

        fun enterState(state: String) {
            states += state
            logs += "[$state] 进入阶段"
            onStageProgress(state)
        }

        fun log(msg: String) {
            logs += SecretMasker.redact(msg)
        }

        enterState("INIT")
        enterState("PRECHECK")

        if (effectiveShareOnly && config.shareMode == ShareMode.SIGN_ONLY) {
            val err = "当前为仅签到模式，请先在设置中选择一种分享方式"
            log(err)
            val failedRecord = RunRecord(
                runId = runId,
                startedAtIso = startedAt,
                status = "failed",
                stateHistory = states,
                error = err,
                logLines = logs
            )
            runArchiveStore.saveRecord(failedRecord)
            return failedRecord
        }

        // 1. Daily idempotency check (zero Shizuku/screen wake when already done)
        if (!options.forceRun) {
            if (effectiveShareOnly && dailyDoneStore.isShareDoneToday(today)) {
                log("今日 ($today) 已完成分享，单独分享跳过")
                val skippedRecord = RunRecord(
                    runId = runId,
                    startedAtIso = startedAt,
                    status = "skipped",
                    stateHistory = states,
                    signStatus = "skipped",
                    signDetail = "单独分享模式，未执行签到",
                    shareStatus = "shared",
                    shareDetail = "今日已分享，跳过重复执行",
                    logLines = logs
                )
                runArchiveStore.saveRecord(skippedRecord)
                if (config.notifyOnSkip && options.sendNotifications) {
                    notificationDispatcher.dispatch(
                        config = config,
                        title = "领克今日已分享",
                        body = "今日（$today）分享已完成，无需重复执行。",
                        priority = NotifyPriority.NORMAL
                    )
                }
                return skippedRecord
            }
            if (!effectiveShareOnly) {
                val doneCheck = dailyDoneStore.isDoneToday(today, requireShare = !effectiveSignOnly)
                if (doneCheck.done) {
                    log("今日 ($today) 已完成签到与分享（runId=${doneCheck.runId}），跳过执行")
                    val skippedRecord = RunRecord(
                        runId = runId,
                        startedAtIso = startedAt,
                        status = "skipped",
                        stateHistory = states,
                        signStatus = doneCheck.signStatus,
                        signDetail = "当日防重锁生效，跳过重复执行",
                        shareStatus = doneCheck.shareStatus,
                        shareDetail = "当日防重锁生效，跳过重复执行",
                        logLines = logs
                    )
                    runArchiveStore.saveRecord(skippedRecord)
                    if (config.notifyOnSkip && options.sendNotifications) {
                        notificationDispatcher.dispatch(
                            config = config,
                            title = "领克每日任务已跳过",
                            body = "今日（$today）任务已完成，无需重复亮屏执行。",
                            priority = NotifyPriority.NORMAL
                        )
                    }
                    return skippedRecord
                }
            }
        }
        val skipShareBecauseDone = !options.forceRun && !effectiveShareOnly &&
            dailyDoneStore.isShareDoneToday(today)

        // 2. Shizuku liveness precheck before touching screen (wait briefly for async cold-start binder delivery)
        if (!awaitShizukuReady(::log)) {
            val err = "Shizuku 未运行或未授权，请打开 Shizuku 激活（非 Root 设备重启后需重新通过无线调试启动）"
            log(err)
            val failedRecord = RunRecord(
                runId = runId,
                startedAtIso = startedAt,
                status = "failed",
                stateHistory = states,
                error = err,
                logLines = logs
            )
            runArchiveStore.saveRecord(failedRecord)
            if (options.sendNotifications) {
                notificationDispatcher.dispatch(
                    config = config,
                    title = "领克自动签到失败：Shizuku 离线",
                    body = err,
                    priority = NotifyPriority.HIGH_ALERT
                )
            }
            return failedRecord
        }

        val runDir = runArchiveStore.createRunDir(runId)
        val parsedRules = rulesRepository.load()
        val rulesDoc = parsedRules.document
        parsedRules.warnings.forEach { log("规则提示: $it") }
        val interceptor = PopupInterceptor(device, rulesDoc, config.maxPopupDismiss, delayFn)

        var unlockOutcome: UnlockOutcome? = null
        var a11ySession: AccessibilitySession? = null
        var status = "failed"
        var signStatus = if (effectiveShareOnly) "skipped" else ""
        var signDetail = if (effectiveShareOnly) "单独分享模式，未执行签到" else ""
        var shareStatus = when {
            effectiveSignOnly -> "skipped"
            skipShareBecauseDone -> "shared"
            else -> ""
        }
        var shareDetail = when {
            effectiveSignOnly -> "仅签到模式已跳过"
            skipShareBecauseDone -> "今日已完成单独分享，跳过重复分享"
            else -> ""
        }
        var popupsDismissed = 0
        var coPoints = ""
        var energy = ""
        var errorMsg = ""
        var failureIsUnlockOrShizuku = false

        try {
            // 3. UNLOCK_CHECK
            enterState("UNLOCK_CHECK")
            unlockOutcome = unlockController.unlockIfNeeded(config)
            log("解锁检查: ${unlockOutcome.detail}")

            // 4. ENABLE_A11Y
            enterState("ENABLE_A11Y")
            a11ySession = a11yGuard.acquire()
            log("无障碍已就绪（ownedByRun=${a11ySession.ownedByRun}）")

            // 5. LAUNCH_APP
            enterState("LAUNCH_APP")
            device.startApp(rulesDoc.appPackage)
            delayFn(2_000L)

            // 6. CLEAR_POPUPS
            enterState("CLEAR_POPUPS")
            popupsDismissed += interceptor.intercept(runDir, "CLEAR_POPUPS", log = ::log)

            // 7. DAILY_SIGN
            if (effectiveShareOnly) {
                log("单独分享模式，跳过签到")
            } else {
                enterState("DAILY_SIGN")
                val signMetrics = executeDailySign(
                    rulesDoc = rulesDoc,
                    interceptor = interceptor,
                    runDir = runDir,
                    stepTimeoutSec = config.stepTimeoutSec,
                    onPopupDismissed = { popupsDismissed += it },
                    log = ::log
                )
                signStatus = signMetrics.signStatus
                signDetail = signMetrics.signDetail
                if (signMetrics.coPoints.isNotBlank()) coPoints = signMetrics.coPoints
                if (signMetrics.energy.isNotBlank()) energy = signMetrics.energy
            }

            // 8. POST_SHARE
            enterState("POST_SHARE")
            if (effectiveSignOnly) {
                shareStatus = "skipped"
                shareDetail = "仅签到模式已跳过分享"
                log(shareDetail)
            } else if (skipShareBecauseDone) {
                log(shareDetail)
            } else {
                val shareOutcome = executePostShare(
                    config = config,
                    rulesDoc = rulesDoc,
                    interceptor = interceptor,
                    runDir = runDir,
                    onPopupDismissed = { popupsDismissed += it },
                    onDump = { tag ->
                        val (xml, png) = interceptor.dumpUnknownBlocker(runDir, "POST_SHARE", tag)
                        xml?.let { xmlFiles += it }
                        png?.let { pngFiles += it }
                    },
                    log = ::log
                )
                if (!shareOutcome.ok) {
                    shareOutcome.engineTrace.forEach { log("分享执行轨迹: $it") }
                    shareStatus = "failed"
                    shareDetail = shareOutcome.detail
                    throw IllegalStateException("帖子分享失败: ${shareOutcome.detail}")
                }
                shareOutcome.engineTrace.forEach { log("分享执行轨迹: $it") }
                shareStatus = "shared"
                shareDetail = shareOutcome.detail
            }

            status = "success"
        } catch (e: DeviceLockedException) {
            failureIsUnlockOrShizuku = true
            errorMsg = e.message ?: "设备锁屏中止"
            log("锁屏安全中止: $errorMsg")
        } catch (e: Throwable) {
            errorMsg = SecretMasker.redact(e.message ?: e.toString())
            log("执行异常: $errorMsg")
            if (a11ySession != null) {
                val (xml, png) = interceptor.dumpUnknownBlocker(runDir, states.lastOrNull() ?: "ERR", "failure")
                xml?.let { xmlFiles += it }
                png?.let { pngFiles += it }
            }
        } finally {
            enterState("METRICS_AND_ARCHIVE")

            if (a11ySession != null) {
                enterState("DISABLE_A11Y")
                runCatching { a11yGuard.release(a11ySession) }
                    .onFailure { log("关闭临时无障碍失败: ${it.message}") }
            }

            enterState("SLEEP_LOCK")
            runCatching {
                val slept = unlockController.lockAfterRunIfNeeded(config, unlockOutcome)
                if (slept) log("已执行任务后自动息屏 (KEYCODE_SLEEP)")
            }.onFailure { log("自动息屏失败: ${it.message}") }

            if (status == "success") {
                if (effectiveShareOnly) {
                    dailyDoneStore.recordShareSuccess(today, runId)
                } else {
                    dailyDoneStore.recordSuccess(today, runId, signStatus, shareStatus)
                }
            }

            val record = RunRecord(
                runId = runId,
                startedAtIso = startedAt,
                status = status,
                stateHistory = states,
                signStatus = signStatus,
                signDetail = signDetail,
                shareStatus = shareStatus,
                shareDetail = shareDetail,
                popupsDismissed = popupsDismissed,
                coPoints = coPoints,
                energy = energy,
                error = errorMsg,
                logLines = logs,
                screenshotFiles = pngFiles,
                xmlFiles = xmlFiles
            )
            runArchiveStore.saveRecord(record)
            runArchiveStore.pruneOldRuns()

            if (options.sendNotifications) {
                enterState("NOTIFY")
                val priority = if (status == "success") NotifyPriority.NORMAL else NotifyPriority.HIGH_ALERT
                val title = when {
                    status == "success" && effectiveShareOnly -> "领克单独分享完成（$today）"
                    status == "success" -> "领克每日任务完成（$today）"
                    effectiveShareOnly -> "领克单独分享失败（$today）"
                    else -> "领克每日任务失败（$today）"
                }
                val body = buildNotificationSummary(record, failureIsUnlockOrShizuku)
                runCatching { notificationDispatcher.dispatch(config, title, body, priority) }
            }
        }

        return runArchiveStore.listRecent().firstOrNull { it.runId == runId } ?: RunRecord(
            runId = runId,
            startedAtIso = startedAt,
            status = status,
            stateHistory = states,
            signStatus = signStatus,
            signDetail = signDetail,
            shareStatus = shareStatus,
            shareDetail = shareDetail,
            popupsDismissed = popupsDismissed,
            coPoints = coPoints,
            energy = energy,
            error = errorMsg,
            logLines = logs,
            screenshotFiles = pngFiles,
            xmlFiles = xmlFiles
        )
    }

    private data class SignResultInternal(
        val signStatus: String,
        val signDetail: String,
        val coPoints: String,
        val energy: String
    )

    private suspend fun executeDailySign(
        rulesDoc: RulesDocument,
        interceptor: PopupInterceptor,
        runDir: File,
        stepTimeoutSec: Int,
        onPopupDismissed: (Int) -> Unit,
        log: (String) -> Unit
    ): SignResultInternal {
        var coPoints = ""
        var energy = ""

        val openSignSteps = rulesDoc.steps["open_sign"].orEmpty()
        for ((stepIdx, step) in openSignSteps.withIndex()) {
            // Day-2 recovery: if Lynk & Co resumed on a leftover post/subpage, pressBack until main tab bar is visible
            if (stepIdx == 0) {
                for (backAttempt in 0..3) {
                    val curRoots = device.dumpRoots()
                    if (SelectorEngine.matchRule(curRoots, step) != null) break
                    if (backAttempt < 3) {
                        log("主导航 '${step.name}' 未显示，尝试返回上一页 (${backAttempt + 1}/3)")
                        device.pressBack()
                        delayFn(700L)
                    }
                }
            }
            val matched = findRuleWithRetries(step, interceptor, runDir, "DAILY_SIGN", stepTimeoutSec, onPopupDismissed, log)
                ?: throw IllegalStateException("签到导航步骤 '${step.name}' 超时未找到控件")
            // Capture Co points & energy metrics on the 'my' page right before entering signIn
            extractMetrics(device.dumpRoots()).let { (co, en) ->
                if (co.isNotBlank()) coPoints = co
                if (en.isNotBlank()) energy = en
            }
            if (step.waitBeforeSec > 0) delayFn((step.waitBeforeSec * 1000).toLong())
            device.tap(matched.node.bounds.centerX, matched.node.bounds.centerY)
            log("点击 ${step.name} (${matched.matchedBy})")
            delayFn((step.waitAfterSec * 1000).toLong().coerceAtLeast(600L))
        }

        // Unified polling loop for slow H5 sign page: sign guide overlay + already_signed + do_sign
        val alreadyMarkers = rulesDoc.steps["already_signed_markers"].orEmpty()
        val doSignSteps = rulesDoc.steps["do_sign"].orEmpty()
        val signSuccessMarkers = rulesDoc.steps["sign_success_markers"].orEmpty()

        val maxSignPolls = (stepTimeoutSec.coerceAtLeast(4) * 2)
        var didTapSign = false
        var clearedMidway = false

        for (poll in 0 until maxSignPolls) {
            if (dismissSignGuideIfPresent(onPopupDismissed, log)) {
                continue
            }
            val rootsSign = device.dumpRoots()
            extractMetrics(rootsSign).let { (co, en) ->
                if (co.isNotBlank()) coPoints = co
                if (en.isNotBlank()) energy = en
            }

            val doSignTarget = doSignSteps.firstOrNull()?.let { SelectorEngine.matchRule(rootsSign, it) }
            if (doSignTarget != null) {
                val firstStep = doSignSteps.first()
                device.tap(doSignTarget.node.bounds.centerX, doSignTarget.node.bounds.centerY)
                log("已点击签到按钮 ${firstStep.name}")
                delayFn((firstStep.waitAfterSec * 1000).toLong().coerceAtLeast(1_000L))
                // Execute any additional do_sign steps if configured
                for (extra in doSignSteps.drop(1)) {
                    val m = findRuleWithRetries(extra, interceptor, runDir, "DAILY_SIGN", stepTimeoutSec, onPopupDismissed, log)
                        ?: throw IllegalStateException("未找到签到后续步骤 '${extra.name}'")
                    device.tap(m.node.bounds.centerX, m.node.bounds.centerY)
                    delayFn((extra.waitAfterSec * 1000).toLong().coerceAtLeast(800L))
                }
                didTapSign = true
                break
            }

            if (alreadyMarkers.any { SelectorEngine.matchRule(rootsSign, it) != null }) {
                delayFn(1_200L)
                val rootsRecheck = device.dumpRoots()
                if (alreadyMarkers.any { SelectorEngine.matchRule(rootsRecheck, it) != null } &&
                    doSignSteps.none { SelectorEngine.matchRule(rootsRecheck, it) != null }
                ) {
                    log("复检确认今日已签到")
                    return SignResultInternal("already_signed", "今日已签到", coPoints, energy)
                }
            }

            if (!clearedMidway && poll == maxSignPolls / 2) {
                clearedMidway = true
                onPopupDismissed(interceptor.intercept(runDir, "DAILY_SIGN", rootsSign, log))
            }

            // Fallback to offline OCR if Chromium WebView failed to expand its accessibility virtual tree
            if (ocrEngine != null && poll >= 2 && poll % 3 == 2) {
                val ocrResult = trySignViaOfflineOcr(onPopupDismissed, log)
                when (ocrResult) {
                    SignOcrAction.DISMISSED_GUIDE -> continue
                    SignOcrAction.ALREADY_SIGNED -> return SignResultInternal("already_signed", "今日已签到（WebView OCR 复检）", coPoints, energy)
                    SignOcrAction.TAPPED_SIGN -> {
                        didTapSign = true
                        break
                    }
                    SignOcrAction.NONE -> Unit
                }
            }
            delayFn(500L)
        }

        if (!didTapSign && doSignSteps.isNotEmpty()) {
            throw IllegalStateException("签到页超时未出现「立即签到」或「已签到」状态")
        }

        // Confirm signed marker (XML first, offline OCR fallback for collapsed Chromium WebView)
        val deadlinePolls = (stepTimeoutSec.coerceAtLeast(3) * 2)
        for (i in 0 until deadlinePolls) {
            val roots = device.dumpRoots()
            extractMetrics(roots).let { (co, en) ->
                if (co.isNotBlank()) coPoints = co
                if (en.isNotBlank()) energy = en
            }
            if (signSuccessMarkers.isEmpty() || signSuccessMarkers.any { SelectorEngine.matchRule(roots, it) != null }) {
                log("签到成功确认通过")
                return SignResultInternal("signed", "今日签到成功", coPoints, energy)
            }
            if (ocrEngine != null && i >= 2 && i % 3 == 2) {
                if (confirmAlreadySignedViaOcr()) {
                    log("签到成功确认通过（WebView OCR 兜底）")
                    return SignResultInternal("signed", "今日签到成功（OCR 确认）", coPoints, energy)
                }
            }
            delayFn(500L)
        }
        throw IllegalStateException("点击签到后超时未出现「已签到」确认标记")
    }

    private enum class SignOcrAction { NONE, DISMISSED_GUIDE, ALREADY_SIGNED, TAPPED_SIGN }

    private suspend fun trySignViaOfflineOcr(
        onPopupDismissed: (Int) -> Unit,
        log: (String) -> Unit
    ): SignOcrAction {
        val engine = ocrEngine ?: return SignOcrAction.NONE
        val png = device.captureScreenPng() ?: return SignOcrAction.NONE
        val lines = runCatching { engine.recognizePng(png) }.getOrDefault(emptyList())
        if (lines.isEmpty()) return SignOcrAction.NONE
        val (_, screenH) = device.windowSize()

        val guideBtn = lines.firstOrNull { it.text.trim() == "我知道了" }
        if (guideBtn != null) {
            log("WebView OCR 检测到签到页「我知道了」引导遮罩，点击关闭")
            device.tap(guideBtn.bounds.centerX, guideBtn.bounds.centerY)
            onPopupDismissed(1)
            delayFn(1_000L)
            return SignOcrAction.DISMISSED_GUIDE
        }

        val signNowBtn = lines.firstOrNull { line ->
            val t = line.text.replace(Regex("\\s+"), "")
            t == "立即签到" && line.bounds.centerY >= (screenH * 0.35).toInt()
        }
        if (signNowBtn != null) {
            log("WebView 无障碍树未展开，已通过离线 OCR 点击「立即签到」(${signNowBtn.bounds.centerX}, ${signNowBtn.bounds.centerY})")
            device.tap(signNowBtn.bounds.centerX, signNowBtn.bounds.centerY)
            delayFn(2_500L)
            return SignOcrAction.TAPPED_SIGN
        }

        val alreadyBtn = lines.firstOrNull { line ->
            val t = line.text.replace(Regex("\\s+"), "")
            t == "已签到" && line.bounds.centerY >= (screenH * 0.65).toInt()
        }
        if (alreadyBtn != null) {
            delayFn(1_200L)
            if (confirmAlreadySignedViaOcr()) {
                log("WebView 无障碍树未展开，已通过离线 OCR 复检确认今日已签到")
                return SignOcrAction.ALREADY_SIGNED
            }
        }
        return SignOcrAction.NONE
    }

    private suspend fun confirmAlreadySignedViaOcr(): Boolean {
        val engine = ocrEngine ?: return false
        val png = device.captureScreenPng() ?: return false
        val lines = runCatching { engine.recognizePng(png) }.getOrDefault(emptyList())
        val (_, screenH) = device.windowSize()
        val hasSignNow = lines.any { it.text.replace(Regex("\\s+"), "") == "立即签到" }
        val hasAlready = lines.any {
            it.text.replace(Regex("\\s+"), "") == "已签到" && it.bounds.centerY >= (screenH * 0.65).toInt()
        }
        return hasAlready && !hasSignNow
    }

    private suspend fun executePostShare(
        config: io.github.lkyauto.lynkco.state.AppConfig,
        rulesDoc: RulesDocument,
        interceptor: PopupInterceptor,
        runDir: File,
        onPopupDismissed: (Int) -> Unit,
        onDump: suspend (String) -> Unit,
        log: (String) -> Unit
    ): WeChatShareOutcome {
        val openPostSteps = rulesDoc.steps["open_post"].orEmpty()
        val tabExploreRule = openPostSteps.firstOrNull()
            ?: throw IllegalStateException("规则缺少 open_post 探索 Tab 步骤")
        val postCardRule = openPostSteps.getOrNull(1)
            ?: throw IllegalStateException("规则缺少 open_post 帖子卡片步骤")
        val openShareSteps = rulesDoc.steps["open_share"].orEmpty()
        val completeShareSteps = rulesDoc.steps["complete_share"].orEmpty()

        // Leave sign page back to main tab bar
        var tabHit: MatchedNode? = null
        for (attempt in 0..3) {
            val roots = device.dumpRoots()
            tabHit = SelectorEngine.matchRule(roots, tabExploreRule)
            if (tabHit != null) break
            device.pressBack()
            delayFn(800L)
        }
        if (tabHit == null) {
            device.startApp(rulesDoc.appPackage)
            delayFn(1_500L)
            tabHit = findRuleWithRetries(tabExploreRule, interceptor, runDir, "POST_SHARE", config.stepTimeoutSec, onPopupDismissed, log)
                ?: throw IllegalStateException("返回首页后仍未找到探索 Tab")
        }

        device.tap(tabHit.node.bounds.centerX, tabHit.node.bounds.centerY)
        log("点击探索 Tab")
        delayFn((tabExploreRule.waitAfterSec * 1000).toLong().coerceAtLeast(800L))

        val (screenW, screenH) = device.windowSize()
        val seenFingerprints = mutableSetOf<String>()
        val maxAttempts = (config.maxFallbackRetries + 1).coerceAtLeast(1)

        var extractedTitle = ""
        var shareSheetOpened = false

        for (attempt in 0 until maxAttempts) {
            onPopupDismissed(interceptor.intercept(runDir, "POST_SHARE_FEED", log = log))
            var roots = device.dumpRoots()
            var chosen = pickUnseenCard(roots, postCardRule, seenFingerprints, screenH)
            if (chosen == null) {
                device.swipe(screenW / 2, (screenH * 0.78).toInt(), screenW / 2, (screenH * 0.28).toInt(), 320)
                delayFn(900L)
                roots = device.dumpRoots()
                chosen = pickUnseenCard(roots, postCardRule, seenFingerprints, screenH)
            }
            if (chosen == null) {
                throw IllegalStateException("探索页未能找到可点击的帖子卡片（第 ${attempt + 1} 次尝试）")
            }

            val fp = SelectorEngine.extractCardFingerprint(roots, postCardRule.resourceId, chosen.node.bounds)
            if (fp.isNotBlank()) seenFingerprints += fp
            log("打开帖子卡片 #${attempt + 1}: ${fp.ifBlank { chosen.node.bounds.toBoundsString() }}")
            device.tap(chosen.node.bounds.centerX, chosen.node.bounds.centerY)
            delayFn((postCardRule.waitAfterSec * 1000).toLong().coerceAtLeast(1_000L))

            // Look for open_share icon inside post (v4.3.1 \ue61b OR v4.3.3 white-UI bottom-bar relative share icon)
            val shareRule = openShareSteps.firstOrNull()
            var shareIconHit: MatchedNode? = null
            val quickPolls = (config.stepTimeoutSec.coerceAtMost(5).coerceAtLeast(2) * 2)
            var clearedPostMidway = false
            for (p in 0 until quickPolls) {
                val curRoots = device.dumpRoots()
                shareIconHit = shareRule?.let { SelectorEngine.matchRule(curRoots, it) }
                    ?: SelectorEngine.findPostBottomShareButton(curRoots, screenW, screenH)
                if (shareIconHit != null) break
                if (!clearedPostMidway && p == quickPolls / 2) {
                    clearedPostMidway = true
                    onPopupDismissed(interceptor.intercept(runDir, "POST_DETAIL", curRoots, log))
                }
                delayFn(500L)
            }

            if (shareIconHit == null) {
                if (attempt == maxAttempts - 1) {
                    onDump("post_no_share_button")
                }
                log("当前帖子未出现分享按钮，返回探索页下滑切换下一张卡片")
                device.pressBack()
                delayFn(800L)
                device.swipe(screenW / 2, (screenH * 0.78).toInt(), screenW / 2, (screenH * 0.28).toInt(), 320)
                delayFn(800L)
                continue
            }

            // Extract post title BEFORE clicking share icon (combining post page title + feed card title)
            val postRoots = device.dumpRoots()
            val detailTitle = SelectorEngine.extractPostTitle(postRoots)
            val feedTitle = SelectorEngine.extractFeedCardTitle(fp)
            extractedTitle = listOf(feedTitle, detailTitle)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" | ")
            log("已提取帖子标题关键词: ${extractedTitle.ifBlank { "(未提取到)" }}")

            log("已定位分享按钮: ${shareIconHit.ruleName} (${shareIconHit.matchedBy}) -> (${shareIconHit.node.bounds.centerX}, ${shareIconHit.node.bounds.centerY})")
            device.tap(shareIconHit.node.bounds.centerX, shareIconHit.node.bounds.centerY)
            delayFn(((shareRule?.waitAfterSec ?: 1.5) * 1000).toLong().coerceAtLeast(800L))
            shareSheetOpened = true
            break
        }

        if (!shareSheetOpened) {
            throw IllegalStateException("连续切换 $maxAttempts 张帖子卡片均未找到分享按钮")
        }

        if (config.shareMode == ShareMode.LINK_BROWSER) {
            val clipboardBaseline = linkBrowserShareExecutor.captureClipboardBaseline()
            val copyRules = rulesDoc.steps["copy_link_share"]
                ?.takeIf { it.isNotEmpty() }
                ?: listOf(
                    SelectorRule(name = "copy_link_text_fallback", text = "复制链接"),
                    SelectorRule(name = "copy_link_desc_fallback", description = "复制链接")
                )
            var copyLinkHit: MatchedNode? = null
            for ((index, rule) in copyRules.withIndex()) {
                val timeoutSec = if (index == copyRules.lastIndex) config.stepTimeoutSec else 2
                copyLinkHit = findRuleWithRetries(
                    rule,
                    interceptor,
                    runDir,
                    "LINK_BROWSER_SHARE",
                    timeoutSec,
                    onPopupDismissed,
                    log
                )
                if (copyLinkHit != null) break
            }
            if (copyLinkHit == null) {
                onDump("missing_copy_link_btn")
                throw IllegalStateException("分享面板未找到「复制链接」按钮")
            }
            device.tap(copyLinkHit.node.bounds.centerX, copyLinkHit.node.bounds.centerY)
            log("已点击「复制链接」，开始校验并打开分享网页")
            delayFn(1_000L)
            val outcome = linkBrowserShareExecutor.execute(
                clipboardBaseline = clipboardBaseline,
                onStepFailureDump = onDump
            )
            if (!outcome.ok) {
                throw IllegalStateException("链接浏览器分享失败: ${outcome.detail}")
            }
            return WeChatShareOutcome(
                ok = true,
                detail = outcome.detail,
                engineTrace = listOf("link_browser:copied_validated_and_opened")
            )
        }

        // Tap "微信好友" in share sheet
        val tapWeChatFriendRule = completeShareSteps.firstOrNull()
            ?: throw IllegalStateException("规则缺少 tap_share_wechat_friend 步骤")
        val weChatBtn = findRuleWithRetries(
            tapWeChatFriendRule,
            interceptor,
            runDir,
            "SHARE_SHEET",
            config.stepTimeoutSec,
            onPopupDismissed,
            log
        ) ?: run {
            onDump("missing_wechat_friend_btn")
            throw IllegalStateException("分享面板未找到「微信好友」按钮")
        }
        device.tap(weChatBtn.node.bounds.centerX, weChatBtn.node.bounds.centerY)
        log("已点击「微信好友」，移交微信双引擎执行器")
        delayFn((tapWeChatFriendRule.waitAfterSec * 1000).toLong().coerceAtLeast(1_000L))

        return weChatShareExecutor.execute(
            config = config,
            postTitle = extractedTitle,
            onStepFailureDump = onDump
        )
    }

    private fun pickUnseenCard(
        roots: List<UiNode>,
        cardRule: SelectorRule,
        seenFingerprints: Set<String>,
        screenH: Int
    ): MatchedNode? {
        val minY = (screenH * 0.16).toInt()
        val maxY = (screenH * 0.88).toInt()
        val allHits = SelectorEngine.findMatchingNodes(roots, cardRule)
        for (hit in allHits) {
            val b = hit.node.bounds
            if (b.height < 80 || b.centerY !in minY..maxY) continue
            val fp = SelectorEngine.extractCardFingerprint(roots, cardRule.resourceId, b)
            if (fp.isBlank() || fp !in seenFingerprints) {
                return hit
            }
        }
        return null
    }

    private suspend fun dismissSignGuideIfPresent(
        onPopupDismissed: (Int) -> Unit,
        log: (String) -> Unit
    ): Boolean {
        val roots = device.dumpRoots()
        val hit = SelectorEngine.matchRule(roots, SelectorRule(name = "sign_guide_id", resourceId = "sign_guide_i_know_btn"))
            ?: SelectorEngine.matchRule(roots, SelectorRule(name = "sign_guide_regex", textRegex = "^sign_guide_i_know_btn"))
            ?: SelectorEngine.matchRule(roots, SelectorRule(name = "sign_guide_text", text = "我知道了"))
        if (hit != null) {
            log("检测到签到页新手引导遮罩 (${hit.ruleName})，点击关闭")
            device.tap(hit.node.bounds.centerX, hit.node.bounds.centerY)
            onPopupDismissed(1)
            delayFn(1_000L)
            return true
        }
        return false
    }

    private suspend fun findRuleWithRetries(
        rule: SelectorRule,
        interceptor: PopupInterceptor,
        runDir: File,
        stage: String,
        timeoutSec: Int,
        onPopupDismissed: (Int) -> Unit,
        log: (String) -> Unit
    ): MatchedNode? {
        val maxPolls = (timeoutSec.coerceAtLeast(2) * 2)
        var clearedMidway = false
        for (i in 0 until maxPolls) {
            val roots = device.dumpRoots()
            val hit = SelectorEngine.matchRule(roots, rule)
            if (hit != null) return hit
            if (!clearedMidway && i == maxPolls / 2) {
                clearedMidway = true
                onPopupDismissed(interceptor.intercept(runDir, stage, roots, log))
            }
            delayFn(500L)
        }
        return null
    }

    private fun extractMetrics(roots: List<UiNode>): Pair<String, String> {
        var co = ""
        var energy = ""
        val queue = ArrayDeque(roots)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = n.text.trim()
            val resId = n.resourceId.trim()
            if (txt.isNotEmpty()) {
                if (co.isEmpty() && resId == "com.lynkco.customer:id/points_score" && txt.all { it.isDigit() }) {
                    co = txt
                }
                if (energy.isEmpty() && resId == "com.lynkco.customer:id/energy_body_value" && txt.all { it.isDigit() }) {
                    energy = txt
                }
                if (co.isEmpty()) {
                    CO_POINTS_REGEX.find(txt)?.groupValues?.getOrNull(1)?.let { co = it }
                }
                if (energy.isEmpty()) {
                    ENERGY_REGEX.find(txt)?.groupValues?.getOrNull(1)?.let { energy = it }
                }
            }
            n.children.forEach { queue.addLast(it) }
        }
        return co to energy
    }

    private suspend fun awaitShizukuReady(log: (String) -> Unit): Boolean {
        if (device.isShizukuAliveAndAuthorized()) return true
        val maxWait = shizukuReadyTimeoutMs.coerceAtLeast(0L)
        if (maxWait == 0L) return false
        val stepMs = shizukuPollIntervalMs.coerceIn(50L, 1_000L)
        log("Shizuku 尚未就绪，等待冷启动 Binder 回调（最多 ${maxWait}ms）...")
        var waited = 0L
        while (waited < maxWait) {
            delayFn(stepMs)
            waited += stepMs
            if (device.isShizukuAliveAndAuthorized()) {
                log("Shizuku 冷启动等待 ${waited}ms 后已就绪")
                return true
            }
        }
        return false
    }

    private fun buildNotificationSummary(record: RunRecord, isUnlockOrShizuku: Boolean): String {
        val lines = mutableListOf<String>()
        if (record.status == "success") {
            lines += "签到：${when (record.signStatus) {
                "already_signed" -> "今日已签到"
                "skipped" -> "未执行（单独分享）"
                else -> "签到成功"
            }}"
            lines += "分享：${if (record.shareStatus == "skipped") "已跳过（仅签到模式）" else "帖子分享完成"}"
            if (record.coPoints.isNotBlank()) lines += "Co 积分：${record.coPoints}"
            if (record.energy.isNotBlank()) lines += "能量体：${record.energy}"
            if (record.popupsDismissed > 0) lines += "弹窗清障：${record.popupsDismissed} 次"
        } else {
            lines += "原因：${record.error}"
            if (isUnlockOrShizuku) {
                lines += "提示：本类安全中止不会自动重试，请打开 App 查看引导或重置状态。"
            }
        }
        return lines.joinToString("\n")
    }

    companion object {
        private val CO_POINTS_REGEX = Regex("""Co\s*积分[:：\s]*(\d+)""", RegexOption.IGNORE_CASE)
        private val ENERGY_REGEX = Regex("""能量体?[:：\s]*(\d+)""")
    }
}

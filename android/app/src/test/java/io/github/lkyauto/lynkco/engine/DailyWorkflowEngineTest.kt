package io.github.lkyauto.lynkco.engine

import io.github.lkyauto.lynkco.calibration.CalibrationStore
import io.github.lkyauto.lynkco.notify.LocalNotificationSink
import io.github.lkyauto.lynkco.notify.NotificationDispatcher
import io.github.lkyauto.lynkco.notify.NotifyPriority
import io.github.lkyauto.lynkco.ocr.OcrEngine
import io.github.lkyauto.lynkco.ocr.OcrLine
import io.github.lkyauto.lynkco.rules.NodeBounds
import io.github.lkyauto.lynkco.rules.RulesRepository
import io.github.lkyauto.lynkco.rules.UiNode
import io.github.lkyauto.lynkco.scheduler.DailyAlarmScheduler
import io.github.lkyauto.lynkco.shizuku.AccessibilityBackend
import io.github.lkyauto.lynkco.shizuku.AccessibilityGuard
import io.github.lkyauto.lynkco.shizuku.PrivilegedShell
import io.github.lkyauto.lynkco.shizuku.ShellExecResult
import io.github.lkyauto.lynkco.state.AppConfig
import io.github.lkyauto.lynkco.state.DailyDoneStore
import io.github.lkyauto.lynkco.state.EncryptedConfigStore
import io.github.lkyauto.lynkco.state.RunArchiveStore
import io.github.lkyauto.lynkco.state.SecretCipher
import io.github.lkyauto.lynkco.state.ShareMode
import io.github.lkyauto.lynkco.state.UnlockMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class DailyWorkflowEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val passCipher = object : SecretCipher {
        override fun encrypt(plain: String): String = plain
        override fun decrypt(cipherText: String): String = cipherText
    }

    private fun defaultRulesJson(): String =
        File("src/main/assets/rules_default.json").readText(Charsets.UTF_8)

    private class FakeShell(
        var shizukuAlive: Boolean = true,
        var aliveSupplier: (() -> Boolean)? = null
    ) : PrivilegedShell {
        var enabledServices: String = ""
        var a11yEnabled: String = "0"
        var onServicesChanged: ((String) -> Unit)? = null
        val commands = mutableListOf<String>()

        override suspend fun exec(cmd: String, timeoutMs: Long): ShellExecResult {
            commands += cmd
            return when {
                cmd.startsWith("settings get secure enabled_accessibility_services") ->
                    ShellExecResult(0, enabledServices, "")
                cmd.startsWith("settings get secure accessibility_enabled") ->
                    ShellExecResult(0, a11yEnabled, "")
                cmd.startsWith("settings put secure enabled_accessibility_services ") -> {
                    enabledServices = cmd.removePrefix("settings put secure enabled_accessibility_services ")
                        .trim().removeSurrounding("'")
                    onServicesChanged?.invoke(enabledServices)
                    ShellExecResult(0, "", "")
                }
                cmd.startsWith("settings delete secure enabled_accessibility_services") -> {
                    enabledServices = ""
                    onServicesChanged?.invoke("")
                    ShellExecResult(0, "", "")
                }
                cmd.startsWith("settings put secure accessibility_enabled ") -> {
                    a11yEnabled = cmd.removePrefix("settings put secure accessibility_enabled ").trim()
                    ShellExecResult(0, "", "")
                }
                else -> ShellExecResult(0, "", "")
            }
        }

        override suspend fun captureScreenPng(): ByteArray? = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2)
        override suspend fun getScreenSize(): Pair<Int, Int> = 1080 to 2400
        override fun isShizukuAliveAndAuthorized(): Boolean = aliveSupplier?.invoke() ?: shizukuAlive
    }

    private class FakeA11y : AccessibilityBackend {
        override var isConnected: Boolean = false
        var currentRootsProvider: () -> List<UiNode> = { emptyList() }
        override fun dumpRoots(): List<UiNode> = currentRootsProvider()
        override suspend fun dispatchTap(x: Int, y: Int): Boolean = true
        override suspend fun dispatchSwipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean = true
        override fun performBack(): Boolean = true
    }

    private open class ScriptedWorkflowDevice(
        private val shell: FakeShell,
        private val a11y: FakeA11y,
        var lockStatus: LockStatus = LockStatus(true, false, "unlocked")
    ) : DeviceController(shell, a11y) {
        var screenState = "home_with_popup"
        var signed = false
        var cardIndexOnFeed = 0
        var firstCardUnshareable = false
        var failOnSignStep = false
        var slept = false
        var woke = false
        val taps = mutableListOf<Pair<Int, Int>>()
        var clipboardBefore = ""
        var clipboardAfter = ""
        var openedBrowserUrl: String? = null
        var browserOpenCount = 0
        var returnedFromBrowser = false
        private var linkCopied = false

        override suspend fun checkLockStatus(): LockStatus = lockStatus
        override suspend fun wakeScreen() {
            woke = true
        }

        override suspend fun swipeUpToUnlock() {
            lockStatus = LockStatus(true, false, "unlocked")
        }

        override suspend fun sleepScreen() {
            slept = true
        }

        override suspend fun startApp(packageName: String) {
            if (packageName == "com.lynkco.customer" && (screenState == "wechat" || screenState == "browser")) {
                if (screenState == "browser") returnedFromBrowser = true
                screenState = "home"
            }
        }

        override suspend fun readClipboardSnapshot(): String =
            if (linkCopied) clipboardAfter else clipboardBefore

        override suspend fun openUrlInBrowser(url: String) {
            openedBrowserUrl = url
            browserOpenCount++
            screenState = "browser"
        }

        override suspend fun getForegroundComponent(): String {
            return if (screenState == "wechat") {
                "com.tencent.mm/com.tencent.mm.ui.transmit.SelectConversationUI"
            } else {
                "com.lynkco.customer/.MainActivity"
            }
        }

        override suspend fun getForegroundPackage(roots: List<UiNode>?): String {
            return if (screenState == "wechat") "com.tencent.mm" else "com.lynkco.customer"
        }

        override suspend fun dumpRoots(): List<UiNode> = when (screenState) {
            "home_with_popup" -> listOf(
                UiNode(
                    packageName = "com.lynkco.customer",
                    children = listOf(
                        UiNode(contentDesc = "关闭弹窗", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(480, 1800, 600, 1920)),
                        UiNode(resourceId = "com.lynkco.customer:id/ly_tab_my", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(800, 2200, 1000, 2360))
                    )
                )
            )
            "home" -> listOf(
                UiNode(
                    packageName = "com.lynkco.customer",
                    children = listOf(
                        UiNode(resourceId = "com.lynkco.customer:id/ly_tab_explore", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(100, 2200, 300, 2360)),
                        UiNode(resourceId = "com.lynkco.customer:id/ly_tab_my", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(800, 2200, 1000, 2360))
                    )
                )
            )
            "my" -> listOf(
                UiNode(
                    packageName = "com.lynkco.customer",
                    children = listOf(
                        UiNode(resourceId = "com.lynkco.customer:id/mine_root_ly", packageName = "com.lynkco.customer"),
                        UiNode(resourceId = "com.lynkco.customer:id/signIn", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(760, 220, 980, 320)),
                        UiNode(text = "Co积分 1580", packageName = "com.lynkco.customer", bounds = NodeBounds(60, 420, 320, 480))
                    )
                )
            )
            "sign_guide" -> listOf(
                UiNode(
                    packageName = "com.lynkco.customer",
                    children = listOf(
                        UiNode(resourceId = "sign_task", packageName = "com.lynkco.customer"),
                        UiNode(resourceId = "sign_guide_i_know_btn", text = "我知道了", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(340, 1400, 740, 1500))
                    )
                )
            )
            "sign" -> listOf(
                UiNode(
                    packageName = "com.lynkco.customer",
                    children = listOf(
                        UiNode(resourceId = "sign_task", packageName = "com.lynkco.customer"),
                        UiNode(
                            text = if (signed) "已签到" else "立即签到",
                            packageName = "com.lynkco.customer",
                            clickable = true,
                            bounds = NodeBounds(300, 600, 780, 720)
                        )
                    )
                )
            )
            "explore" -> {
                val cardTitle = if (cardIndexOnFeed == 0) "不可分享的活动卡片A" else "领克08冬季续航实测分享"
                listOf(
                    UiNode(
                        packageName = "com.lynkco.customer",
                        children = listOf(
                            UiNode(resourceId = "com.lynkco.customer:id/ly_tab_explore", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(100, 2200, 300, 2360)),
                            UiNode(
                                resourceId = "com.lynkco.customer:id/ll_parent",
                                packageName = "com.lynkco.customer",
                                clickable = true,
                                bounds = NodeBounds(40, 400, 1040, 1200),
                                children = listOf(
                                    UiNode(text = cardTitle, className = "android.widget.TextView", bounds = NodeBounds(60, 500, 960, 600))
                                )
                            )
                        )
                    )
                )
            }
            "post_unshareable" -> listOf(
                UiNode(
                    packageName = "com.lynkco.customer",
                    children = listOf(
                        UiNode(resourceId = "articleContent", packageName = "com.lynkco.customer"),
                        UiNode(text = "不可分享的活动卡片A", className = "android.widget.TextView", bounds = NodeBounds(60, 260, 960, 340))
                    )
                )
            )
            "post_shareable" -> listOf(
                UiNode(
                    packageName = "com.lynkco.customer",
                    children = listOf(
                        UiNode(resourceId = "articleContent", packageName = "com.lynkco.customer"),
                        UiNode(text = "领克08冬季续航实测分享", className = "android.widget.TextView", bounds = NodeBounds(60, 260, 960, 340)),
                        UiNode(contentDesc = "\ue61b", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(920, 2220, 1040, 2340))
                    )
                )
            )
            "share_sheet" -> listOf(
                UiNode(
                    packageName = "com.lynkco.customer",
                    children = listOf(
                        UiNode(contentDesc = "分享到", packageName = "com.lynkco.customer", bounds = NodeBounds(400, 1700, 680, 1760)),
                        UiNode(contentDesc = "微信好友", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(100, 1900, 260, 2060)),
                        UiNode(text = "复制链接", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(340, 1900, 500, 2060))
                    )
                )
            )
            else -> emptyList()
        }

        override suspend fun tap(x: Int, y: Int) {
            taps += x to y
            when (screenState) {
                "home_with_popup" -> if (y in 1800..1920) screenState = "home"
                "home" -> when {
                    x > 700 && y > 2100 -> screenState = "my"
                    x < 400 && y > 2100 -> screenState = "explore"
                }
                "my" -> if (y in 200..350) {
                    if (failOnSignStep) throw IllegalStateException("模拟签到页崩溃")
                    screenState = "sign_guide"
                }
                "sign_guide" -> if (y in 1350..1550) screenState = "sign"
                "sign" -> if (y in 580..740) signed = true
                "explore" -> if (y in 400..1200) {
                    screenState = if (firstCardUnshareable && cardIndexOnFeed == 0) "post_unshareable" else "post_shareable"
                }
                "post_shareable" -> if (x > 900 && y > 2150) screenState = "share_sheet"
                "share_sheet" -> when {
                    x < 300 && y > 1850 -> screenState = "wechat"
                    x in 300..600 && y > 1850 -> linkCopied = true
                }
            }
        }

        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int) {
            if (screenState == "explore") {
                cardIndexOnFeed++
            }
        }

        override suspend fun pressBack() {
            when (screenState) {
                "sign", "sign_guide" -> screenState = "home"
                "post_unshareable", "post_shareable" -> screenState = "explore"
            }
        }
    }

    private fun buildEngine(
        shell: FakeShell,
        a11y: FakeA11y,
        device: ScriptedWorkflowDevice,
        cfg: AppConfig,
        notifications: MutableList<Pair<String, NotifyPriority>>
    ): Triple<DailyWorkflowEngine, DailyDoneStore, RunArchiveStore> {
        val ourComp = "io.github.lkyauto.lynkco/io.github.lkyauto.lynkco.a11y.LynkCoAccessibilityService"
        shell.onServicesChanged = { s -> a11y.isConnected = s.contains(ourComp) }
        val cfgStore = EncryptedConfigStore(File(tempFolder.root, "cfg.json"), passCipher).apply { save(cfg) }
        val doneStore = DailyDoneStore(File(tempFolder.root, "done.json"))
        val archiveStore = RunArchiveStore(File(tempFolder.root, "runs"))
        val calStore = CalibrationStore(File(tempFolder.root, "cal.json"))
        val rulesRepo = RulesRepository({ defaultRulesJson() }, File(tempFolder.root, "rules_override.json"))
        val guard = AccessibilityGuard(shell, a11y, cfgStore, ourComp, delayFn = {})
        val unlock = UnlockController(device, cfgStore, delayFn = {})
        val ocrFrames = ArrayDeque(
            listOf(
                listOf(OcrLine("文件传输助手", NodeBounds(100, 500, 420, 560))),
                listOf(OcrLine("发送", NodeBounds(740, 1800, 920, 1880))),
                listOf(OcrLine("留在微信", NodeBounds(600, 1450, 840, 1520))),
                listOf(OcrLine("领克08冬季续航实测分享", NodeBounds(200, 1500, 880, 1620)))
            )
        )
        val ocr = object : OcrEngine {
            override suspend fun recognizePng(pngBytes: ByteArray): List<OcrLine> =
                if (ocrFrames.size > 1) ocrFrames.removeFirst() else ocrFrames.first()
        }
        val weChatExec = WeChatShareExecutor(device, ocr, calStore, delayFn = {})
        val notifier = NotificationDispatcher(
            localSink = object : LocalNotificationSink {
                override fun post(title: String, body: String, priority: NotifyPriority) {
                    notifications += title to priority
                }
            }
        )
        val engine = DailyWorkflowEngine(
            device = device,
            a11yGuard = guard,
            unlockController = unlock,
            rulesRepository = rulesRepo,
            weChatShareExecutor = weChatExec,
            configStore = cfgStore,
            dailyDoneStore = doneStore,
            runArchiveStore = archiveStore,
            notificationDispatcher = notifier,
            clockDate = { LocalDate.of(2026, 12, 13) },
            nowIso = { "2026-12-13T06:30:00+08:00" },
            delayFn = {}
        )
        return Triple(engine, doneStore, archiveStore)
    }

    @Test
    fun alreadyDoneTodaySkipsWithoutTouchingShizukuOrUnlock() = runTest {
        val shell = FakeShell(shizukuAlive = false)
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(shell, a11y, LockStatus(false, true, "screen_off"))
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, doneStore, _) = buildEngine(
            shell, a11y, device,
            AppConfig(shareMode = ShareMode.SMART_OCR_FIRST, notifyOnSkip = true),
            notices
        )
        doneStore.recordSuccess(LocalDate.of(2026, 12, 13), "prev_run", "signed", "shared")

        val rec = engine.run(WorkflowRunOptions(forceRun = false))
        assertEquals("skipped", rec.status)
        assertFalse(device.woke)
        assertTrue(shell.commands.isEmpty())
        assertEquals(1, notices.size)
    }

    @Test
    fun shizukuOfflineSendsHighPriorityAlertWithoutWakingScreen() = runTest {
        val shell = FakeShell(shizukuAlive = false)
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(shell, a11y, LockStatus(false, true, "screen_off"))
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, _, _) = buildEngine(shell, a11y, device, AppConfig(), notices)

        val rec = engine.run()
        assertEquals("failed", rec.status)
        assertTrue(rec.error.contains("Shizuku"))
        assertFalse(device.woke)
        assertEquals(NotifyPriority.HIGH_ALERT, notices.firstOrNull()?.second)
    }

    @Test
    fun fullSignAndShareWorkflowDismissesPopupAndSignGuideAndRecordsDailyDoneAndReleasesA11y() = runTest {
        val shell = FakeShell(shizukuAlive = true)
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(shell, a11y)
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, doneStore, _) = buildEngine(shell, a11y, device, AppConfig(), notices)

        val rec = engine.run()
        assertEquals("Expected success, error=${rec.error}", "success", rec.status)
        assertEquals("signed", rec.signStatus)
        assertEquals("shared", rec.shareStatus)
        assertTrue(rec.popupsDismissed >= 1)
        assertTrue(doneStore.isDoneToday(LocalDate.of(2026, 12, 13), requireShare = true).done)
        assertFalse("Accessibility service must be released in finally", a11y.isConnected)
    }

    @Test
    fun linkBrowserShareModeCopiesFreshLinkOpensBrowserAndRecordsDailyDone() = runTest {
        val shell = FakeShell(shizukuAlive = true)
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(shell, a11y).apply {
            screenState = "home"
            clipboardBefore = "old clipboard"
            clipboardAfter = "mClip=text=https://h5.lynkco.com/share/42?x=1&y=2"
        }
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, doneStore, _) = buildEngine(
            shell, a11y, device,
            AppConfig(shareMode = ShareMode.LINK_BROWSER, stepTimeoutSec = 2),
            notices
        )

        val rec = engine.run()

        assertEquals("Expected success, error=${rec.error}", "success", rec.status)
        assertEquals("shared", rec.shareStatus)
        assertEquals("https://h5.lynkco.com/share/42?x=1&y=2", device.openedBrowserUrl)
        assertTrue(device.returnedFromBrowser)
        assertTrue(doneStore.isDoneToday(LocalDate.of(2026, 12, 13), requireShare = true).done)
        assertFalse(a11y.isConnected)
    }

    @Test
    fun linkBrowserShareModeDoesNotReuseUnchangedClipboard() = runTest {
        val shell = FakeShell(shizukuAlive = true)
        val a11y = FakeA11y()
        val oldLink = "mClip=text=https://h5.lynkco.com/share/old"
        val device = ScriptedWorkflowDevice(shell, a11y).apply {
            screenState = "home"
            clipboardBefore = oldLink
            clipboardAfter = oldLink
        }
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, doneStore, _) = buildEngine(
            shell, a11y, device,
            AppConfig(shareMode = ShareMode.LINK_BROWSER, stepTimeoutSec = 2),
            notices
        )

        val rec = engine.run()

        assertEquals("failed", rec.status)
        assertNull(device.openedBrowserUrl)
        assertFalse(doneStore.isDoneToday(LocalDate.of(2026, 12, 13), requireShare = true).done)
    }

    @Test
    fun shareOnlyModeSkipsSignAndFullRunOnlyCompletesSignWithoutResharing() = runTest {
        val shell = FakeShell(shizukuAlive = true)
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(shell, a11y).apply {
            screenState = "home"
            clipboardBefore = "old clipboard"
            clipboardAfter = "mClip=text=https://h5.lynkco.com/share/42?x=1&y=2"
        }
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, doneStore, _) = buildEngine(
            shell, a11y, device,
            AppConfig(shareMode = ShareMode.LINK_BROWSER, stepTimeoutSec = 2),
            notices
        )
        val today = LocalDate.of(2026, 12, 13)

        val shareRec = engine.run(WorkflowRunOptions(shareOnlyOverride = true))

        assertEquals("Expected share-only success, error=${shareRec.error}", "success", shareRec.status)
        assertEquals("skipped", shareRec.signStatus)
        assertFalse(shareRec.stateHistory.contains("DAILY_SIGN"))
        assertEquals(1, device.browserOpenCount)
        assertTrue(doneStore.isShareDoneToday(today))
        assertFalse(doneStore.isDoneToday(today, requireShare = false).done)

        device.screenState = "home"
        val fullRec = engine.run()

        assertEquals("Expected sign-only completion after shared, error=${fullRec.error}", "success", fullRec.status)
        assertEquals("signed", fullRec.signStatus)
        assertEquals("shared", fullRec.shareStatus)
        assertEquals(1, device.browserOpenCount)
        assertTrue(doneStore.isDoneToday(today, requireShare = true).done)
    }

    @Test
    fun shareOnlyModeSkipsAlreadySharedDayWithoutTouchingShizuku() = runTest {
        val shell = FakeShell(shizukuAlive = false)
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(shell, a11y)
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, doneStore, _) = buildEngine(
            shell, a11y, device,
            AppConfig(shareMode = ShareMode.LINK_BROWSER),
            notices
        )
        doneStore.recordShareSuccess(LocalDate.of(2026, 12, 13), "previous_share")

        val rec = engine.run(WorkflowRunOptions(shareOnlyOverride = true))

        assertEquals("skipped", rec.status)
        assertTrue(shell.commands.isEmpty())
        assertFalse(device.woke)
    }

    @Test
    fun unshareableFirstPostCardAutoScrollsToSecondDistinctCard() = runTest {
        val shell = FakeShell(shizukuAlive = true)
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(shell, a11y).apply {
            screenState = "home"
            firstCardUnshareable = true
        }
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, _, _) = buildEngine(shell, a11y, device, AppConfig(stepTimeoutSec = 2), notices)

        val rec = engine.run()
        assertEquals("Expected success after switching card, error=${rec.error}", "success", rec.status)
        assertEquals(1, device.cardIndexOnFeed)
        assertEquals("shared", rec.shareStatus)
    }

    @Test
    fun failureMidRunArchivesXmlAndPngAndStillReleasesA11yAndSleepsIfUnlockedByScript() = runTest {
        val shell = FakeShell(shizukuAlive = true)
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(
            shell, a11y,
            lockStatus = LockStatus(false, true, "screen_off")
        ).apply {
            screenState = "home"
            failOnSignStep = true
        }
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, _, archiveStore) = buildEngine(
            shell, a11y, device,
            AppConfig(unlockMode = UnlockMode.SWIPE, lockAfterRun = true),
            notices
        )

        val rec = engine.run()
        assertEquals("failed", rec.status)
        assertFalse("A11y must be released even on failure", a11y.isConnected)
        assertTrue("Must sleep screen when unlocked by script", device.slept)
        assertTrue("Failure should archive XML dump", rec.xmlFiles.isNotEmpty())
        assertTrue("Failure should archive PNG dump", rec.screenshotFiles.isNotEmpty())
        val runDir = archiveStore.getRunDir(rec.runId)
        assertTrue(File(runDir, rec.xmlFiles.first()).exists())
        assertTrue(File(runDir, rec.screenshotFiles.first()).exists())
    }

    @Test
    fun computeNextTriggerMillisSchedulesTodayOrTomorrowCorrectly() {
        val zone = ZoneId.of("Asia/Shanghai")
        val beforeRun = ZonedDateTime.of(2026, 12, 13, 6, 0, 0, 0, zone)
        val trigSameDay = DailyAlarmScheduler.computeNextTriggerMillis(6, 30, beforeRun)
        val expectedSameDay = ZonedDateTime.of(2026, 12, 13, 6, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expectedSameDay, trigSameDay)

        val afterRun = ZonedDateTime.of(2026, 12, 13, 6, 35, 0, 0, zone)
        val trigNextDay = DailyAlarmScheduler.computeNextTriggerMillis(6, 30, afterRun)
        val expectedNextDay = ZonedDateTime.of(2026, 12, 14, 6, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expectedNextDay, trigNextDay)
    }

    @Test
    fun computeNextTriggerPicksEarliestOfMultipleDailyTimes() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = ZonedDateTime.of(2026, 12, 13, 13, 0, 0, 0, zone)
        val config = AppConfig(scheduleTimes = listOf("06:30", "12:00", "18:30"))

        val next = DailyAlarmScheduler.computeNextTrigger(config, now)
        val expected = ZonedDateTime.of(2026, 12, 13, 18, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expected, next)

        val afterAll = ZonedDateTime.of(2026, 12, 13, 19, 0, 0, 0, zone)
        val nextDay = DailyAlarmScheduler.computeNextTrigger(config, afterAll)
        val expectedNextDay = ZonedDateTime.of(2026, 12, 14, 6, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expectedNextDay, nextDay)
    }

    @Test
    fun lockedFirstAlarmDoesNotBlockCatchUpOnNextAlarm() = runTest {
        val shell = FakeShell(shizukuAlive = true)
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(
            shell, a11y,
            lockStatus = LockStatus(false, true, "screen_off")
        )
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, doneStore, _) = buildEngine(
            shell, a11y, device,
            AppConfig(shareMode = ShareMode.SIGN_ONLY, unlockMode = UnlockMode.ABORT),
            notices
        )
        val today = LocalDate.of(2026, 12, 13)

        val first = engine.run()
        assertEquals("failed", first.status)
        assertTrue(first.error.contains("锁屏"))
        assertFalse(doneStore.isDoneToday(today, requireShare = false).done)

        device.lockStatus = LockStatus(true, false, "unlocked")
        val second = engine.run()
        assertEquals("Expected catch-up success, error=${second.error}", "success", second.status)
        assertTrue(doneStore.isDoneToday(today, requireShare = false).done)
    }

    @Test
    fun slowH5AlreadySignedAndSignGuideRegexAndDay2PostPageRecoveryAndRealMetrics() = runTest {
        val shell = FakeShell(shizukuAlive = true)
        val a11y = FakeA11y()
        var signPagePollCount = 0
        val device = object : ScriptedWorkflowDevice(shell, a11y) {
            init {
                screenState = "day2_post_leftover"
                signed = true
            }

            override suspend fun dumpRoots(): List<UiNode> = when (screenState) {
                "day2_post_leftover" -> listOf(
                    UiNode(
                        packageName = "com.lynkco.customer",
                        children = listOf(UiNode(resourceId = "articleContent", packageName = "com.lynkco.customer"))
                    )
                )
                "my" -> listOf(
                    UiNode(
                        packageName = "com.lynkco.customer",
                        children = listOf(
                            UiNode(resourceId = "com.lynkco.customer:id/mine_root_ly", packageName = "com.lynkco.customer"),
                            UiNode(resourceId = "com.lynkco.customer:id/signIn", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(760, 220, 980, 320)),
                            UiNode(resourceId = "com.lynkco.customer:id/points_score", text = "501", packageName = "com.lynkco.customer", bounds = NodeBounds(60, 420, 200, 480)),
                            UiNode(resourceId = "com.lynkco.customer:id/energy_body_value", text = "1502", packageName = "com.lynkco.customer", bounds = NodeBounds(300, 420, 460, 480))
                        )
                    )
                )
                "sign_guide" -> listOf(
                    UiNode(
                        packageName = "com.lynkco.customer",
                        children = listOf(
                            UiNode(resourceId = "sign_task", packageName = "com.lynkco.customer"),
                            // Non-exact suffix matching Python ^sign_guide_i_know_btn regex
                            UiNode(text = "sign_guide_i_know_btn_2026", packageName = "com.lynkco.customer", clickable = true, bounds = NodeBounds(340, 1400, 740, 1500))
                        )
                    )
                )
                "sign" -> {
                    signPagePollCount++
                    if (signPagePollCount < 3) {
                        // Slow H5 page still loading before "已签到" renders
                        listOf(UiNode(packageName = "com.lynkco.customer", children = listOf(UiNode(resourceId = "sign_task", packageName = "com.lynkco.customer"))))
                    } else {
                        super.dumpRoots()
                    }
                }
                else -> super.dumpRoots()
            }

            override suspend fun pressBack() {
                if (screenState == "day2_post_leftover") {
                    screenState = "home"
                } else {
                    super.pressBack()
                }
            }
        }
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val (engine, _, _) = buildEngine(
            shell, a11y, device,
            AppConfig(shareMode = ShareMode.SIGN_ONLY, stepTimeoutSec = 6),
            notices
        )

        val rec = engine.run()
        assertEquals("Expected success on Day-2 slow H5 already_signed, error=${rec.error}", "success", rec.status)
        assertEquals("already_signed", rec.signStatus)
        assertEquals("501", rec.coPoints)
        assertEquals("1502", rec.energy)
    }

    @Test
    fun concurrentRunsRejectedBySingleFlightMutex() = runTest {
        val shell = FakeShell(shizukuAlive = true)
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(shell, a11y)
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val sharedMutex = kotlinx.coroutines.sync.Mutex(locked = true)
        val (baseEngine, _, _) = buildEngine(shell, a11y, device, AppConfig(shareMode = ShareMode.SIGN_ONLY), notices)
        // Verify DailyWorkflowEngine rejects overlapping execution cleanly when mutex is already held
        val lockedEngine = DailyWorkflowEngine(
            device = device,
            a11yGuard = AccessibilityGuard(shell, a11y, EncryptedConfigStore(File(tempFolder.root, "c2.json"), passCipher), "pkg/.Svc", delayFn = {}),
            unlockController = UnlockController(device, EncryptedConfigStore(File(tempFolder.root, "c2.json"), passCipher), delayFn = {}),
            rulesRepository = RulesRepository({ defaultRulesJson() }, File(tempFolder.root, "r2.json")),
            weChatShareExecutor = WeChatShareExecutor(device, object : OcrEngine { override suspend fun recognizePng(pngBytes: ByteArray) = emptyList<OcrLine>() }, CalibrationStore(File(tempFolder.root, "cal2.json")), delayFn = {}),
            configStore = EncryptedConfigStore(File(tempFolder.root, "c2.json"), passCipher),
            dailyDoneStore = DailyDoneStore(File(tempFolder.root, "d2.json")),
            runArchiveStore = RunArchiveStore(File(tempFolder.root, "runs2")),
            notificationDispatcher = NotificationDispatcher(object : LocalNotificationSink { override fun post(title: String, body: String, priority: NotifyPriority) = Unit }),
            executionMutex = sharedMutex,
            delayFn = {}
        )
        val rec = lockedEngine.run(WorkflowRunOptions(sendNotifications = false))
        assertEquals("busy", rec.status)
        assertTrue(rec.error.contains("正在执行"))
        assertTrue(baseEngine.toString().isNotEmpty())
    }

    @Test
    fun collapsedWebViewOnSignPageFallsBackToOfflineOcr() = runTest {
        val shell = FakeShell(shizukuAlive = true)
        val a11y = FakeA11y()
        val device = object : ScriptedWorkflowDevice(shell, a11y) {
            init {
                screenState = "home"
            }

            override suspend fun dumpRoots(): List<UiNode> = when (screenState) {
                "sign_guide", "sign" -> listOf(
                    // Mirrors real Android 17 Chromium WebView bug: collapsed empty <node resource-id="app" bounds=[0,0][1344,0]>
                    UiNode(
                        className = "android.webkit.WebView",
                        packageName = "com.lynkco.customer",
                        bounds = NodeBounds(0, 0, 1344, 2920),
                        children = listOf(
                            UiNode(
                                resourceId = "app",
                                className = "android.widget.TextView",
                                packageName = "com.lynkco.customer",
                                bounds = NodeBounds(0, 0, 1344, 0)
                            )
                        )
                    )
                )
                else -> super.dumpRoots()
            }
        }
        val ourComp = "io.github.lkyauto.lynkco/io.github.lkyauto.lynkco.a11y.LynkCoAccessibilityService"
        shell.onServicesChanged = { s -> a11y.isConnected = s.contains(ourComp) }
        val cfgStore = EncryptedConfigStore(File(tempFolder.root, "cfg_wv.json"), passCipher).apply {
            save(AppConfig(shareMode = ShareMode.SIGN_ONLY, stepTimeoutSec = 6))
        }
        val signOcr = object : OcrEngine {
            override suspend fun recognizePng(pngBytes: ByteArray): List<OcrLine> = listOf(
                OcrLine("签到", NodeBounds(580, 210, 760, 290)),
                OcrLine("已连续签到 42 天", NodeBounds(120, 650, 560, 730)),
                OcrLine("已签到", NodeBounds(580, 2720, 760, 2820))
            )
        }
        val engine = DailyWorkflowEngine(
            device = device,
            a11yGuard = AccessibilityGuard(shell, a11y, cfgStore, ourComp, delayFn = {}),
            unlockController = UnlockController(device, cfgStore, delayFn = {}),
            rulesRepository = RulesRepository({ defaultRulesJson() }, File(tempFolder.root, "rules_wv.json")),
            weChatShareExecutor = WeChatShareExecutor(device, signOcr, CalibrationStore(File(tempFolder.root, "cal_wv.json")), delayFn = {}),
            configStore = cfgStore,
            dailyDoneStore = DailyDoneStore(File(tempFolder.root, "done_wv.json")),
            runArchiveStore = RunArchiveStore(File(tempFolder.root, "runs_wv")),
            notificationDispatcher = NotificationDispatcher(object : LocalNotificationSink {
                override fun post(title: String, body: String, priority: NotifyPriority) = Unit
            }),
            ocrEngine = signOcr,
            delayFn = {}
        )

        val rec = engine.run(WorkflowRunOptions(sendNotifications = false))
        assertEquals("Expected WebView OCR fallback to confirm already_signed, error=${rec.error}", "success", rec.status)
        assertEquals("already_signed", rec.signStatus)
    }

    @Test
    fun coldStartDelayedShizukuBinderRecoversWithinWaitWindow() = runTest {
        var checkCount = 0
        val shell = FakeShell(aliveSupplier = {
            checkCount++
            checkCount >= 5 // First 4 checks false (simulates ~1000ms cold-start sendBinder delay), 5th succeeds
        })
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(shell, a11y).apply { screenState = "home" }
        val ourComp = "io.github.lkyauto.lynkco/io.github.lkyauto.lynkco.a11y.LynkCoAccessibilityService"
        shell.onServicesChanged = { s -> a11y.isConnected = s.contains(ourComp) }
        val cfgStore = EncryptedConfigStore(File(tempFolder.root, "cfg_cold.json"), passCipher).apply {
            save(AppConfig(shareMode = ShareMode.SIGN_ONLY))
        }
        val delays = mutableListOf<Long>()
        val engine = DailyWorkflowEngine(
            device = device,
            a11yGuard = AccessibilityGuard(shell, a11y, cfgStore, ourComp, delayFn = {}),
            unlockController = UnlockController(device, cfgStore, delayFn = {}),
            rulesRepository = RulesRepository({ defaultRulesJson() }, File(tempFolder.root, "rules_cold.json")),
            weChatShareExecutor = WeChatShareExecutor(
                device,
                object : OcrEngine { override suspend fun recognizePng(pngBytes: ByteArray) = emptyList<OcrLine>() },
                CalibrationStore(File(tempFolder.root, "cal_cold.json")),
                delayFn = {}
            ),
            configStore = cfgStore,
            dailyDoneStore = DailyDoneStore(File(tempFolder.root, "done_cold.json")),
            runArchiveStore = RunArchiveStore(File(tempFolder.root, "runs_cold")),
            notificationDispatcher = NotificationDispatcher(object : LocalNotificationSink {
                override fun post(title: String, body: String, priority: NotifyPriority) = Unit
            }),
            delayFn = { ms -> delays += ms },
            shizukuReadyTimeoutMs = 5_000L,
            shizukuPollIntervalMs = 250L
        )

        val rec = engine.run(WorkflowRunOptions(sendNotifications = false))
        assertEquals("Expected delayed cold-start Shizuku binder to recover cleanly, error=${rec.error}", "success", rec.status)
        assertTrue("Should have polled at least 4 times before succeeding", checkCount >= 5)
        assertTrue("Should log cold-start recovery wait", rec.logLines.any { it.contains("冷启动等待") && it.contains("已就绪") })
        assertTrue("Should have delayed 250ms per poll", delays.take(4).all { it == 250L })
    }

    @Test
    fun shizukuStaysOfflinePastWaitWindowFailsAndAlerts() = runTest {
        var checkCount = 0
        val shell = FakeShell(aliveSupplier = {
            checkCount++
            false
        })
        val a11y = FakeA11y()
        val device = ScriptedWorkflowDevice(shell, a11y)
        val notices = mutableListOf<Pair<String, NotifyPriority>>()
        val cfgStore = EncryptedConfigStore(File(tempFolder.root, "cfg_offline.json"), passCipher).apply {
            save(AppConfig(shareMode = ShareMode.SIGN_ONLY))
        }
        val delays = mutableListOf<Long>()
        val engine = DailyWorkflowEngine(
            device = device,
            a11yGuard = AccessibilityGuard(shell, a11y, cfgStore, "pkg/.Svc", delayFn = {}),
            unlockController = UnlockController(device, cfgStore, delayFn = {}),
            rulesRepository = RulesRepository({ defaultRulesJson() }, File(tempFolder.root, "rules_offline.json")),
            weChatShareExecutor = WeChatShareExecutor(
                device,
                object : OcrEngine { override suspend fun recognizePng(pngBytes: ByteArray) = emptyList<OcrLine>() },
                CalibrationStore(File(tempFolder.root, "cal_offline.json")),
                delayFn = {}
            ),
            configStore = cfgStore,
            dailyDoneStore = DailyDoneStore(File(tempFolder.root, "done_offline.json")),
            runArchiveStore = RunArchiveStore(File(tempFolder.root, "runs_offline")),
            notificationDispatcher = NotificationDispatcher(object : LocalNotificationSink {
                override fun post(title: String, body: String, priority: NotifyPriority) {
                    notices += title to priority
                }
            }),
            delayFn = { ms -> delays += ms },
            shizukuReadyTimeoutMs = 1_000L,
            shizukuPollIntervalMs = 250L
        )

        val rec = engine.run(WorkflowRunOptions(sendNotifications = true))
        assertEquals("failed", rec.status)
        assertTrue(rec.error.contains("Shizuku"))
        assertEquals("Initial check + 4 polls = 5 checks", 5, checkCount)
        assertEquals(4, delays.size)
        assertEquals(1, notices.size)
        assertEquals(NotifyPriority.HIGH_ALERT, notices.first().second)
    }
}

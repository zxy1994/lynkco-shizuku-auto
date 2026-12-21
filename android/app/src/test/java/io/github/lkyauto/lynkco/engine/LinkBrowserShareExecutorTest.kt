package io.github.lkyauto.lynkco.engine

import io.github.lkyauto.lynkco.rules.NodeBounds
import io.github.lkyauto.lynkco.rules.UiNode
import io.github.lkyauto.lynkco.shizuku.AccessibilityBackend
import io.github.lkyauto.lynkco.shizuku.PrivilegedShell
import io.github.lkyauto.lynkco.shizuku.ShellExecResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkBrowserShareExecutorTest {
    private class FakeShell : PrivilegedShell {
        val commands = mutableListOf<String>()

        override suspend fun exec(cmd: String, timeoutMs: Long): ShellExecResult {
            commands += cmd
            return ShellExecResult(0, "", "")
        }

        override suspend fun captureScreenPng(): ByteArray? = null
        override suspend fun getScreenSize(): Pair<Int, Int> = 1080 to 2400
        override fun isShizukuAliveAndAuthorized(): Boolean = true
    }

    private class FakeA11y : AccessibilityBackend {
        override val isConnected: Boolean = false
        override fun dumpRoots(): List<UiNode> = emptyList()
        override suspend fun dispatchTap(x: Int, y: Int): Boolean = true
        override suspend fun dispatchSwipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean = true
        override fun performBack(): Boolean = true
    }

    private open class FakeDevice(shell: FakeShell) : DeviceController(shell, FakeA11y()) {
        var snapshots: List<String> = emptyList()
        var roots: List<UiNode> = emptyList()
        var openedUrl: String? = null
        var returnedToPackage: String? = null
        var tapped: Pair<Int, Int>? = null
        var accessibilityClickAt: Pair<Int, Int>? = null
        var accessibilityClickSucceeds = true
        var browserOpenSucceeds = true
        var foregroundPackage = "com.lynkco.customer"

        override suspend fun dumpRoots(): List<UiNode> = roots
        override suspend fun tap(x: Int, y: Int) {
            tapped = x to y
        }

        override suspend fun getForegroundPackage(roots: List<UiNode>?): String = foregroundPackage

        override suspend fun performAccessibilityClick(x: Int, y: Int): Boolean {
            accessibilityClickAt = x to y
            if (accessibilityClickSucceeds) foregroundPackage = "com.android.browser"
            return accessibilityClickSucceeds
        }

        override suspend fun readClipboardSnapshot(): String = snapshots.firstOrNull().orEmpty()
        override suspend fun openUrlInBrowser(url: String) {
            openedUrl = url
            if (browserOpenSucceeds) foregroundPackage = "com.android.browser"
        }

        override suspend fun startApp(packageName: String) {
            returnedToPackage = packageName
        }
    }

    @Test
    fun extractsOnlyAllowedLynkCoHttpsUrls() {
        val expected = "https://h5.lynkco.com/app-h5/dist/web/pages/exploration/article/index.html?id=123&isShare=abc"
        assertEquals(expected, LinkBrowserShareExecutor.extractLynkCoShareUrl("text=\"$expected\""))
        assertEquals(expected, LinkBrowserShareExecutor.extractLynkCoShareUrl("mClip=($expected)"))
        assertEquals(
            expected,
            LinkBrowserShareExecutor.extractLynkCoShareUrl("https://example.com/a https://lynkco.com.evil.com/b $expected")
        )
        assertNull(LinkBrowserShareExecutor.extractLynkCoShareUrl("http://h5.lynkco.com/article"))
        assertNull(LinkBrowserShareExecutor.extractLynkCoShareUrl("https://lynkco.com.evil.com/article"))
        assertNull(LinkBrowserShareExecutor.extractLynkCoShareUrl("https://example.com/article"))
        assertTrue(LinkBrowserShareExecutor.isAllowedShareUrl("https://app.lynkco.cn/share/1"))
        assertFalse(LinkBrowserShareExecutor.isAllowedShareUrl("https://notlynkco.cn/share/1"))
    }

    @Test
    fun opensViaSystemClipboardPreviewWithoutShellClipboardAccess() = runTest {
        val device = FakeDevice(FakeShell()).apply {
            roots = listOf(
                UiNode(
                    packageName = "com.xiaomi.aicr",
                    children = listOf(
                        UiNode(
                            text = "在小米浏览器中打开",
                            packageName = "com.xiaomi.aicr",
                            bounds = NodeBounds(670, 2070, 1012, 2121)
                        )
                    )
                )
            )
        }
        val executor = LinkBrowserShareExecutor(device, delayFn = {}, pollAttempts = 1)

        val result = executor.execute(clipboardBaseline = "")

        assertTrue(result.ok)
        assertEquals(841 to 2095, device.accessibilityClickAt)
        assertNull(device.tapped)
        assertNull(device.openedUrl)
        assertEquals("com.lynkco.customer", device.returnedToPackage)
    }

    @Test
    fun opensFullUrlFromMiuiContentExtensionPreview() = runTest {
        val url = "https://app.lynkco.com/app-h5/dist/web/pages/exploration/article/index.html?id=2131284035333402624&isShare=abc&shareCode=def"
        val device = FakeDevice(FakeShell()).apply {
            roots = listOf(
                UiNode(
                    packageName = "com.miui.contentextension",
                    children = listOf(
                        UiNode(
                            text = url,
                            packageName = "com.miui.contentextension",
                            bounds = NodeBounds(727, 766, 1019, 810)
                        ),
                        UiNode(
                            text = "打开链接",
                            packageName = "com.miui.contentextension",
                            bounds = NodeBounds(727, 813, 847, 857)
                        )
                    )
                )
            )
        }
        val executor = LinkBrowserShareExecutor(device, delayFn = {}, pollAttempts = 1)

        val result = executor.execute(clipboardBaseline = "")

        assertTrue(result.ok)
        assertEquals(url, device.openedUrl)
        assertNull(device.accessibilityClickAt)
        assertNull(device.tapped)
        assertEquals("com.lynkco.customer", device.returnedToPackage)
    }

    @Test
    fun opensMiuiPreviewByClickWhenUrlIsNotExposed() = runTest {
        val device = FakeDevice(FakeShell()).apply {
            roots = listOf(
                UiNode(
                    packageName = "com.miui.contentextension",
                    children = listOf(
                        UiNode(
                            text = "打开链接",
                            packageName = "com.miui.contentextension",
                            bounds = NodeBounds(727, 813, 847, 857)
                        )
                    )
                )
            )
        }
        val executor = LinkBrowserShareExecutor(device, delayFn = {}, pollAttempts = 1)

        val result = executor.execute(clipboardBaseline = "")

        assertTrue(result.ok)
        assertEquals(787 to 835, device.accessibilityClickAt)
        assertNull(device.openedUrl)
    }

    @Test
    fun previewClickWithoutBrowserForegroundDoesNotReportSuccess() = runTest {
        val device = FakeDevice(FakeShell()).apply {
            accessibilityClickSucceeds = false
            roots = listOf(
                UiNode(
                    packageName = "com.xiaomi.aicr",
                    children = listOf(
                        UiNode(
                            text = "在小米浏览器中打开",
                            packageName = "com.xiaomi.aicr",
                            bounds = NodeBounds(670, 2070, 1012, 2121)
                        )
                    )
                )
            )
        }
        val executor = LinkBrowserShareExecutor(device, delayFn = {}, pollAttempts = 1)
        val dumps = mutableListOf<String>()

        val result = executor.execute("") { dumps += it }

        assertFalse(result.ok)
        assertNull(device.returnedToPackage)
        assertEquals(listOf("link_browser_clipboard_failed"), dumps)
    }

    @Test
    fun opensFreshCopiedUrlAndReturnsToLynkCo() = runTest {
        val device = FakeDevice(FakeShell()).apply {
            snapshots = listOf("mClip=text=https://h5.lynkco.com/share/42?x=1&y=2")
        }
        val executor = LinkBrowserShareExecutor(device, delayFn = {}, pollAttempts = 3)

        val result = executor.execute(clipboardBaseline = "old clipboard")

        assertTrue(result.ok)
        assertEquals("https://h5.lynkco.com/share/42?x=1&y=2", device.openedUrl)
        assertEquals("com.lynkco.customer", device.returnedToPackage)
    }

    @Test
    fun unchangedOldClipboardIsNotReused() = runTest {
        val oldSnapshot = "mClip=text=https://h5.lynkco.com/share/old"
        val device = FakeDevice(FakeShell()).apply { snapshots = listOf(oldSnapshot) }
        val executor = LinkBrowserShareExecutor(device, delayFn = {}, pollAttempts = 2)
        val dumps = mutableListOf<String>()

        val result = executor.execute(oldSnapshot) { dumps += it }

        assertFalse(result.ok)
        assertNull(device.openedUrl)
        assertEquals(listOf("link_browser_clipboard_failed"), dumps)
    }

    @Test
    fun browserOpenFailureIsReportedWithoutMarkingSuccess() = runTest {
        val device = object : FakeDevice(FakeShell()) {
            override suspend fun openUrlInBrowser(url: String) {
                throw IllegalStateException("no browser")
            }
        }.apply {
            snapshots = listOf("https://h5.lynkco.com/share/42")
        }
        val executor = LinkBrowserShareExecutor(device, delayFn = {}, pollAttempts = 1)
        val dumps = mutableListOf<String>()

        val result = executor.execute("") { dumps += it }

        assertFalse(result.ok)
        assertEquals(listOf("link_browser_open_failed"), dumps)
        assertTrue(result.detail.contains("no browser"))
    }

    @Test
    fun browserIntentQuotesEntireUrlForShell() = runTest {
        val shell = FakeShell()
        val device = DeviceController(shell, FakeA11y())
        val url = "https://h5.lynkco.com/share/42?x=1&y=2"

        device.openUrlInBrowser(url)

        assertEquals(
            listOf("am start -a android.intent.action.VIEW -d '$url'"),
            shell.commands
        )
    }
}

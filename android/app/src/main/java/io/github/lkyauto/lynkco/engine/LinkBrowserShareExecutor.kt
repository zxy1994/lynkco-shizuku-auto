package io.github.lkyauto.lynkco.engine

import io.github.lkyauto.lynkco.rules.SelectorEngine
import io.github.lkyauto.lynkco.rules.SelectorRule
import java.net.URI

/** Result of opening a freshly copied Lynk & Co share URL in the system browser. */
data class LinkBrowserShareOutcome(
    val ok: Boolean,
    val detail: String
)

class LinkBrowserShareExecutor(
    private val device: DeviceController,
    private val delayFn: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    private val pollAttempts: Int = 10,
    private val pollIntervalMs: Long = 300L,
    private val pageLoadWaitMs: Long = 4_000L,
    private val openLinkRules: List<SelectorRule> = DEFAULT_OPEN_LINK_RULES
) {
    suspend fun captureClipboardBaseline(): String =
        runCatching { device.readClipboardSnapshot() }.getOrDefault("")

    suspend fun execute(
        clipboardBaseline: String,
        onStepFailureDump: suspend (String) -> Unit = {}
    ): LinkBrowserShareOutcome {
        if (tryOpenViaSystemPreview()) {
            delayFn(pageLoadWaitMs)
            device.startApp(LYNKCO_PACKAGE)
            return LinkBrowserShareOutcome(
                ok = true,
                detail = "已点击系统链接预览打开领克分享网页，等待页面加载后返回"
            )
        }

        val baselineUrl = extractLynkCoShareUrl(clipboardBaseline)
        var copiedUrl: String? = null

        for (attempt in 0 until pollAttempts.coerceAtLeast(1)) {
            val snapshot = runCatching { device.readClipboardSnapshot() }.getOrNull()
            if (snapshot != null) {
                val candidate = extractLynkCoShareUrl(snapshot)
                if (candidate != null &&
                    (snapshot != clipboardBaseline || candidate != baselineUrl)
                ) {
                    copiedUrl = candidate
                    break
                }
            }
            if (attempt < pollAttempts - 1) delayFn(pollIntervalMs)
        }

        val url = copiedUrl ?: run {
            onStepFailureDump("link_browser_clipboard_failed")
            return LinkBrowserShareOutcome(
                ok = false,
                detail = "未找到系统链接预览，且未能读取本次复制的领克分享链接，已安全中止"
            )
        }

        try {
            device.openUrlInBrowser(url)
        } catch (e: Exception) {
            onStepFailureDump("link_browser_open_failed")
            return LinkBrowserShareOutcome(
                ok = false,
                detail = "领克分享链接已复制，但系统浏览器打开失败：${e.message ?: e::class.simpleName}"
            )
        }

        delayFn(pageLoadWaitMs)
        device.startApp(LYNKCO_PACKAGE)
        return LinkBrowserShareOutcome(
            ok = true,
            detail = "已复制领克分享链接并用系统浏览器打开（${URI(url).host}），等待页面加载后返回"
        )
    }

    private suspend fun tryOpenViaSystemPreview(): Boolean {
        for (attempt in 0 until 3) {
            val roots = runCatching { device.dumpRoots() }.getOrDefault(emptyList())
            val hit = openLinkRules.asSequence()
                .mapNotNull { SelectorEngine.matchRule(roots, it) }
                .firstOrNull { it.node.packageName != LYNKCO_PACKAGE }
            if (hit != null) {
                device.tap(hit.node.bounds.centerX, hit.node.bounds.centerY)
                delayFn(800L)
                return true
            }
            if (attempt < 2) delayFn(pollIntervalMs)
        }
        return false
    }

    companion object {
        const val LYNKCO_PACKAGE = "com.lynkco.customer"
        private val DEFAULT_OPEN_LINK_RULES = listOf(
            SelectorRule(name = "open_in_any_browser", textRegex = "^在.+浏览器中打开$"),
            SelectorRule(name = "open_link_systemui", text = "打开链接", requiredPackage = "com.android.systemui"),
            SelectorRule(name = "open_link_xiaomi", text = "打开链接", requiredPackage = "com.xiaomi.aicr")
        )
        private val URL_REGEX = Regex("""https://[^\s"'<>\\]+""")
        private val ALLOWED_DOMAINS = listOf("lynkco.com", "lynkco.cn")
        private val TRAILING_PUNCTUATION = charArrayOf(
            '.', ',', ';', ')', ']', '}', '。', '，', '；', '、'
        )

        fun extractLynkCoShareUrl(raw: String): String? =
            URL_REGEX.findAll(raw)
                .map { it.value.trimEnd(*TRAILING_PUNCTUATION) }
                .firstOrNull { isAllowedShareUrl(it) }

        internal fun isAllowedShareUrl(raw: String): Boolean {
            if (raw.isBlank() || raw.any { it.isWhitespace() || it.isISOControl() }) return false
            val uri = runCatching { URI(raw) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase() ?: return false
            return ALLOWED_DOMAINS.any { domain -> host == domain || host.endsWith(".$domain") }
        }
    }
}

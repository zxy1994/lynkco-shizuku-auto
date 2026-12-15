package io.github.lkyauto.lynkco

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DefaultRulesAssetTest {
    @Test
    fun bundledDefaultRulesContainNoPersonalSerialOrWeChatRatios() {
        val text = File("src/main/assets/rules_default.json").readText(Charsets.UTF_8)
        assertFalse(Regex("\\b(?=[A-Z0-9]*\\d)(?=[A-Z0-9]*[A-Z])[A-Z0-9]{14}\\b").containsMatchIn(text))
        assertFalse(text.contains("Pixel 9 Pro XL"))
        assertFalse(text.contains("com.tencent.mm"))
        assertFalse(text.contains("ratio_tap"))
        assertTrue(text.contains("\"app_package\": \"com.lynkco.customer\""))
        assertTrue(text.contains("\"tap_share_wechat_friend\""))
        assertTrue(text.contains("\"tap_copy_share_link_text\""))
        assertTrue(text.contains("\"tap_copy_share_link_description\""))
    }
}

package io.github.lkyauto.lynkco.state

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.util.Base64
import java.util.zip.ZipFile

class StateAndSecurityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fakeCipher = object : SecretCipher {
        override fun encrypt(plain: String): String {
            val xored = plain.toByteArray(Charsets.UTF_8).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            return Base64.getEncoder().encodeToString(xored)
        }

        override fun decrypt(cipherText: String): String {
            val raw = Base64.getDecoder().decode(cipherText)
            val restored = raw.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            return String(restored, Charsets.UTF_8)
        }
    }

    @Before
    fun setUp() {
        SecretMasker.clear()
    }

    @After
    fun tearDown() {
        SecretMasker.clear()
    }

    @Test
    fun encryptedConfigRoundTripHidesPlaintextSecretsOnDisk() {
        val cfgFile = File(tempFolder.root, "config.json")
        val store = EncryptedConfigStore(cfgFile, fakeCipher)
        val original = AppConfig(
            onboardingCompleted = true,
            unlockMode = UnlockMode.PIN,
            unlockPin = "849201",
            barkKey = "BarkSecretKeyXYZ99",
            feishuWebhook = "https://open.feishu.cn/open-apis/bot/v2/hook/secret-feishu-123",
            dingtalkWebhook = "https://oapi.dingtalk.com/robot/send?access_token=dingsecret888",
            wecomWebhook = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=wecomsecret777",
            shareMode = ShareMode.LINK_BROWSER,
            scheduleTimes = listOf("06:30")
        )

        store.save(original)
        val rawOnDisk = cfgFile.readText(Charsets.UTF_8)
        assertFalse("PIN leaked on disk", rawOnDisk.contains("849201"))
        assertFalse("Bark key leaked on disk", rawOnDisk.contains("BarkSecretKeyXYZ99"))
        assertFalse("Feishu webhook leaked on disk", rawOnDisk.contains("secret-feishu-123"))
        assertFalse("DingTalk token leaked on disk", rawOnDisk.contains("dingsecret888"))
        assertFalse("WeCom key leaked on disk", rawOnDisk.contains("wecomsecret777"))

        val reloaded = store.load()
        assertEquals(original, reloaded)
        assertEquals("pin=*** bark=***", SecretMasker.redact("pin=849201 bark=BarkSecretKeyXYZ99"))
    }

    @Test
    fun corruptedConfigAndDailyDoneFilesRecoverSafely() {
        val cfgFile = File(tempFolder.root, "broken_config.json")
        cfgFile.writeText("""{ "scheduleHour": 6, "unlockMode": """, Charsets.UTF_8)
        val cfgStore = EncryptedConfigStore(cfgFile, fakeCipher)
        val defaults = cfgStore.load()
        assertEquals(UnlockMode.ABORT, defaults.unlockMode)
        assertEquals(ShareMode.SMART_OCR_FIRST, defaults.shareMode)

        val doneFile = File(tempFolder.root, "broken_done.json")
        doneFile.writeText("""{ "date": "2026-""", Charsets.UTF_8)
        val doneStore = DailyDoneStore(doneFile)
        val check = doneStore.isDoneToday(LocalDate.of(2026, 12, 13), requireShare = true)
        assertFalse(check.done)
    }

    @Test
    fun dailyDoneRespectsSignOnlyVsFullShareMode() {
        val doneFile = File(tempFolder.root, "daily_done.json")
        val doneStore = DailyDoneStore(doneFile)
        val today = LocalDate.of(2026, 12, 13)

        doneStore.recordSuccess(today, "run_sign_only", signStatus = "signed", shareStatus = "skipped")
        assertTrue(doneStore.isDoneToday(today, requireShare = false).done)
        assertFalse(doneStore.isDoneToday(today, requireShare = true).done)

        doneStore.recordSuccess(today, "run_full", signStatus = "already_signed", shareStatus = "shared")
        assertTrue(doneStore.isDoneToday(today, requireShare = true).done)
        assertFalse(doneStore.isDoneToday(today.plusDays(1), requireShare = false).done)
    }

    @Test
    fun shareOnlyDoneMergesWithoutRequiringOrOverwritingSignState() {
        val doneStore = DailyDoneStore(File(tempFolder.root, "share_only_done.json"))
        val today = LocalDate.of(2026, 12, 13)

        doneStore.recordShareSuccess(today, "share_run")
        assertTrue(doneStore.isShareDoneToday(today))
        assertFalse(doneStore.isDoneToday(today, requireShare = false).done)
        assertFalse(doneStore.isDoneToday(today, requireShare = true).done)

        doneStore.recordSuccess(today, "sign_run", signStatus = "signed", shareStatus = "skipped")
        val merged = doneStore.isDoneToday(today, requireShare = true)
        assertEquals("signed", merged.signStatus)
        assertEquals("shared", merged.shareStatus)
        assertTrue(merged.done)
    }

    @Test
    fun scheduleTimesMigrateLegacyConfigAndSyncLegacyFieldsOnSave() {
        val legacyFile = File(tempFolder.root, "legacy_schedule.json")
        legacyFile.writeText("""{"scheduleHour":7,"scheduleMinute":45}""", Charsets.UTF_8)
        val legacyStore = EncryptedConfigStore(legacyFile, fakeCipher)
        assertEquals(listOf("07:45"), legacyStore.load().scheduleTimes)

        val store = EncryptedConfigStore(File(tempFolder.root, "multi_schedule.json"), fakeCipher)
        store.save(AppConfig(scheduleTimes = listOf("18:30", "06:30")))
        val loaded = store.load()
        assertEquals(listOf("06:30", "18:30"), loaded.scheduleTimes)
        assertEquals(6, loaded.scheduleHour)
        assertEquals(30, loaded.scheduleMinute)
    }

    @Test
    fun diagnosticZipRedactsAllRegisteredSecretsAndPrunesOldRuns() {
        SecretMasker.register("849201")
        SecretMasker.register("BarkSecretKeyXYZ99")
        SecretMasker.register("https://oapi.dingtalk.com/robot/send?access_token=dingsecret888")

        val runsRoot = File(tempFolder.root, "runs")
        val archive = RunArchiveStore(runsRoot, maxRuns = 20, maxDays = 14)

        // Create 23 runs so retention prunes back to 20
        val baseTime = 1_700_000_000_000L
        for (i in 1..23) {
            val id = "run_%02d".format(i)
            val dir = archive.createRunDir(id)
            val record = RunRecord(
                runId = id,
                startedAtIso = "2026-12-13T06:%02d:00+08:00".format(i),
                status = "success",
                stateHistory = listOf("INIT", "DAILY_SIGN"),
                signStatus = "signed",
                signDetail = "ok",
                shareStatus = "shared",
                shareDetail = "ok",
                popupsDismissed = 1,
                coPoints = "1200",
                energy = "80",
                error = if (i == 23) "Failed notify https://api.day.app/BarkSecretKeyXYZ99/err pin=849201" else "",
                logLines = listOf("used pin 849201 and dingtalk https://oapi.dingtalk.com/robot/send?access_token=dingsecret888"),
                screenshotFiles = emptyList(),
                xmlFiles = listOf("dump.xml")
            )
            File(dir, "dump.xml").writeText("<node text=\"secret=BarkSecretKeyXYZ99\" />", Charsets.UTF_8)
            archive.saveRecord(record)
            dir.setLastModified(baseTime + i * 60_000L)
        }

        archive.pruneOldRuns(nowMillis = baseTime + 25 * 60_000L)
        val remaining = archive.listRecent()
        assertEquals(20, remaining.size)
        assertEquals("run_23", remaining.first().runId)

        val outZip = File(tempFolder.root, "diag.zip")
        archive.exportDiagnosticZip("run_23", outZip)
        assertTrue(outZip.exists())

        ZipFile(outZip).use { zip ->
            val texts = zip.entries().toList().map { entry ->
                zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).readText()
            }.joinToString("\n")
            assertFalse("PIN leaked in zip", texts.contains("849201"))
            assertFalse("Bark key leaked in zip", texts.contains("BarkSecretKeyXYZ99"))
            assertFalse("DingTalk secret leaked in zip", texts.contains("dingsecret888"))
            assertTrue("Expected redaction placeholder", texts.contains("***"))
        }
    }

    @Test
    fun savingUpdatedConfigRefreshesSecretsWithoutPollutingHttpPrefixes() {
        val cfgFile = File(tempFolder.root, "refresh_cfg.json")
        val store = EncryptedConfigStore(cfgFile, fakeCipher)
        SecretMasker.register("https://")
        SecretMasker.register("oldPin9999")
        store.save(
            AppConfig(
                unlockPin = "778899",
                feishuWebhook = "https://open.feishu.cn/open-apis/bot/v2/hook/new-secret-abc"
            )
        )
        val redacted = SecretMasker.redact("check https://example.com pin=778899 old=oldPin9999")
        assertTrue("Must not over-redact unrelated https:// URLs: $redacted", redacted.contains("https://example.com"))
        assertTrue("Current PIN must be redacted: $redacted", redacted.contains("pin=***"))
        assertTrue("Stale old secret should be cleared on refresh: $redacted", redacted.contains("old=oldPin9999"))
    }
}

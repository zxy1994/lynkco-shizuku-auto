package io.github.lkyauto.lynkco.state

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate

@Serializable
private data class DailyDonePayload(
    val date: String = "",
    val runId: String = "",
    val signStatus: String = "",
    val shareStatus: String = ""
)

data class DailyDoneCheck(
    val done: Boolean,
    val date: String,
    val runId: String = "",
    val signStatus: String = "",
    val shareStatus: String = ""
)

class DailyDoneStore(
    private val file: File
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Synchronized
    fun isDoneToday(today: LocalDate, requireShare: Boolean): DailyDoneCheck {
        val todayStr = today.toString()
        val payload = readPayload(today) ?: return DailyDoneCheck(done = false, date = todayStr)
        val signOk = payload.signStatus == "signed" || payload.signStatus == "already_signed"
        val shareOk = !requireShare || payload.shareStatus == "shared"
        return DailyDoneCheck(
            done = signOk && shareOk,
            date = todayStr,
            runId = payload.runId,
            signStatus = payload.signStatus,
            shareStatus = payload.shareStatus
        )
    }

    @Synchronized
    fun isShareDoneToday(today: LocalDate): Boolean =
        readPayload(today)?.shareStatus == "shared"

    @Synchronized
    fun recordShareSuccess(today: LocalDate, runId: String) {
        recordSuccess(today, runId, signStatus = "skipped", shareStatus = "shared")
    }

    @Synchronized
    fun recordSuccess(
        today: LocalDate,
        runId: String,
        signStatus: String,
        shareStatus: String
    ) {
        val existing = readPayload(today)
        val mergedSignStatus = if (signStatus == "skipped" && existing != null) {
            existing.signStatus
        } else {
            signStatus
        }
        val mergedShareStatus = if (shareStatus == "skipped" && existing?.shareStatus == "shared") {
            "shared"
        } else {
            shareStatus
        }
        val payload = DailyDonePayload(
            date = today.toString(),
            runId = runId,
            signStatus = mergedSignStatus,
            shareStatus = mergedShareStatus
        )
        EncryptedConfigStore.atomicWriteText(file, json.encodeToString(payload))
    }

    @Synchronized
    fun clearToday() {
        if (file.exists()) {
            file.delete()
        }
    }

    private fun readPayload(today: LocalDate): DailyDonePayload? {
        if (!file.exists() || file.length() == 0L) return null
        val payload = runCatching {
            json.decodeFromString<DailyDonePayload>(file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return null
        return payload.takeIf { it.date == today.toString() }
    }
}

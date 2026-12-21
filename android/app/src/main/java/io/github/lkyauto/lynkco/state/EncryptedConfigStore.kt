package io.github.lkyauto.lynkco.state

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class EncryptedConfigStore(
    private val file: File,
    private val cipher: SecretCipher
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Synchronized
    fun load(): AppConfig {
        if (!file.exists() || file.length() == 0L) {
            return AppConfig()
        }
        val stored = runCatching {
            json.decodeFromString<AppConfig>(file.readText(Charsets.UTF_8))
        }.getOrElse {
            return AppConfig()
        }
        val decrypted = stored.copy(
            unlockPin = decryptField(stored.unlockPin),
            barkKey = decryptField(stored.barkKey),
            feishuWebhook = decryptField(stored.feishuWebhook),
            dingtalkWebhook = decryptField(stored.dingtalkWebhook),
            wecomWebhook = decryptField(stored.wecomWebhook),
            scheduleTimes = ScheduleTimes.normalize(
                stored.scheduleTimes,
                stored.scheduleHour,
                stored.scheduleMinute
            )
        )
        registerSecrets(decrypted)
        return decrypted
    }

    @Synchronized
    fun save(config: AppConfig) {
        val normalizedTimes = ScheduleTimes.normalize(
            config.scheduleTimes,
            config.scheduleHour,
            config.scheduleMinute
        )
        val firstTime = ScheduleTimes.hourMinute(normalizedTimes.first())
        val synced = config.copy(
            scheduleTimes = normalizedTimes,
            scheduleHour = firstTime.first,
            scheduleMinute = firstTime.second
        )
        registerSecrets(synced)
        val encrypted = synced.copy(
            unlockPin = encryptField(synced.unlockPin),
            barkKey = encryptField(synced.barkKey),
            feishuWebhook = encryptField(synced.feishuWebhook),
            dingtalkWebhook = encryptField(synced.dingtalkWebhook),
            wecomWebhook = encryptField(synced.wecomWebhook)
        )
        val encoded = json.encodeToString(encrypted)
        atomicWriteText(file, encoded)
    }

    @Synchronized
    fun update(transform: (AppConfig) -> AppConfig): AppConfig {
        val next = transform(load())
        save(next)
        return next
    }

    private fun registerSecrets(config: AppConfig) {
        SecretMasker.replaceAll(
            listOf(
                config.unlockPin,
                config.barkKey,
                config.feishuWebhook,
                config.dingtalkWebhook,
                config.wecomWebhook
            )
        )
    }

    private fun encryptField(plain: String): String {
        if (plain.isEmpty()) return ""
        return ENC_PREFIX + cipher.encrypt(plain)
    }

    private fun decryptField(stored: String): String {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith(ENC_PREFIX)) return stored
        return runCatching {
            cipher.decrypt(stored.removePrefix(ENC_PREFIX))
        }.getOrDefault("")
    }

    companion object {
        private const val ENC_PREFIX = "enc:v1:"

        internal fun atomicWriteText(target: File, content: String) {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (target.exists()) {
                target.delete()
            }
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}

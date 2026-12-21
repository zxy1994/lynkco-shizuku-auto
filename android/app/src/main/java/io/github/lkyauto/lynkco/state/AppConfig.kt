package io.github.lkyauto.lynkco.state

import kotlinx.serialization.Serializable

@Serializable
enum class UnlockMode {
    ABORT,
    SWIPE,
    PIN
}

@Serializable
enum class BouncerTrigger {
    SWIPE_UP,
    KEYCODE_ENTER
}

@Serializable
enum class ShareMode {
    SMART_OCR_FIRST,
    OCR_ONLY,
    CALIBRATED_ONLY,
    LINK_BROWSER,
    SIGN_ONLY
}

@Serializable
enum class BarkMethod {
    GET,
    POST
}

@Serializable
data class AppConfig(
    val onboardingCompleted: Boolean = false,
    val scheduleEnabled: Boolean = true,
    val scheduleHour: Int = 6,
    val scheduleMinute: Int = 30,
    val scheduleTimes: List<String> = emptyList(),
    val keepAliveEnabled: Boolean = false,
    val retryOnceOnTransientError: Boolean = true,
    val retryDelayMinutes: Int = 30,
    val unlockMode: UnlockMode = UnlockMode.ABORT,
    val unlockPin: String = "",
    val bouncerTrigger: BouncerTrigger = BouncerTrigger.SWIPE_UP,
    val pressEnterAfterPin: Boolean = true,
    val lockAfterRun: Boolean = true,
    val pinCircuitBreakerTripped: Boolean = false,
    val pinCircuitBreakerReason: String = "",
    val shareMode: ShareMode = ShareMode.SMART_OCR_FIRST,
    val wechatTargetChat: String = "文件传输助手",
    val allowStep1CalibratedFallback: Boolean = false,
    val stepTimeoutSec: Int = 15,
    val maxPopupDismiss: Int = 5,
    val maxFallbackRetries: Int = 2,
    val notifyOnSkip: Boolean = false,
    val barkKey: String = "",
    val barkGroup: String = "lynkco",
    val barkTtl: Int = 600,
    val barkMethod: BarkMethod = BarkMethod.GET,
    val barkIcon: String = "",
    val feishuWebhook: String = "",
    val dingtalkWebhook: String = "",
    val wecomWebhook: String = "",
    val pendingA11yCleanup: Boolean = false,
    val a11yWasEnabledBeforeRun: Boolean = false
) {
    fun effectiveScheduleTimes(): List<String> =
        ScheduleTimes.normalize(scheduleTimes, scheduleHour, scheduleMinute)
}

package io.github.lkyauto.lynkco.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import io.github.lkyauto.lynkco.state.AppConfig
import io.github.lkyauto.lynkco.state.ScheduleTimes
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class DailyAlarmScheduler(
    private val context: Context
) {
    private val alarmManager: AlarmManager?
        get() = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    private val registry = context.getSharedPreferences(REGISTRY_PREFS, Context.MODE_PRIVATE)

    fun canScheduleExactAlarms(): Boolean {
        val am = alarmManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.canScheduleExactAlarms()
        } else {
            true
        }
    }

    fun scheduleNextDaily(config: AppConfig, nowMillis: Long = System.currentTimeMillis()): Long? {
        if (!config.scheduleEnabled) {
            cancelAll()
            return null
        }
        val am = alarmManager ?: return null
        cancelRegisteredDaily()

        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMillis), ZoneId.systemDefault())
        val times = config.effectiveScheduleTimes()
        val triggers = times.map { time ->
            val (hour, minute) = ScheduleTimes.hourMinute(time)
            val triggerAt = computeNextTriggerMillis(hour, minute, nowZdt)
            val requestCode = REQ_DAILY_BASE + hour * 60 + minute
            setExactAlarmClock(am, triggerAt, createPendingIntent(requestCode, isRetry = false))
            triggerAt
        }
        registry.edit().putStringSet(KEY_REGISTERED_TIMES, times.toSet()).apply()
        return triggers.minOrNull()
    }

    fun scheduleTransientRetry(config: AppConfig, nowMillis: Long = System.currentTimeMillis()): Long {
        val am = alarmManager ?: return nowMillis
        val delayMs = config.retryDelayMinutes.coerceIn(5, 180) * 60_000L
        val triggerAt = nowMillis + delayMs
        val pi = createPendingIntent(REQ_RETRY, isRetry = true)
        setExactAlarmClock(am, triggerAt, pi)
        return triggerAt
    }

    fun cancelAll() {
        cancelRegisteredDaily()
        val am = alarmManager ?: return
        am.cancel(createPendingIntent(REQ_RETRY, isRetry = true))
    }

    private fun cancelRegisteredDaily() {
        val am = alarmManager
        val registered = registry.getStringSet(KEY_REGISTERED_TIMES, emptySet()).orEmpty()
        if (am != null) {
            for (time in registered) {
                val (hour, minute) = ScheduleTimes.hourMinute(time)
                am.cancel(createPendingIntent(REQ_DAILY_BASE + hour * 60 + minute, isRetry = false))
            }
            // Cancel the single daily alarm used by versions before multiple schedule times.
            am.cancel(createPendingIntent(LEGACY_REQ_DAILY, isRetry = false))
        }
        registry.edit().remove(KEY_REGISTERED_TIMES).apply()
    }

    private fun setExactAlarmClock(am: AlarmManager, triggerAtMillis: Long, operation: PendingIntent) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val showIntent = launchIntent?.let {
            PendingIntent.getActivity(
                context,
                REQ_SHOW,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        runCatching {
            val info = AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent)
            am.setAlarmClock(info, operation)
        }.onFailure {
            runCatching {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, operation)
            }
        }
    }

    private fun createPendingIntent(requestCode: Int, isRetry: Boolean): PendingIntent {
        val intent = Intent(context, DailyAlarmReceiver::class.java).apply {
            action = ACTION_DAILY_ALARM
            putExtra(EXTRA_IS_RETRY, isRetry)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val ACTION_DAILY_ALARM = "io.github.lkyauto.lynkco.action.DAILY_ALARM"
        const val EXTRA_IS_RETRY = "extra_is_retry"
        private const val REGISTRY_PREFS = "daily_alarm_registry"
        private const val KEY_REGISTERED_TIMES = "registered_times"
        private const val REQ_DAILY_BASE = 10_000
        private const val LEGACY_REQ_DAILY = 7001
        private const val REQ_RETRY = 7002
        private const val REQ_SHOW = 7003

        fun computeNextTriggerMillis(hour: Int, minute: Int, now: ZonedDateTime): Long {
            val safeHour = hour.coerceIn(0, 23)
            val safeMinute = minute.coerceIn(0, 59)
            var candidate = now
                .withHour(safeHour)
                .withMinute(safeMinute)
                .withSecond(0)
                .withNano(0)
            if (!candidate.isAfter(now)) {
                candidate = candidate.plusDays(1)
            }
            return candidate.toInstant().toEpochMilli()
        }

        fun computeNextTrigger(config: AppConfig, now: ZonedDateTime): Long? =
            config.effectiveScheduleTimes()
                .map { time ->
                    val (hour, minute) = ScheduleTimes.hourMinute(time)
                    computeNextTriggerMillis(hour, minute, now)
                }
                .minOrNull()
    }
}

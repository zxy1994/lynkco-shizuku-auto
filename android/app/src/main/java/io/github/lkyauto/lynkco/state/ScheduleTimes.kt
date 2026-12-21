package io.github.lkyauto.lynkco.state

/** Parsing and normalization helpers for multiple daily schedule times (HH:mm). */
object ScheduleTimes {
    const val MAX_TIMES = 6
    private val TIME_REGEX = Regex("^([01]?\\d|2[0-3]):([0-5]\\d)$")

    fun format(hour: Int, minute: Int): String =
        "%02d:%02d".format(hour.coerceIn(0, 23), minute.coerceIn(0, 59))

    private fun canonical(time: String): String? {
        val match = TIME_REGEX.matchEntire(time.trim()) ?: return null
        return format(match.groupValues[1].toInt(), match.groupValues[2].toInt())
    }

    fun isValid(time: String): Boolean = canonical(time) != null

    fun hourMinute(time: String): Pair<Int, Int> {
        val parts = time.trim().split(':')
        return parts[0].toInt() to parts[1].toInt()
    }

    fun normalize(times: List<String>, fallbackHour: Int, fallbackMinute: Int): List<String> {
        val cleaned = times.mapNotNull(::canonical).distinct().sorted()
        return when {
            cleaned.isEmpty() -> listOf(format(fallbackHour, fallbackMinute))
            else -> cleaned.take(MAX_TIMES)
        }
    }

    fun parseInput(raw: String): List<String> {
        val parts = raw.split(',', '，', ';', '；', ' ', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        require(parts.isNotEmpty()) { "请至少输入一个每日时间" }
        require(parts.size <= MAX_TIMES) { "最多支持 $MAX_TIMES 个每日时间" }
        val invalid = parts.filterNot { isValid(it) }
        require(invalid.isEmpty()) {
            "时间格式无效：${invalid.joinToString(",")}，请使用 HH:mm（如 06:30）"
        }
        return parts.mapNotNull(::canonical).distinct().sorted()
    }
}

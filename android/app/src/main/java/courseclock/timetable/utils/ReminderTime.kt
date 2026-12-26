package courseclock.timetable.utils

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** 提醒与课表共用的本地时间计算，跨天按日历推进以适应夏令时。 */
internal object ReminderTime {
    private const val NEXT_DAY_HOUR = 0
    private const val NEXT_DAY_MINUTE = 5

    fun reminderFreeze(time: String, dayStart: Long, beforeMinutes: Int): Long? {
        val minutes = minutesOfDay(time) ?: return null
        return Calendar.getInstance().apply {
            timeInMillis = dayStart
            set(Calendar.HOUR_OF_DAY, minutes / 60)
            set(Calendar.MINUTE, minutes % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.MINUTE, -beforeMinutes)
        }.timeInMillis
    }

    fun nextTriggerMillisAt(now: Long, hour: Int = NEXT_DAY_HOUR, minute: Int = NEXT_DAY_MINUTE): Long {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = now
        calendar.set(Calendar.HOUR_OF_DAY, hour)
        calendar.set(Calendar.MINUTE, minute)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        if (calendar.timeInMillis <= now) {
            calendar.add(Calendar.DAY_OF_YEAR, 1)
        }
        return calendar.timeInMillis
    }

    fun minutesOfDay(startTime: String): Int? {
        val parts = startTime.split(":")
        if (parts.size < 2) {
            return null
        }
        val hour = parts[0].trim().toIntOrNull() ?: return null
        val minute = parts[1].trim().toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) {
            return null
        }
        return hour * 60 + minute
    }

    fun clockOf(minutes: Int): String =
            String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60)

    fun shouldSchedule(time: String, now: Long, beforeMinutes: Int): Boolean =
            reminderFreeze(time, startOfDayMillis(now), beforeMinutes)?.let { it > now } ?: false

    fun reminderMillisFor(times: List<String>, now: Long, beforeMinutes: Int): List<Long> {
        val dayStart = startOfDayMillis(now)
        return times.mapNotNull { reminderFreeze(it, dayStart, beforeMinutes) }
                .filter { it > now }
                .sorted()
    }

    fun startOfDayMillis(now: Long): Long = startOfDayAfter(now, 0)

    fun startOfDayAfter(basisMillis: Long, days: Int): Long {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = basisMillis
        calendar.add(Calendar.DAY_OF_YEAR, days)
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    fun weekdayOf(millis: Long): Int = CourseUtils.getWeekdayIntAt(millis)

    fun format(millis: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return format.format(millis)
    }
}

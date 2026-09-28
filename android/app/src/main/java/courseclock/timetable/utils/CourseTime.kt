package courseclock.timetable.utils

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/** 课程领域时间与闹钟使用同一时间源，进程保活、性能计时仍使用系统单调时钟。 */
abstract class CourseTime {
    abstract fun nowMillis(): Long
    open val simulated: Boolean = false
    open val controlsAvailable: Boolean = false
    open val revision: Long = 0L
    open fun initialize(context: Context) = Unit
    open fun openControls(context: Context) = Unit

    open fun timeoutUntil(target: Long): Long = (target - nowMillis()).coerceAtLeast(1)

    open fun schedule(manager: AlarmManager, target: Long, pending: PendingIntent, idle: Boolean = true) {
        // SCHEDULE_EXACT_ALARM 在 targetSdk 31+ 不再默认授予：拿不到时降级为 setAlarmClock——
        // 它同属精确类（window=0，Doze 下也按时响，且无需该权限），保住「提醒必须准时」的契约。
        // 不能用非精确的 set()/setAndAllowWhileIdle（HyperOS 的 power_pending 会推后 3 天，
        // 提醒等于不响），也不能放任 SecurityException 把后台 reschedule 崩掉——那会带走全部提醒。
        if (Build.VERSION.SDK_INT >= 31 && !manager.canScheduleExactAlarms()) {
            manager.setAlarmClock(AlarmManager.AlarmClockInfo(target, null), pending)
            return
        }
        if (idle && Build.VERSION.SDK_INT >= 23) {
            manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, target, pending)
        } else manager.setExact(if (idle) AlarmManager.RTC_WAKEUP else AlarmManager.RTC, target, pending)
    }

    open fun cancel(manager: AlarmManager, pending: PendingIntent) = manager.cancel(pending)

    fun stamp(intent: Intent): Intent = intent.putExtra(EXTRA_REVISION, revision)

    fun accepts(intent: Intent): Boolean = !intent.hasExtra(EXTRA_REVISION) ||
            intent.getLongExtra(EXTRA_REVISION, 0) == revision

    companion object {
        private const val EXTRA_REVISION = "course_clock_revision"
    }
}

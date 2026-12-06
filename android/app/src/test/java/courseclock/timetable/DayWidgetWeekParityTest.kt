package courseclock.timetable

import courseclock.timetable.today_appwidget.TodayColorfulService
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 日视图小组件的单双周口径。
 *
 * `CourseBean.inWeek` 的约定：type=1（单周课）只在奇数周出现，type=2（双周课）只在
 * 偶数周出现。日视图按 `parityTypeOf(week)` 把这个口径翻成 SQL 的 `:type` 参数，
 * 曾经写成 `1 + week % 2`（奇数周给 2、偶数周给 1，恰好反了），于是奇数周的日视图
 * 列出双周课、丢掉单周课，与主课表、课程提醒各执一词 —— 本测试把这个口径钉死。
 */
class DayWidgetWeekParityTest {

    @Test
    fun `odd weeks show odd-week courses`() {
        for (week in listOf(1, 3, 5, 7, 19, 29)) {
            assertEquals("第 $week 周是单周，应取 type=1", 1, TodayColorfulService.parityTypeOf(week))
        }
    }

    @Test
    fun `even weeks show even-week courses`() {
        for (week in listOf(2, 4, 6, 8, 20, 30)) {
            assertEquals("第 $week 周是双周，应取 type=2", 2, TodayColorfulService.parityTypeOf(week))
        }
    }
}

package courseclock.timetable

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.view.View
import androidx.test.core.app.ApplicationProvider
import courseclock.timetable.bean.CourseBaseBean
import courseclock.timetable.bean.CourseDetailBean
import courseclock.timetable.bean.TableBean
import courseclock.timetable.bean.TimeDetailBean
import courseclock.timetable.bean.TimeTableBean
import courseclock.timetable.today_appwidget.TodayColorfulService
import java.io.File
import java.io.FileOutputStream
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 人工核对「下一节摘要」用的对照图，产物只写进 `build/`，不是仓库输入、也不参与断言。
 *
 * 为什么需要它：这一行**只在横条（Band）形态、且格子还放得下时**才出现，而选择器里的官方预览
 * （4×2 = 250×110dp）恰好是放不下的那种 —— 预览图里根本看不到这一行，改动就只能靠真机。
 * 这个用例直接按 4×2 的宽度把整行渲染成 PNG（`app/build/nextline-check.png`），
 * 让"教室到底有没有落在那一行里"当场可看。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "zh-rCN-xxxhdpi", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DayWidgetNextLinePreviewTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun at(hour: Int, minute: Int): Long =
            LocalDateTime.of(LocalDate.now(), LocalTime.of(hour, minute))
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private suspend fun seed() {
        val dataBase = AppDatabase.getDatabase(context)
        dataBase.tableDao().clearAllTables()
        dataBase.timeTableDao().clearAllTimeTables()
        dataBase.timeTableDao().insertTimeTable(TimeTableBean(id = 1, name = "对照作息"))
        dataBase.timeDetailDao().insertTimeList(listOf(
                TimeDetailBean(node = 3, startTime = "09:55", endTime = "10:35", timeTable = 1),
                TimeDetailBean(node = 4, startTime = "09:55", endTime = "10:35", timeTable = 1),
                TimeDetailBean(node = 5, startTime = "10:45", endTime = "11:25", timeTable = 1)))
        dataBase.tableDao().insertTable(TableBean(
                id = 1, tableName = "对照课表", nodes = 15, timeTable = 1,
                startDate = LocalDate.now()
                        .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd")),
                maxWeek = 30, type = 1))
        dataBase.courseDao().insertCourses(
                listOf(CourseBaseBean(id = 0, courseName = "倒计时用例",
                        color = "#ff2979ff", tableId = 1),
                        CourseBaseBean(id = 9, courseName = "形式与政策7",
                                color = "#ff2979ff", tableId = 1)),
                (1..7).flatMap { day -> listOf(
                        CourseDetailBean(id = 0, day = day, room = "B210", teacher = "测试",
                                startNode = 3, step = 2, startWeek = 1, endWeek = 30,
                                type = 0, tableId = 1, timeGroup = ""),
                        CourseDetailBean(id = 9, day = day, room = "F302", teacher = "测试",
                                startNode = 5, step = 1, startWeek = 1, endWeek = 30,
                                type = 0, tableId = 1, timeGroup = "")) })
    }

    @Test
    fun 横条里的下一节摘要对照图() {
        runBlocking {
            seed()
            val manager = android.appwidget.AppWidgetManager.getInstance(context)
            val widgetId = org.robolectric.Shadows.shadowOf(manager).createWidget(
                    courseclock.timetable.today_appwidget.TodayCourseAppWidget::class.java,
                    R.layout.today_course_app_widget)
            // 4×2 的宽度、按内容给足高度：形态判据要求"宽 ≥ 250dp 且宽高比 ≥ 1.65"才是横条，
            // 高度 130dp → 比值 2.0，落在横条里；110dp 的官方预览尺寸同理，只是放不下摘要行。
            val widthDp = 250
            val heightDp = 130
            manager.updateAppWidgetOptions(widgetId, android.os.Bundle().apply {
                putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, widthDp)
                putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, widthDp)
                putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, heightDp)
                putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, heightDp)
            })
            val service = Robolectric.buildService(TodayColorfulService::class.java).create().get()
            val intent = android.content.Intent(context, TodayColorfulService::class.java).apply {
                data = Uri.fromParts("content", widgetId.toString(), null)
            }
            val factory = service.onGetViewFactory(intent)
                    as TodayColorfulService.TodayColorfulRemoteViewsFactory
            factory.nowMillis = { at(10, 25) }
            factory.onDataSetChanged()
            val (width, height) = factory.emptyCardSizePx()
            val view: View = factory.initView(context, 0)
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            println("对照图正文尺寸 ${width}x${height}，整行需要高度 ${view.measuredHeight}")
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val file = File("build/nextline-check.png")
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}

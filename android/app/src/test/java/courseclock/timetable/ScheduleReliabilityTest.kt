package courseclock.timetable

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import courseclock.timetable.bean.TableBean
import courseclock.timetable.bean.TimeDetailBean
import courseclock.timetable.bean.TimeTableBean
import courseclock.timetable.schedule.ScheduleViewModel
import courseclock.timetable.schedule_appwidget.WeekScheduleAppWidgetConfigViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class ScheduleReliabilityTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = AppDatabase.getDatabase(app)
    private val model = ScheduleViewModel(app)

    @Before fun seed() {
        runBlocking {
            db.tableDao().clearAllTables()
            db.timeTableDao().clearAllTimeTables()
            db.timeTableDao().insertTimeTable(TimeTableBean(1, "作息"))
            db.timeDetailDao().insertTimeList(listOf(TimeDetailBean(1, "08:30", "09:15")))
            db.tableDao().insertTable(TableBean(1, "最新课表", type = 1, startDate = "2026-02-30"))
            model.table = TableBean(1, "过时缓存")
        }
    }

    @Test fun backupReadsDatabaseBeforeUiIsReady() = runBlocking {
        val file = File(app.cacheDir, "backup-test.txt")
        model.exportData(Uri.fromFile(file))
        val lines = file.readLines()
        assertEquals(5, lines.size)
        assertTrue(lines[1].contains("08:30"))
        assertTrue(lines[2].contains("最新课表"))
    }

    @Test fun impossibleDateDoesNotOverwriteCalendar() = runBlocking {
        val file = File(app.cacheDir, "calendar-test.ics")
        file.writeText("existing")
        val error = runCatching { model.exportICS(Uri.fromFile(file)) }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("2026-02-30"))
        assertEquals("existing", file.readText())
    }

    @Test fun missingTableCannotReplaceWidgetBinding() = runBlocking {
        val config = WeekScheduleAppWidgetConfigViewModel(app)
        assertNotNull(config.bindTable(7, 1))
        assertNull(config.bindTable(7, 999))
        assertEquals("1", db.appWidgetDao().getWidgetsByTypes(0, 0).single { it.id == 7 }.info)
    }
}

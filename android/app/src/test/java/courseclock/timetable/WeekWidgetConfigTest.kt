package courseclock.timetable

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import courseclock.timetable.bean.TableBean
import courseclock.timetable.bean.TimeTableBean
import courseclock.timetable.schedule_appwidget.ScheduleAppWidget
import courseclock.timetable.schedule_appwidget.WeekScheduleAppWidgetConfigActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class WeekWidgetConfigTest {
    @Test fun noTablesCancels() = checkConfig(0)
    @Test fun onlyTableReturnsWidgetIdWithoutPicker() = checkConfig(1)
    @Test fun multipleTablesShowPicker() = checkConfig(2)

    private fun checkConfig(count: Int) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(context)
        runBlocking {
            db.tableDao().clearAllTables()
            db.timeTableDao().clearAllTimeTables()
            db.timeTableDao().insertTimeTable(TimeTableBean(1, "作息"))
            for (id in 1..count) {
                db.tableDao().insertTable(TableBean(id, "课表$id", type = if (id == 1) 1 else 0))
            }
        }
        val manager = AppWidgetManager.getInstance(context)
        shadowOf(manager).addBoundWidget(7, AppWidgetProviderInfo().apply {
            provider = ComponentName(context, ScheduleAppWidget::class.java)
        })
        assertNotNull(manager.getAppWidgetInfo(7))
        val intent = Intent(context, WeekScheduleAppWidgetConfigActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 7)
        val controller = Robolectric.buildActivity(WeekScheduleAppWidgetConfigActivity::class.java, intent).setup()
        try {
            val activity = controller.get()
            val list = activity.findViewById<RecyclerView>(R.id.rv_list)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!activity.isFinishing && list.adapter == null && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(count <= 1, activity.isFinishing)
            if (count <= 1) {
                assertNull(list.adapter)
                assertEquals(if (count == 1) Activity.RESULT_OK else Activity.RESULT_CANCELED,
                        shadowOf(activity).resultCode)
                if (count == 1) assertEquals(7, shadowOf(activity).resultIntent
                        .getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
            } else {
                assertEquals(count, list.adapter?.itemCount)
                assertFalse(activity.window.decorView.viewTreeObserver.dispatchOnPreDraw())
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }
}

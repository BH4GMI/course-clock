package courseclock.timetable.schedule_appwidget

import android.app.Application
import androidx.room.withTransaction
import androidx.lifecycle.AndroidViewModel
import courseclock.timetable.AppDatabase
import courseclock.timetable.bean.AppWidgetBean
import courseclock.timetable.bean.TableBean
import courseclock.timetable.bean.TableSelectBean

class WeekScheduleAppWidgetConfigViewModel(application: Application) : AndroidViewModel(application) {
    private val dataBase = AppDatabase.getDatabase(application)
    private val tableDao = dataBase.tableDao()
    private val widgetDao = dataBase.appWidgetDao()

    suspend fun bindTable(widgetId: Int, tableId: Int): TableBean? = dataBase.withTransaction {
        val table = tableDao.getTableById(tableId) ?: return@withTransaction null
        widgetDao.insertAppWidget(AppWidgetBean(widgetId, 0, 0, tableId.toString()))
        table
    }

    suspend fun getTableList(): List<TableSelectBean> {
        return tableDao.getTableSelectList()
    }
}
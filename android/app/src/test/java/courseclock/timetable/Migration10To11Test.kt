package courseclock.timetable

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import courseclock.timetable.bean.CourseBaseBean
import courseclock.timetable.bean.CourseDetailBean
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * MIGRATION_10_11 的正确性单测：迁移 SQL 与 Room 期望的 v11 schema 必须一字不差，
 * 错任何一处（表名大小写、索引名、NOT NULL、外键）Room 会在装机后首次打开时
 * 抛 "Migration didn't properly handle"——所以这里在真实 SQLite 上先建 v10 库、
 * 跑迁移、再用 Room 打开并触发校验，把这一步提前到编译期旁边。
 *
 * v10 建库 SQL 取自 exportSchema 导出的 schemas/.../$version.json（与当年装机上的库一致），
 * 身份哈希也写回 room_master_table，Room 才会把它当成 v10 并执行迁移而不是报错。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class Migration10To11Test {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val dbName = "migration-test.db"

    private fun createDatabase(version: Int) {
        application.deleteDatabase(dbName)
        val schema = JSONObject(File("schemas/courseclock.timetable.AppDatabase/$version.json").readText())
                .getJSONObject("database")
        val db = application.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null)
        db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER NOT NULL, identity_hash TEXT, PRIMARY KEY(id))")
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            val createSql = e.getString("createSql").replace("\${TABLE_NAME}", e.getString("tableName"))
            db.execSQL(createSql)
            // setupQueries 里除了 room_master_table 还有各实体索引；直接遍历 indices 更直接。
            if (e.has("indices")) {
                val indices = e.getJSONArray("indices")
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql")
                            .replace("\${TABLE_NAME}", e.getString("tableName")))
                }
            }
        }
        db.execSQL("INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, '${schema.getString("identityHash")}')")
        // 一条 room 为 NULL 的旧数据（v10 允许）：迁移后应存活且 room 归一为 ''。
        // 外键链 TimeTableBean → TableBean → CourseBaseBean → CourseDetailBean 按序补齐父行。
        db.execSQL("INSERT INTO TimeTableBean(id, name, sameLen, courseLen) VALUES(1, '作息', 0, 45)")
        db.execSQL("INSERT INTO TableBean(id, tableName, nodes, background, timeTable, startDate, maxWeek, " +
                "itemHeight, itemAlpha, itemTextSize, widgetItemHeight, widgetItemAlpha, widgetItemTextSize, " +
                "strokeColor, widgetStrokeColor, textColor, widgetTextColor, courseTextColor, widgetCourseTextColor, " +
                "showSat, showSun, sundayFirst, showOtherWeekCourse, showTime, type) " +
                "VALUES(1, '课表一', 20, '', 1, '', 25, " +
                "64, 100, 10, 64, 100, 10, -1, -1, -1, -1, -1, -1, 1, 1, 0, 1, 1, 0)")
        if (version == 9) db.execSQL("INSERT INTO CourseBaseBean VALUES(1, '多教室课', '', 1)")
        else db.execSQL("INSERT INTO CourseBaseBean(id, courseName, color, tableId, notAttend, retake) VALUES(1, '多教室课', '', 1, 0, 0)")
        db.execSQL("INSERT INTO CourseDetailBean VALUES(1, 1, NULL, NULL, 1, 2, 1, 16, 0, 1, '')")
        // user_version 必须写成 10：Room 据此判定"旧版本库，走 onUpgrade(10→11)"；
        // 留 0 会被当成全新库走 onCreate，直接拿 v11 校验 v10 结构而报错。
        db.version = version
        db.close()
    }

    @After
    fun tearDown() {
        application.deleteDatabase(dbName)
    }

    @Test
    fun migratesAndKeepsMultiRoomRows() = verifyMigration(10)

    @Test
    fun migratesFromNineWithoutLosingCourses() = verifyMigration(9)

    private fun verifyMigration(version: Int) = runBlocking {
        createDatabase(version)
        val db = androidx.room.Room.databaseBuilder(application, AppDatabase::class.java, dbName)
                .addMigrations(AppDatabase.MIGRATION_9_10, AppDatabase.MIGRATION_10_11)
                .allowMainThreadQueries()
                .build()
        try {
            // 首次查询触发 Room 的 schema 校验：迁移 SQL 与 v11 实体不一致会直接抛异常。
            val course = db.courseDao().getCourseByIdOfTable(1, 1)!!
            assertTrue(!course.notAttend && !course.retake)
            assertEquals("多教室课", course.courseName)
            val rooms = db.courseDao().getExistedRooms(1)
            assertTrue("NULL room 应被归一为空串并存活", rooms.contains(""))

            // 新主键生效：同门课同时段、两个教室的两行都要能共存（v10 的 REPLACE 会吞掉一行）。
            db.courseDao().insertDetailList(listOf(
                    CourseDetailBean(1, 1, "A101", "王老师", 1, 2, 3, 16, 0, 1),
                    CourseDetailBean(1, 1, "B202", "王老师", 1, 2, 3, 16, 0, 1)))
            assertEquals(listOf("", "A101", "B202"), db.courseDao().getExistedRooms(1).sorted())
        } finally {
            db.close()
        }
    }
}

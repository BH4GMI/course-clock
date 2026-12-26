package courseclock.timetable

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import courseclock.timetable.bean.*
import courseclock.timetable.dao.*

@Database(entities = [CourseBaseBean::class, CourseDetailBean::class, AppWidgetBean::class, TimeDetailBean::class,
    TimeTableBean::class, TableBean::class],
        version = 11, exportSchema = true)

abstract class AppDatabase : RoomDatabase() {

    companion object {
        internal val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE CourseBaseBean ADD COLUMN notAttend INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE CourseBaseBean ADD COLUMN retake INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v10 → v11：CourseDetailBean 主键补 room、endWeek（同门课同时段多教室的排课
         * 不再被 REPLACE 吞掉）。room 原可空、新表非空，搬运时 COALESCE 归一为 ''。
         *
         * 表名与索引名必须与 Room 生成的一字不差（校验按名字精确比较）：实体没写
         * tableName，物理表名是类简名 `CourseDetailBean` 而不是 DAO 里的小写；
         * 先 DROP 旧表（顺带删掉它的同名索引）再建最终索引，避免全局索引名撞车。
         * internal 而非 private：迁移正确性靠单测钉住（表名/索引名一字不差才算过）。
         */
        internal val MIGRATION_10_11 = object : androidx.room.migration.Migration(10, 11) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `CourseDetailBean_v11` (" +
                        "`id` INTEGER NOT NULL, `day` INTEGER NOT NULL, `room` TEXT NOT NULL, `teacher` TEXT, " +
                        "`startNode` INTEGER NOT NULL, `step` INTEGER NOT NULL, `startWeek` INTEGER NOT NULL, " +
                        "`endWeek` INTEGER NOT NULL, `type` INTEGER NOT NULL, `tableId` INTEGER NOT NULL, " +
                        "`timeGroup` TEXT NOT NULL, " +
                        "PRIMARY KEY(`day`, `startNode`, `startWeek`, `type`, `tableId`, `id`, `room`, `endWeek`), " +
                        "FOREIGN KEY(`id`, `tableId`) REFERENCES `CourseBaseBean`(`id`, `tableId`) " +
                        "ON UPDATE CASCADE ON DELETE CASCADE )")
                db.execSQL("INSERT INTO `CourseDetailBean_v11` " +
                        "SELECT `id`, `day`, COALESCE(`room`, ''), `teacher`, `startNode`, `step`, " +
                        "`startWeek`, `endWeek`, `type`, `tableId`, `timeGroup` " +
                        "FROM `CourseDetailBean`")
                db.execSQL("DROP TABLE `CourseDetailBean`")
                db.execSQL("ALTER TABLE `CourseDetailBean_v11` RENAME TO `CourseDetailBean`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_CourseDetailBean_id_tableId` " +
                        "ON `CourseDetailBean` (`id`, `tableId`)")
            }
        }

        // 双检锁的共享状态必须是 volatile，否则另一线程可能拿到未完成构造的实例
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            // Room 首次查询时才打开连接；isOpen=false 也可能只是尚未查询，不能据此重建。
            // 实例由 close() 显式释放，启动时的观察者、提醒和界面始终共享同一个库。
            val current = INSTANCE
            if (current != null) return current
            return synchronized(AppDatabase::class.java) {
                val existing = INSTANCE
                if (existing != null) {
                    existing
                } else {
                    Room.databaseBuilder(context.applicationContext,
                            AppDatabase::class.java, "wakeup")
                            .allowMainThreadQueries()
                            // 未知版本保留原库，不允许 Room 删除全部用户课表。
                            .addMigrations(MIGRATION_9_10, MIGRATION_10_11)
                            .build()
                            .also { INSTANCE = it }
                }
            }
        }

    }

    override fun close() {
        synchronized(AppDatabase::class.java) {
            super.close()
            if (INSTANCE === this) INSTANCE = null
        }
    }

    abstract fun courseDao(): CourseDao

    abstract fun appWidgetDao(): AppWidgetDao

    abstract fun timeTableDao(): TimeTableDao

    abstract fun timeDetailDao(): TimeDetailDao

    abstract fun tableDao(): TableDao
}

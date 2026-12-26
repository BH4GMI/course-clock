package courseclock.timetable

import android.content.Context
import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private object LegacyDb {

    /** 造一份"上个版本遗留"的库：文件在、`user_version` 是旧值、里面有数据。 */
    fun seed(context: Context, userVersion: Int) {
        // [AppDatabase] 是静态单例：同一个 Robolectric 沙箱里前面的测试类很可能已经把它建出来了，
        // 而它那时握着的是**这个路径上旧文件**的连接。不先关掉，下面"删文件 + 写一份旧版本库"
        // 就白做了 —— 用例会以"旧数据还在"的形式假红（实测：整包一起跑时它数到的是别的用例
        // 留下的 tablebean，单独跑就正常）。关掉之后下一次取库才会真的重新走一遍版本判定，
        // 也就是这条用例要验的东西。
        AppDatabase.getDatabase(context).close()
        val file: File = context.getDatabasePath("wakeup")
        file.parentFile?.mkdirs()
        context.deleteDatabase("wakeup")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, 'legacy-hash')")
            db.execSQL("CREATE TABLE tablebean (id INTEGER PRIMARY KEY, tableName TEXT)")
            db.execSQL("INSERT INTO tablebean (id, tableName) VALUES (1, '上个版本留下的课表')")
            db.version = userVersion
        }
    }

}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class DatabaseUpgradeBehaviorTest {
    @Test
    fun unknownVersionsNeverEraseOriginalRows() {
        val context: Context = ApplicationProvider.getApplicationContext()
        for (version in listOf(8, 12)) {
            LegacyDb.seed(context, version)
            val db = AppDatabase.getDatabase(context)
            try {
                org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                    db.openHelper.writableDatabase
                }
            } finally {
                db.close()
            }
            SQLiteDatabase.openDatabase(context.getDatabasePath("wakeup").path, null,
                    SQLiteDatabase.OPEN_READONLY).use { original ->
                assertEquals(version, original.version)
                original.rawQuery("SELECT tableName FROM tablebean", null).use {
                    it.moveToFirst()
                    assertEquals("上个版本留下的课表", it.getString(0))
                }
            }
        }
    }
}

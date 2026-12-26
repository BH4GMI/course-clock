package courseclock.timetable.course_add

import android.app.Application
import androidx.room.withTransaction
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import courseclock.timetable.AppDatabase
import courseclock.timetable.bean.CourseBaseBean
import courseclock.timetable.bean.CourseDetailBean
import courseclock.timetable.bean.CourseEditBean
import courseclock.timetable.utils.CourseUtils
import courseclock.timetable.utils.ViewUtils

class AddCourseViewModel(application: Application) : AndroidViewModel(application) {

    val editList = mutableListOf<CourseEditBean>()
    val baseBean: CourseBaseBean by lazy(LazyThreadSafetyMode.NONE) {
        CourseBaseBean(-1, "", "", tableId)
    }

    private val dataBase = AppDatabase.getDatabase(application)
    private val courseDao = dataBase.courseDao()
    var saving = false
    var tableId = 0
    var maxWeek = 30
    var nodes = 11

    fun judgeType(list: ArrayList<Int>): Int {
        val oddListCount = list.count {
            it % 2 == 1
        }
        val evenCount = maxWeek / 2
        val oddCount = maxWeek - evenCount
        // 0表示不是全部的单周也不是全部的双周
        if (oddCount == oddListCount && oddCount == list.size) {
            return 1
        }
        if (evenCount == list.size && oddListCount == 0) {
            return 2
        }
        return 0
    }

    suspend fun preSaveData() {
        // 在主线程获取编辑快照，不在事务线程访问界面状态。
        val base = baseBean.copy()
        val rows = editList.flatMap { CourseUtils.editBean2DetailBeanList(it) }
        require(rows.isNotEmpty()) { "请至少选择一个有效的上课时间段" }
        val saved = dataBase.withTransaction {
            val adding = base.id == -1
            val existing = if (adding) courseDao.checkSameNameInTable(base.courseName, base.tableId)
                    else courseDao.getCourseByIdOfTable(base.id, base.tableId)
            if (!adding) checkNotNull(existing) { "这门课已经被删除了" }
            val id = existing?.id ?: ((courseDao.getLastIdOfTable(base.tableId) ?: -1) + 1)
            check(id >= 0) { "课程编号已超出范围" }
            val record = when {
                existing == null -> base.copy(id = id)
                adding -> existing
                else -> existing.copy(courseName = base.courseName, color = base.color)
            }
            if (record.color.isEmpty()) {
                record.color = "#${Integer.toHexString(ViewUtils.getCustomizedColor(getApplication(), id % 9))}"
            }
            val details = rows.map { it.copy(id = id, tableId = base.tableId) }
            require(CourseUtils.checkSelfUnique(details)) { "此处填写的时间有重复，请仔细检查" }
            when {
                !adding -> courseDao.updateSingleCourse(record, details)
                existing != null -> courseDao.updateSameCourse(details)
                else -> courseDao.insertSingleCourse(record, details)
            }
            record
        }
        baseBean.id = saved.id
        baseBean.color = saved.color
        baseBean.notAttend = saved.notAttend
        baseBean.retake = saved.retake
    }

    fun initData(maxWeek: Int): MutableList<CourseEditBean> {
        editList.add(CourseEditBean(
                tableId = tableId,
                weekList = MutableLiveData<ArrayList<Int>>().apply {
                    this.value = ArrayList<Int>().apply {
                        for (i in 1..maxWeek) {
                            this.add(i)
                        }
                    }
                }))
        return editList
    }

    suspend fun initData(id: Int, tableId: Int): List<CourseDetailBean> {
        return courseDao.getDetailByIdOfTable(id, tableId)
    }

    /** 课程基表行；课程已被并发删掉（课程管理与编辑页之间来回切）时为 null，调用方要接住。 */
    suspend fun initBaseData(id: Int): CourseBaseBean? {
        return courseDao.getCourseByIdOfTable(id, tableId)
    }

    suspend fun getExistedTeachers(): ArrayList<String> {
        return ArrayList(courseDao.getExistedTeachers(tableId))
    }

    suspend fun getExistedRooms(): ArrayList<String> {
        return ArrayList(courseDao.getExistedRooms(tableId))
    }
}
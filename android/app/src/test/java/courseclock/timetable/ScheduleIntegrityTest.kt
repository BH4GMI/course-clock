package courseclock.timetable
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import courseclock.timetable.bean.*
import courseclock.timetable.utils.*
import biweekly.ICalendar
import java.text.SimpleDateFormat
import kotlinx.coroutines.runBlocking
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29], application=Application::class)
class ScheduleIntegrityTest {
    val times = CourseTimes.of(listOf(TimeDetailBean(1,"08:00","08:50")))
    val c = CourseBean(1,"test",1,"A","T",1,1,1,16,0,"#123456",1)
    val date = SimpleDateFormat("yyyy-MM-dd").parse("2026-09-14")!!
    fun export(course: CourseBean, weeks:Int=16):biweekly.component.VEvent {
        val ical=ICalendar()
        ICalUtils.getClassEvents(ical,times,weeks,course,date,false)
        return ical.events.single()
    }
    @Test fun uidDifferentRooms(){
        Assert.assertNotEquals(export(c).uid.value, export(c.copy(room="B")).uid.value)
    }
    @Test fun limitTerm(){
        Assert.assertEquals(export(c.copy(endWeek=2),2).recurrenceRule.value.until, export(c,2).recurrenceRule.value.until)
    }
    @Test fun allowTwoRooms(){
        val a=CourseDetailBean(1,1,"A","T",1,1,1,16,0,1)
        Assert.assertTrue(CourseUtils.checkSelfUnique(listOf(a,a.copy(room="B"))))
    }
    private val db=AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>())
    private val dao=db.tableDao()
    private suspend fun seed() {
        dao.clearAllTables()
        db.timeTableDao().clearAllTimeTables()
        db.timeTableDao().insertTimeTable(TimeTableBean(1,"t"))
        (1..3).forEach { dao.insertTable(TableBean(it,"table"+it,type=if(it==1)1 else 0)) }
    }
    @Test fun staleSelection()=runBlocking {
        seed()
        dao.changeDefaultTable(1,2)
        dao.changeDefaultTable(1,3)
        Assert.assertEquals(listOf(3),dao.getTableSelectList().filter{it.type==1}.map{it.id})
    }
    @Test fun missingTarget()=runBlocking {
        seed()
        dao.changeDefaultTable(1,4)
        Assert.assertEquals(1,dao.getDefaultTableId())
    }
    @Test fun duplicateIdOnInsert()=runBlocking {
        seed()
        val courses=db.courseDao()
        val a=CourseDetailBean(1,1,"A","T",1,1,1,16,0,1)
        courses.insertSingleCourse(CourseBaseBean(1,"a","",1),listOf(a))
        runCatching {courses.insertSingleCourse(CourseBaseBean(1,"b","",1),listOf(a.copy(day=2)))}
        Assert.assertTrue(courses.getCourseOfTable(1).any{it.courseName=="a"})
    }

    @Test fun editingPreservesImportedMetadata() = runBlocking {
        seed()
        val courses = db.courseDao()
        val original = CourseBaseBean(1, "original", "#123456", 1, notAttend = true, retake = true)
        val row = CourseDetailBean(1, 1, "A", "T", 1, 1, 1, 16, 0, 1, "C")
        courses.insertSingleCourse(original, listOf(row))
        val vm = courseclock.timetable.course_add.AddCourseViewModel(
                ApplicationProvider.getApplicationContext<Application>())
        vm.tableId = 1
        vm.baseBean.id = 1
        vm.baseBean.courseName = "edited"
        vm.baseBean.color = original.color
        vm.editList.add(CourseUtils.detailBean2EditBean(row))
        vm.preSaveData()
        Assert.assertEquals(original.copy(courseName = "edited"), courses.getCourseByIdOfTable(1, 1))
        Assert.assertEquals(listOf(row), courses.getDetailByIdOfTable(1, 1))
    }

    @Test fun dailySweepMatchesPairwiseOverlap() {
        val vm = courseclock.timetable.schedule.ScheduleViewModel(
                ApplicationProvider.getApplicationContext<Application>())
        vm.courseTimes = CourseTimes.of(listOf(
                TimeDetailBean(1, "08:00", "08:45"),
                TimeDetailBean(2, "08:45", "09:30"),
                TimeDetailBean(3, "09:10", "10:00")))
        val random = kotlin.random.Random(123)
        repeat(100) {
            val rows = List(12) { index ->
                c.copy(id = index, startNode = random.nextInt(1, 10),
                        step = random.nextInt(1, 4), type = random.nextInt(3))
            }
            val week = random.nextInt(1, 17)
            val expected = rows.filter { a ->
                a.inWeek(week) && rows.any { b -> a !== b && b.inWeek(week) && vm.coursesOverlap(a, b) }
            }
            val found = vm.conflictsForDay(rows, week)
            Assert.assertEquals(expected, rows.filter { it in found })
        }
    }
}

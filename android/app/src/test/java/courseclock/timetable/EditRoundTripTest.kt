package courseclock.timetable
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import courseclock.timetable.bean.CourseDetailBean
import courseclock.timetable.utils.CourseUtils
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29], application=android.app.Application::class)
class EditRoundTripTest {
    private fun row() = CourseDetailBean(1,1,"C210","X",3,2,1,16,0,1,"C")
    @Test fun preservesTimeGroup() {
        val saved = CourseUtils.editBean2DetailBeanList(CourseUtils.detailBean2EditBean(row())).single()
        Assert.assertEquals("C",saved.timeGroup)
    }
    @Test fun preservesEvenWeeks() {
        val edit = CourseUtils.detailBean2EditBean(row().copy(type=2))
        Assert.assertEquals((2..16 step 2).toList(),edit.weekList.value)
    }
    @Test fun boundsWeeks(){
        val edit = CourseUtils.detailBean2EditBean(row().copy(endWeek=10000))
        Assert.assertTrue("expanded to "+edit.weekList.value!!.size,edit.weekList.value!!.size<=90)
    }
}

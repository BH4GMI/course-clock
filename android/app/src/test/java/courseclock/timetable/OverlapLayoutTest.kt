package courseclock.timetable

import courseclock.timetable.utils.OverlapLayout
import courseclock.timetable.utils.OverlapLayout.Input
import courseclock.timetable.utils.OverlapLayout.VerticalRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlapLayoutTest {

    @Test
    fun longCourseUnderShortCourseBothVisibleWithOcclusionClipped() {
        // 复现 12月21日周一：商务英语(3~4节) 排在 新能源汽车技术实验(1~10节) 前面
        val shortCourse = Input("商务英语", priority = 0, top = 866, height = 371)
        val longCourse = Input("新能源汽车技术实验", priority = 0, top = 488, height = 1883)

        val placed = OverlapLayout.layout(listOf(shortCourse, longCourse))

        // 返回顺序为底→顶：长课垫底、短课在上
        assertEquals(listOf("新能源汽车技术实验", "商务英语"), placed.map { it.item })
        assertFalse("长课露出 1~2 节与 5~10 节，不应隐藏", placed[0].hidden)
        assertFalse("短课在上层，不应隐藏", placed[1].hidden)
        assertEquals(listOf(VerticalRange(866 - 488, 866 + 371 - 488)), placed[0].occludedLocalRanges)
        assertTrue(placed[1].occludedLocalRanges.isEmpty())
        // 长课顶部未遮挡，文字仍从 0 开始
        assertEquals(VerticalRange(0, 866 - 488),
                OverlapLayout.firstVisibleSegment(placed[0].height, placed[0].occludedLocalRanges))
    }

    @Test
    fun sameTimeConflictHidesBottomCourseToPreventTextOverlap() {
        val first = Input("课程A", priority = 0, top = 866, height = 371)
        val second = Input("课程B", priority = 0, top = 866, height = 371)

        val placed = OverlapLayout.layout(listOf(first, second))

        // 底→顶：B 在底且隐藏，A 在顶且可见，归属隐藏数 = 1
        assertEquals(listOf("课程B", "课程A"), placed.map { it.item })
        assertTrue("同时间冲突的底层课必须隐藏，避免半透明叠字", placed[0].hidden)
        assertFalse(placed[1].hidden)
        assertEquals(1, placed[1].hiddenOverlapCount)
    }

    @Test
    fun higherPriorityBeatsLowerPriorityOnSameTime() {
        val otherWeek = Input("非本周课", priority = 2, top = 866, height = 371)
        val thisWeek = Input("本周课", priority = 0, top = 866, height = 371)

        val placed = OverlapLayout.layout(listOf(otherWeek, thisWeek))

        assertEquals(listOf("非本周课", "本周课"), placed.map { it.item })
        assertTrue(placed[0].hidden)
        assertFalse(placed[1].hidden)
        assertEquals(1, placed[1].hiddenOverlapCount)
    }

    @Test
    fun topCoveredLongCourseShiftsFirstVisibleSegmentBelowShortCourse() {
        val shortTop = Input("早八短课", priority = 0, top = 488, height = 371)
        val longAllDay = Input("全天实验", priority = 0, top = 488, height = 1883)

        val placed = OverlapLayout.layout(listOf(shortTop, longAllDay))

        assertEquals(listOf("全天实验", "早八短课"), placed.map { it.item })
        assertFalse(placed[0].hidden)
        assertEquals(listOf(VerticalRange(0, 371)), placed[0].occludedLocalRanges)
        assertEquals(VerticalRange(371, 1883),
                OverlapLayout.firstVisibleSegment(placed[0].height, placed[0].occludedLocalRanges))
    }

    @Test
    fun threeWayConflictHidesDuplicateShortCourseAndKeepsLongCourseOnBottom() {
        val short1 = Input("短课1", priority = 0, top = 866, height = 371)
        val short2 = Input("短课2", priority = 0, top = 866, height = 371)
        val longCourse = Input("全天长课", priority = 0, top = 488, height = 1883)

        val placed = OverlapLayout.layout(listOf(short1, short2, longCourse))
        val byName = placed.associateBy { it.item }

        assertFalse(byName.getValue("全天长课").hidden)
        assertFalse(byName.getValue("短课1").hidden)
        assertTrue(byName.getValue("短课2").hidden)
        assertEquals("短课2 的隐藏计数应归属到最上层短课1", 1, byName.getValue("短课1").hiddenOverlapCount)
        assertEquals(0, byName.getValue("全天长课").hiddenOverlapCount)
    }

    @Test
    fun currentWeekLongCourseCoversOtherWeekShortCourse() {
        val otherWeekShort = Input("非本周短课", priority = 2, top = 866, height = 371)
        val currentWeekLong = Input("本周长课", priority = 0, top = 488, height = 1883)

        val placed = OverlapLayout.layout(listOf(otherWeekShort, currentWeekLong))

        assertEquals(listOf("非本周短课", "本周长课"), placed.map { it.item })
        assertTrue("非本周短课不应盖在本周正常长课上方，且被完全覆盖后应隐藏", placed[0].hidden)
        assertFalse(placed[1].hidden)
    }

    @Test
    fun staggeredSameLengthCoursesClipOverlappedRegion() {
        val schemeB = Input("B楼3-4节", priority = 0, top = 821, height = 371)
        val schemeC = Input("C楼3-4节", priority = 0, top = 866, height = 371)

        val placed = OverlapLayout.layout(listOf(schemeB, schemeC))

        assertEquals(listOf("C楼3-4节", "B楼3-4节"), placed.map { it.item })
        assertFalse(placed[0].hidden)
        assertFalse(placed[1].hidden)
        // C 楼顶部 [866, 1192) 被 B 楼遮挡，局部坐标为 [0, 326)
        assertEquals(listOf(VerticalRange(0, 821 + 371 - 866)), placed[0].occludedLocalRanges)
    }

    @Test
    fun longCourseFullyCoveredByAdjacentShortCoursesIsHidden() {
        val s1 = Input("1-2节", priority = 0, top = 100, height = 200)
        val s2 = Input("3-4节", priority = 0, top = 300, height = 200)
        val full = Input("1-4节", priority = 0, top = 100, height = 400)

        val placed = OverlapLayout.layout(listOf(s1, s2, full))
        val byName = placed.associateBy { it.item }

        assertTrue("被两段上层短课无缝铺满的长课应隐藏", byName.getValue("1-4节").hidden)
        assertFalse(byName.getValue("1-2节").hidden)
        assertFalse(byName.getValue("3-4节").hidden)
    }

    @Test
    fun narrowTopSliverSkipsToLargerVisibleSegmentBelowWhenMinHeightRequested() {
        // 错峰长课顶部仅露出 45px 窄缝 [0, 45)，下方 [416, 938) 露出 522px；
        // 请求最小可读高度 150px 时应跳过窄缝、将文字锚定到 416，避免文字在窄缝中被裁掉。
        val occluded = listOf(VerticalRange(45, 416))
        assertEquals(VerticalRange(0, 45),
                OverlapLayout.firstVisibleSegment(938, occluded))
        assertEquals(VerticalRange(416, 938),
                OverlapLayout.firstVisibleSegment(938, occluded, minHeight = 150))
    }

    @Test
    fun longLabUnderFirstClassAndShiftedThirdFourthClassSkipsHalfRowGap() {
        // 1~10 节长实验同时叠上 1~2 节(08:15~09:35) 与下移半行的 D/E 楼 3~4 节(10:15~11:35)：
        // 中间 [371, 464) 只有 93px 半行缝隙，文字应跳过该缝隙锚定到第 5 节起的 [835, 1883)。
        val first12 = Input("1-2节课", priority = 0, top = 488, height = 371)
        val shifted34 = Input("3-4节E楼课", priority = 0, top = 488 + 371 + 7 + 93, height = 371)
        val long110 = Input("1-10节长课", priority = 0, top = 488, height = 1883)

        val placed = OverlapLayout.layout(listOf(first12, shifted34, long110))
        val bottomLong = placed.first { it.item == "1-10节长课" }

        assertFalse(bottomLong.hidden)
        assertEquals(
                VerticalRange(371 + 7 + 93 + 371, 1883),
                OverlapLayout.firstVisibleSegment(bottomLong.height, bottomLong.occludedLocalRanges, minHeight = 150)
        )
    }
}

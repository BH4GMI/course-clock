package courseclock.timetable.schedule_appwidget

import android.content.Intent
import android.appwidget.AppWidgetManager
import courseclock.timetable.utils.OverlapLayout
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.setPadding
import courseclock.timetable.AppDatabase
import courseclock.timetable.R
import courseclock.timetable.bean.CourseBean
import courseclock.timetable.bean.TableBean
import courseclock.timetable.bean.TimeDetailBean
import courseclock.timetable.schedule.ScheduleUI
import courseclock.timetable.utils.Const
import courseclock.timetable.utils.AppWidgetUtils
import courseclock.timetable.utils.CourseTimes
import courseclock.timetable.utils.CourseUtils
import courseclock.timetable.utils.CourseUtils.countWeek
import courseclock.timetable.utils.DayWidgetSchedule
import courseclock.timetable.utils.ViewUtils
import courseclock.timetable.utils.getPrefer
import courseclock.timetable.widget.TipTextView
import splitties.dimensions.dip
import java.text.ParseException
import kotlin.math.roundToInt

class ScheduleAppWidgetService : RemoteViewsService() {

    override fun onGetViewFactory(intent: Intent?): RemoteViewsFactory {
        val tableId = intent?.data?.schemeSpecificPart?.toIntOrNull() ?: -1
        val widgetId = intent?.data?.fragment?.toIntOrNull() ?: AppWidgetManager.INVALID_APPWIDGET_ID
        return ScheduleRemoteViewsFactory(tableId, widgetId)
    }

    private class WeekSnapshot(
            val table: TableBean? = null,
            val week: Int = 0,
            val alphaInt: Int = 255,
            val timeList: List<TimeDetailBean> = emptyList(),
            val times: CourseTimes = CourseTimes.of(emptyList()),
            val weekDay: Int = 1,
            val allCourseList: Array<List<CourseBean>> = Array(7) { emptyList() }
    )

    internal inner class ScheduleRemoteViewsFactory(val tableId: Int = -1,
                                                    private val widgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID) : RemoteViewsFactory {
        @Volatile
        private var snapshot = WeekSnapshot()
        private val dataBase = AppDatabase.getDatabase(applicationContext)
        private val tableDao = dataBase.tableDao()
        private val courseDao = dataBase.courseDao()
        private val timeDao = dataBase.timeDetailDao()

        override fun onCreate() {

        }

        override fun onDataSetChanged() {
            // 每次"数据变了"都重算星期：跨天刷新链（00:05 跨天闹钟 → notifyAppWidgetViewDataChanged）
            // 走的就是这里，weekDay 若不重算就停在工厂创建那天（见字段注释）。
            try {
                val weekDay = CourseUtils.getWeekdayInt()
                val loaded = if (tableId == -1) {
                    tableDao.getDefaultTableSync()
                } else {
                    tableDao.getTableByIdSync(tableId) ?: tableDao.getDefaultTableSync()
                }
                if (loaded == null) {
                    snapshot = WeekSnapshot(weekDay = weekDay)
                    return
                }

                var week = try {
                    countWeek(loaded.startDate, loaded.sundayFirst)
                } catch (e: ParseException) {
                    // 开学日期被改坏：记录并交给下面 week<=0 的既有分支，不要沿用旧值。
                    Log.w("WeekWidget", "startDate 解析失败: " + loaded.startDate, e)
                    0
                }
                if (week <= 0) {
                    week = 1
                }

                val alphaInt = (255 * (loaded.widgetItemAlpha.toFloat() / 100)).roundToInt().coerceIn(0, 255)
                val courses = Array(7) { i ->
                    courseDao.getCourseByDayOfTableSync(i + 1, loaded.id)
                }
                val timeList = timeDao.getTimeListSync(loaded.timeTable)
                // 小部件与主课表用同一套"时间栏作息方案"：同一张课表在两处显示的时间必须一致。
                // 「自动」要按这张表现有的安排重算，所以要连安排一起读。
                val times = CourseTimes.ofPreferred(applicationContext, timeList,
                        courseDao.getDetailOfTableSync(loaded.id))
                snapshot = WeekSnapshot(loaded, week, alphaInt, timeList, times, weekDay, courses)
            } catch (e: Exception) {
                Log.e("WeekWidget", "加载周视图小部件数据失败", e)
            }
        }

        override fun onDestroy() {
            snapshot = WeekSnapshot()
        }

        override fun getCount(): Int {
            return 1
        }

        override fun getViewAt(position: Int): RemoteViews {
            val mRemoteViews = RemoteViews(applicationContext.packageName, R.layout.item_schedule_widget)
            try {
                initData(mRemoteViews)
            } catch (e: Exception) {
                Log.e("WeekWidget", "渲染周视图小部件失败", e)
                mRemoteViews.setImageViewResource(R.id.iv_schedule, R.drawable.ic_schedule_empty)
            }
            return mRemoteViews
        }

        override fun getLoadingView(): RemoteViews? {
            return null
        }

        override fun getViewTypeCount(): Int {
            return 1
        }

        override fun getItemId(position: Int): Long {
            return position.toLong()
        }

        override fun hasStableIds(): Boolean {
            return false
        }

        fun initData(views: RemoteViews) {
            val snap = snapshot
            val scrollView = initViewWith(snap)
            if (scrollView == null) {
                views.setImageViewResource(R.id.iv_schedule, R.drawable.ic_schedule_empty)
                return
            }
            views.setBitmap(R.id.iv_schedule, "setImageBitmap", ViewUtils.getViewBitmap(scrollView))
            views.setContentDescription(R.id.iv_schedule, snap.allCourseList.flatMap { it }.filter { it.inWeek(snap.week) }
                    .joinToString("；") { "${CourseUtils.getDayStr(it.day)}，${it.courseName}，${DayWidgetSchedule.timeRange(snap.times, it)}，${it.room.orEmpty()}" })
        }

        internal fun initView(): ScrollView? = initViewWith(snapshot)

        private fun initViewWith(snap: WeekSnapshot): ScrollView? {
            val table = snap.table ?: return null
            if (table.nodes <= 0) return null
            val ui = ScheduleUI(courseclock.timetable.utils.WidgetTheme.context(applicationContext), table, snap.weekDay, true, snap.times)
            val showTimeDetail = applicationContext.getPrefer().getBoolean(Const.KEY_SCHEDULE_DETAIL_TIME, true)
            ui.showTimeDetail = showTimeDetail
            if (snap.timeList.isNotEmpty() && showTimeDetail) {
                // 按节次取，不能按下标：同一个节次在时间表里可能有多行（默认分组 + 各教学楼
                // 分组），DAO 只按 `order by node` 返回，`timeList[i]` 不是"第 i+1 节"。
                for (i in 0 until table.nodes) {
                    val row = snap.times.defaultTimeForNode(i + 1) ?: continue
                    // 节点行是 ScheduleUI 按 `table.nodes` 动态生成的，两边一旦不一致就没有这一格：
                    // 这里只负责填时间，取不到就跳过，不用 `as` 把一次越界变成崩溃。
                    val nodeRow = ui.content.getViewById(R.id.anko_tv_node1 + i) as? FrameLayout ?: continue
                    nodeRow.findViewById<TextView>(R.id.tv_start).text = row.startTime
                    nodeRow.findViewById<TextView>(R.id.tv_end).text = row.endTime
                }
            }
            for (i in 1..7) {
                initWeekPanel(ui, snap, snap.allCourseList[i - 1], i)
            }
            val scrollView = ui.scrollView
            val cardWidth = AppWidgetUtils.cardBoxPx(applicationContext, widgetId).first
            val width = (cardWidth - 2 * resources.getDimensionPixelSize(R.dimen.widget_edge_padding)).coerceAtLeast(1)
            // 保留可读字号和完整课程行。超出可视高度由原生 ListView 滚动，不缩放整屏截图。
            scrollView.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            scrollView.layout(0, 0, width, scrollView.measuredHeight)
            return scrollView
        }

        private fun initWeekPanel(ui: ScheduleUI, snap: WeekSnapshot, data: List<CourseBean>?, day: Int) {
            val table = snap.table ?: return
            val week = snap.week
            val ll = ui.content.getViewById(R.id.anko_ll_week_panel_0 + ui.dayMap[day] - 1) as FrameLayout?
                    ?: return
            ll.removeAllViews()
            if (data == null || data.isEmpty()) return
            data class Slot(val course: CourseBean, val other: Boolean, val invalid: Boolean)
            val inputs = data.mapNotNull { original ->
                if (original.endWeek < week) return@mapNotNull null
                val other = !original.inWeek(week)
                if (other && !table.showOtherWeekCourse) return@mapNotNull null
                val start = original.startNode.coerceIn(1, table.nodes.coerceAtLeast(1))
                val length = original.step.coerceIn(1, (table.nodes - start + 1).coerceAtLeast(1))
                val invalid = start != original.startNode || length != original.step
                val c = original.copy(startNode = start, step = length)
                val box = ui.blockBoxOf(snap.times, start, length, c.timeGroup)
                val priority = (if (other) 2 else 0) + (if (c.notAttend) 1 else 0)
                OverlapLayout.Input(Slot(c, other, invalid), priority, box.top, box.height)
            }
            for (box in OverlapLayout.layout(inputs)) {
                if (box.hidden) continue
                val (c, isOtherWeek, isError) = box.item
                val textView = TipTextView(applicationContext)
                textView.widgetOverlapCount = box.hiddenOverlapCount
                textView.showMultiTip = box.hiddenOverlapCount > 0
                // 周组件各块必须互不相交。只在最长可见段排版，避免窄缝裁断文字。
                val segment = OverlapLayout.firstVisibleSegment(
                        box.height, box.occludedLocalRanges, minHeight = box.height)

                // 今天这一列、且此刻正在上的那一节：描边换成强调色（设计稿的"当前节次"标记），
                // 让它在满屏同色块里被一眼认出来。判据走 DayWidgetSchedule.isOngoing ——
                // 与日视图、下课提醒共用同一份"是不是正在上"，不在这里再写一遍时刻比较。
                if (day == snap.weekDay && DayWidgetSchedule.isOngoing(snap.times, c) { courseclock.timetable.utils.CourseClock.nowMillis() }) {
                    textView.accentStroke = true
                }

                textView.setPadding(dip(2))

                if (c.color.isEmpty()) {
                    c.color = "#${Integer.toHexString(ViewUtils.getCustomizedColor(applicationContext, Math.floorMod(c.id, 9)))}"
                }

                if (isError) {
                    textView.tipVisibility = TipTextView.TIP_ERROR
                }

                if (!isOtherWeek) {
                    textView.tag = c.startNode
                } else {
                    textView.tipVisibility = TipTextView.TIP_OTHER_WEEK
                }

                textView.init(
                        text = c.courseName,
                        txtSize = table.widgetItemTextSize,
                        txtColor = table.widgetCourseTextColor,
                        bgColor = ViewUtils.parseCourseColor(c.color,
                                ViewUtils.getCustomizedColor(applicationContext, Math.floorMod(c.id, 9))),
                        bgAlpha = snap.alphaInt,
                        stroke = table.widgetStrokeColor
                )
                textView.setWidgetContent(c.courseName, c.room.orEmpty(),
                        if (table.showTime) snap.times.startOf(c) else "",
                        if (isOtherWeek) "非本周" else when (c.type) { 1 -> "单周"; 2 -> "双周"; else -> "" })
                textView.notAttendCard = c.notAttend

                // 与主课表同一套摆放规则：位置问 ui 要（ui.blockBoxOf），行高行距只有 ScheduleUI 一份。
                ll.addView(textView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                        segment.height).apply {
                    gravity = Gravity.TOP
                    topMargin = box.top + segment.top
                })
            }
        }

    }

}

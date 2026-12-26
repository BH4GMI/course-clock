package courseclock.timetable.schedule_appwidget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.ViewTreeObserver
import androidx.activity.viewModels
import androidx.appcompat.widget.AppCompatTextView
import androidx.recyclerview.widget.LinearLayoutManager
import courseclock.timetable.R
import courseclock.timetable.base_view.BaseBlurTitleActivity
import courseclock.timetable.bean.TableSelectBean
import courseclock.timetable.databinding.ActivityWeekScheduleAppWidgetConfigBinding
import courseclock.timetable.utils.AppWidgetUtils
import es.dmoral.toasty.Toasty
import kotlinx.coroutines.CancellationException
import splitties.snackbar.longSnack

/**
 * 周视图小部件的配置页：选择这个实例显示哪张课表。
 *
 * ## 只在"确实有得选"时才出现
 *
 * 异步读取课表列表期间暂缓首帧绘制。只有多张课表时才展示选择页。
 *
 * ## 为什么不处理日视图
 *
 * 日视图的 provider（`today_course_app_widget_info.xml`）**没有声明 `android:configure`**，所以
 * 这个页面永远不会为它被拉起。原先这里有一条按 `isTodayType` 分支的"我知道啦"说明页，
 * 既不可达、又停在早已变更的 `refreshTodayWidget` 签名上（第 4 个参数现在是 `Boolean`，不再是
 * 课表），已整体删除。日视图的说明由它的静态预览图承担。
 */
class WeekScheduleAppWidgetConfigActivity : BaseBlurTitleActivity() {

    override val layoutId: Int
        get() = R.layout.activity_week_schedule_app_widget_config

    private lateinit var binding: ActivityWeekScheduleAppWidgetConfigBinding

    override fun onSetupSubButton(tvButton: AppCompatTextView): AppCompatTextView? {
        return null
    }

    private val viewModel by viewModels<WeekScheduleAppWidgetConfigViewModel>()
    private var mAppWidgetId = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWeekScheduleAppWidgetConfigBinding.bind(llContent.getChildAt(0))

        mAppWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID)
        if (mAppWidgetId <= AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        // Room 挂起查询不会阻塞主线程。用同一份列表决定是否展示并填充页面。
        val root = window.decorView
        val waitForTables = ViewTreeObserver.OnPreDrawListener { false }
        root.viewTreeObserver.addOnPreDrawListener(waitForTables)
        launch {
            val tables = try {
                loadOrFinish { viewModel.getTableList() } ?: return@launch
            } finally {
                if (root.viewTreeObserver.isAlive) {
                    root.viewTreeObserver.removeOnPreDrawListener(waitForTables)
                }
            }
            if (isFinishing || isDestroyed) return@launch
            when (tables.size) {
                0 -> {
                    Toasty.error(applicationContext, "还没有课表，先在课钟里导入或新建一张吧").show()
                    finish()
                }
                1 -> {
                    // 唯一课表就是默认表，小组件无需额外绑定。
                    finishWithWidget()
                }
                else -> showTables(tables.toMutableList())
            }
        }
    }

    private suspend fun <T> loadOrFinish(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("WeekWidgetConfig", "无法读取或保存课表配置", e)
        Toasty.error(applicationContext, "无法读取或保存课表，请稍后重新添加小组件").show()
        finish()
        null
    }

    private fun finishWithWidget() {
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, mAppWidgetId))
        finish()
    }

    private fun showTables(list: MutableList<TableSelectBean>) {
        val appWidgetManager = AppWidgetManager.getInstance(applicationContext)
        // 个别启动器在把配置页拉起来的瞬间还没登记实例：getAppWidgetInfo 返回 null，
        // 直接解引用就崩在配置页上，小部件留在「载入出现问题」。此时只能让用户重加一次。
        if (appWidgetManager.getAppWidgetInfo(mAppWidgetId) == null) {
            Toasty.error(applicationContext, "小部件信息读取失败，请删掉后重新添加").show()
            finish()
            return
        }

        val adapter = WidgetTableListAdapter(R.layout.item_table_list, list)
        var saving = false
        adapter.setOnItemClickListener { _, _, position ->
            val selected = list.getOrNull(position) ?: return@setOnItemClickListener
            if (saving) return@setOnItemClickListener
            saving = true
            launch {
                val table = loadOrFinish { viewModel.bindTable(mAppWidgetId, selected.id) }
                if (isFinishing || isDestroyed) return@launch
                if (table == null) {
                    Toasty.error(applicationContext, "所选课表已被删除，请重新添加小组件").show()
                    finish()
                } else {
                    AppWidgetUtils.refreshScheduleWidget(applicationContext, appWidgetManager, mAppWidgetId, table)
                    finishWithWidget()
                }
            }
        }
        binding.rvList.adapter = adapter
        binding.rvList.layoutManager = LinearLayoutManager(this)
    }

    /**
     * 返回键**不**结束自己：这个页面唯一的出口是"选一张课表"。
     *
     * 直接 finish 等于取消添加（宿主会把刚放上去的实例删掉），而用户往往只是还没看清该选哪张。
     */
    override fun onBackPressed() {
        binding.llRoot.longSnack("请从列表中选择需要放置的课表")
    }
}

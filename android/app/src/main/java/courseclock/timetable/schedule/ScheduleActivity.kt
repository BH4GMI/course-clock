package courseclock.timetable.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.content.edit
import androidx.core.view.GravityCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.viewpager.widget.ViewPager
import courseclock.timetable.utils.BackgroundImageLoader
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import courseclock.timetable.R
import courseclock.timetable.base_view.BaseActivity
import courseclock.timetable.bean.CourseBean
import courseclock.timetable.bean.TableBean
import courseclock.timetable.bean.TableSelectBean
import courseclock.timetable.course_add.AddCourseActivity
import courseclock.timetable.intro.AboutActivity
import courseclock.timetable.schedule_import.Common
import courseclock.timetable.schedule_import.LoginWebActivity
import courseclock.timetable.schedule_manage.ScheduleManageActivity
import courseclock.timetable.schedule_settings.ScheduleSettingsActivity
import courseclock.timetable.settings.SettingsActivity
import courseclock.timetable.utils.*
import es.dmoral.toasty.Toasty
import splitties.activities.start
import splitties.dimensions.dip
import splitties.snackbar.longSnack
import java.io.IOException
import kotlinx.coroutines.Job
import kotlin.math.roundToInt

class ScheduleActivity : BaseActivity() {

    private val viewModel by viewModels<ScheduleViewModel>()
    private var mAdapter: SchedulePagerAdapter? = null

    private lateinit var ui: ScheduleActivityUI
    private lateinit var bottomSheetBehavior: BottomSheetBehavior<View>

    /**
     * 七天课程数据的观察者登记。initView 会随每次从设置页返回而重跑，重挂前先摘掉旧的，
     * 否则观察者按调用次数线性堆积：课程表每变一次，旧的查询全部重跑、课表被重复刷新 N 遍。
     */
    private var courseObservers:
            List<Pair<LiveData<List<CourseBean>>, Observer<List<CourseBean>>>> = emptyList()

    /** 当前首页初始化任务；重复触发时只保留最后一次，避免并发读库和重复重建页面。 */
    private var initViewJob: Job? = null

    /**
     * 首次启动的「许可与免费声明」还没讲完。
     *
     * 全新安装会同时具备两个"想弹窗"的条件：没有课表（[showImportPrompt]）和没讲过声明
     * （[initIntro]）。这两件事原先互不知情 —— 声明走 `postDelayed(500)`、导入引导走 initView
     * 里的协程，谁先到谁先弹，于是用户先看到「还没有课表」、半秒后才是「关于本软件」，
     * 而后者才是"使用之前就该知道"的那一条。
     *
     * 这里把优先级写成显式状态：声明没讲完，导入引导只登记（[importPromptDeferred]），
     * 由 [finishIntro] 在收尾时补上。顺序由状态决定，不再由两个计时器赛跑决定。
     */
    private var introPending = false

    /** 被首次声明挡下的导入引导（见 [introPending]）：声明一讲完就补弹。 */
    private var importPromptDeferred = false

    /**
     * initView 已确认**一张课表都没有**（全新安装 / 用户删光了），区别于"表还在加载"。
     * [requireTable] 据此把提示分成两种：前者引导去导入/新建，后者请用户稍候。
     */
    private var tableMissing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoredWeek = savedInstanceState?.getInt("visible_week") ?: 0
        restoredTable = savedInstanceState?.getInt("visible_table") ?: -1
        if (getPrefer().getBoolean(Const.KEY_HIDE_NAV_BAR, false)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
        }
        ui = ScheduleActivityUI(this)
        setContentView(ui.root)

        bottomSheetBehavior = BottomSheetBehavior.from(ui.bottomSheet)

        introPending = !getPrefer().getBoolean(Const.KEY_HAS_INTRO, false)
        if (introPending) {
            // 等首帧画完再弹，不写死等待时长："够不够"是个猜出来的数（原来是 postDelayed(500)），
            // 而这里要的只是"别和 setContentView 挤在同一帧"。
            ui.content.post { initIntro() }
        }

        initView()
        // 事件监听器只挂一次：initView 会随设置页返回反复执行，按钮/翻页的注册留在这里，
        // 各点击行为都在事件发生时读 viewModel，与具体是哪张表无关。反复注册的后果是同一
        // 次点击触发 N 遍、翻页监听器堆叠 N 层。
        initEvent()
        initNavView()

        initBottomSheetAction()

        // 周数面板的回传：选一周就切过去。用 fragment result 而不是回调字段 —— 面板在
        // 配置变更后会被重建，回调字段会丢，而结果会重新投递（见 WeekPickerFragment 的说明）。
        supportFragmentManager.setFragmentResultListener(
                WeekPickerFragment.REQUEST_KEY, this) { _, bundle ->
            val week = bundle.getInt(WeekPickerFragment.RESULT_WEEK)
            if (week >= 1 && week <= viewModel.table.maxWeek) {
                viewModel.selectedWeek = week
                ui.viewPager.currentItem = week - 1
            }
        }
    }

    /** 从底部滑出周数面板（设计稿 2）。maxWeek 由 [requireTable] 就绪后传入。 */
    private fun showWeekPicker(maxWeek: Int) {
        WeekPickerFragment.newInstance(maxWeek, viewModel.selectedWeek)
                .show(supportFragmentManager, "weekPicker")
    }

    /**
     * 所有「没有课表就不该发生」的动作的统一闸门。
     *
     * `viewModel.table` 是 lateinit：表还没从库里读出来（冷启动的加载窗口）或一张表都没有
     * （全新安装 / 删光了）时它不存在，直接读必抛 UninitializedPropertyAccessException。
     * 这类入口原先各自裸读 —— 加号加课、顶栏日期行（周数面板）、底部面板的当前周/上课时间/
     * 背景/课程入口、分享导出、抽屉「课程管理」、侧栏表列表的设置与切表 —— 空状态下全都是
     * 一点就崩。
     *
     * 闸门就绪时把 table 交给 [action]，调用方不许再回头读 `viewModel.table`；
     * 未就绪时按 [tableMissing] 给出对应的提示并拦下动作。
     */
    private fun requireTable(action: (TableBean) -> Unit) {
        if (tableMissing) {
            ui.content.longSnack("还没有课表，先导入或新建一张吧~")
            return
        }
        val table = viewModel.tableOrNull()
        if (table == null) {
            ui.content.longSnack("课表还在加载，稍等一下再试~")
            return
        }
        action(table)
    }

    private fun initTheme() {
        // 课表这一屏的文字颜色见 ViewUtils.scheduleTextColor：没设自定义背景图时跟随主题，
        // 因为课表底（ui.bg）在浅色下是纯白、深色下是纯黑，分别需要黑字与白字。
        // 头部三行原先写死 Color.BLACK，五个图标按钮原先继承主题色，都是同一处错的两种表现：
        // 结果就是在深色模式下整排文字与图标全部消失。
        val chromeTextColor = scheduleTextColor(this, viewModel.table)
        // addBtn 故意不在这份名单里：它是右下角品牌色圆底上的"+"，取色是 colorOnPrimary，
        // 跟着课表文字色走会在浅色课表上变成黑底黑字。
        for (view in listOf(ui.titleView, ui.dateView, ui.weekView, ui.weekDayView,
                ui.importBtn, ui.shareBtn, ui.moreBtn)) {
            view.setTextColor(chromeTextColor)
        }
        // 三条杠是矢量图，不是字体字形，只能染色不能 setTextColor。
        ui.navBtn.setColorFilter(chromeTextColor)

        if (viewModel.table.background != "") {
            val x = (ViewUtils.getRealSize(this).x * 0.5).toInt()
            val y = (ViewUtils.getRealSize(this).y * 0.5).toInt()
            // 背景图只解码一次，主背景与侧栏头共用同一份 Bitmap —— 各建各的 Drawable，
            // 因为交叉淡入会改写 Drawable 的 alpha（见 BackgroundImageLoader.attach）。
            //
            // 这里原先是两次独立的 Glide 调用（bg 用 x×y、侧栏头用 0.8 倍），同一张照片被
            // 解码两遍：1080×2400 的机器上约 540×1200 + 432×960 ≈ 4.2 MB 常驻，而它们显示的是
            // 同一张图。侧栏头本来只有屏幕宽度的三分之一，把同一份 Bitmap 交给它去缩放，
            // 观感没有差别，内存直接省掉一半。
            BackgroundImageLoader.loadAsync(this, viewModel.table.background, x, y) { bitmap ->
                // 解码是异步的（12MP 的图要走磁盘），回来时这一屏可能已经结束或销毁：
                // 换了课表、back 掉、旋转都会走到这里。原先由 Glide 的请求生命周期兜住，
                // 现在自己判断 —— 否则会往一个死的 Activity 上贴图和弹 Toast。
                if (isFinishing || isDestroyed) return@loadAsync
                if (bitmap == null) {
                    // 解码不出来时保留上一次的图（初次则是空，露出 content 的纯色背景），
                    // 而不是清成透明把已经显示着的背景也抹掉。
                    Toasty.error(this@ScheduleActivity, "无法检索背景图片，可能是它为某个应用私有所致，可以尝试在文件管理器中将它移动到其他位置，或是选择其它图片", Toasty.LENGTH_LONG).show()
                    return@loadAsync
                }
                BackgroundImageLoader.attach(ui.bg, bitmap, crossfade = true)
                BackgroundImageLoader.attach(ui.navHeaderImage, bitmap, crossfade = true)
            }
        } else {
            // 没有自定义背景图**不再加载任何图片**：主界面背景是纯色（浅色纯白 / 深色纯黑），
            // 由 ScheduleActivityUI 给 content 设的背景色承担。
            // 上游那张 main_background_2020_1.jpg 已随之删除 —— 它来源不明，是本项目里风险最高的
            // 一件美术资源，而"默认背景是纯色"本来就不需要图片，留着它只是因为没人问过
            // "默认背景为什么是一张照片"。
            ui.bg.setImageDrawable(null)
            // 侧边栏头部同理留空，露出抽屉自己的卡片色与那两行字。
            ui.navHeaderImage.setImageDrawable(null)
            // 上一次可能是有背景的、解码还在路上：撤掉它，否则回调回来会把"已经取消掉的自定义
            // 背景"重新贴回来（attach 不看数据源，只看它自己记的那张图）。
            BackgroundImageLoader.cancel(ui.bg)
            BackgroundImageLoader.cancel(ui.navHeaderImage)
        }

        // 这里原本还有第二个设色循环：
        //     for (i in 0 until ui.content.childCount) { ... setTextColor(table.textColor) ... }
        // 它把 ui.content 的直接子 View（日期、周次、星期行、四个图标按钮）全部刷成
        // TableBean.textColor —— 默认是纯黑。initTheme() 明明已经按主题设好了颜色，却被这一遍
        // 覆盖掉，于是深色模式下顶部栏与图标依旧是黑的（实测日期/图标区域像素与 #2A2F3A 背景
        // 同值，只剩三条杠是白的，因为它是 ImageView 两个分支都不匹配）。
        // 同一个规则在两个地方各写一遍就是根因，所以这里直接删除，取色只留 initTheme() 一处。

        // 状态栏图标同样不能用 table.textColor 判断：底色是主题色（浅色纯白 / 深色 #2A2F3A），
        // 不是用户配的背景图配色。用与顶部栏同一个取色函数，深浅就与它们一致了。
        if (ViewUtils.judgeColorIsLight(scheduleTextColor(this, viewModel.table))) {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
            }
        }

    }

    private fun initTableMenu(data: MutableList<TableSelectBean>) {
        val adapter = TableNameAdapter(R.layout.item_table_select_main, data)
        adapter.addChildClickViewIds(R.id.menu_setting)
        adapter.setOnItemChildClickListener { _, view, _ ->
            when (view.id) {
                R.id.menu_setting -> {
                    requireTable { table ->
                        startActivityForResult(Intent(this,
                                ScheduleSettingsActivity::class.java).apply {
                            putExtra("tableData", table)
                        }, Const.REQUEST_CODE_SCHEDULE_SETTING)
                    }
                }
            }
        }
        adapter.setOnItemClickListener { _, _, position ->
            requireTable { table ->
                if (position < data.size && data[position].id != table.id) {
                    launch {
                        viewModel.changeDefaultTable(data[position].id)
                        refreshAfterDefaultTableChanged()
                    }
                }
            }
        }
        ui.rvTableName.adapter = adapter
    }

    /**
     * 默认表换了之后，重载首页并刷新桌面小部件。
     *
     * 切表和导入都会换掉默认表——导入的新表直接接管默认表（见 ImportViewModel.insertTableAsDefault）。
     * 这两条路以前只靠「用户自己切一次表」顺带刷新，导入改成直接接管默认表之后就没有人刷新了，
     * 所以两处必须共用这一件事，而不是各写一遍。
     */
    private suspend fun refreshAfterDefaultTableChanged() {
        initView()
        // 没有默认课表就没有可刷新的内容（initView 那边已经在引导导入了）。
        if (viewModel.getDefaultTable() == null) return
        // 刷新目标一律以平台登记的实例为准：自建的 AppWidgetBean 表可能一行都没有（配置页只在
        // 有多张课表时才写入），拿它当实例清单会漏刷新（日视图早就改成平台口径了）。
        AppWidgetUtils.refreshAllWidgets(applicationContext)
    }

    private fun initBottomSheetAction() {        bottomSheetBehavior.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onSlide(bottomSheet: View, slideOffset: Float) {

            }

            override fun onStateChanged(bottomSheet: View, newState: Int) {
                if (newState == BottomSheetBehavior.STATE_EXPANDED) {
                    ui.weekScrollView.smoothScrollTo(if (viewModel.selectedWeek > 4) (viewModel.selectedWeek - 4) * dip(56) else 0, 0)
                    if (ui.weekToggleGroup.checkedButtonId != viewModel.selectedWeek) {
                        checkWeekSilently(viewModel.selectedWeek)
                    }
                }
            }
        })
        ui.createScheduleBtn.setOnClickListener { createNewTable() }
        ui.manageScheduleBtn.setOnClickListener {
            startActivityForResult(
                    Intent(this, ScheduleManageActivity::class.java), Const.REQUEST_CODE_SCHEDULE_SETTING)
        }
        // 这三个入口都要把**当前课表**带去设置页定位到对应条目：没有课表时定位无从谈起，
        // 统一走 requireTable（空状态下点这几个原先会读 lateinit 必崩）。
        ui.changeWeekBtn.setOnClickListener {
            requireTable { table ->
                startActivityForResult(Intent(this,
                        ScheduleSettingsActivity::class.java).apply {
                    putExtra("tableData", table)
                    putExtra("settingItem", "当前周")
                }, Const.REQUEST_CODE_SCHEDULE_SETTING)
            }
        }
        ui.timeBtn.setOnClickListener {
            requireTable { table ->
                startActivityForResult(Intent(this,
                        ScheduleSettingsActivity::class.java).apply {
                    putExtra("tableData", table)
                    putExtra("settingItem", "上课时间")
                }, Const.REQUEST_CODE_SCHEDULE_SETTING)
            }
        }
        ui.changeBgBtn.setOnClickListener {
            requireTable { table ->
                startActivityForResult(Intent(this,
                        ScheduleSettingsActivity::class.java).apply {
                    putExtra("tableData", table)
                    putExtra("settingItem", "课程表背景")
                }, Const.REQUEST_CODE_SCHEDULE_SETTING)
            }
        }
        // 「捷径 → 上课提醒」：不经过桌面小部件的入口，直接把用户送到设置页的提醒分组。
        // 用普通 startActivity 而不是 startActivityForResult：提醒设置不改变课表数据，
        // 返回时没有什么需要回传给本页的（对比 timeBtn / changeBgBtn 那几个会改课表）。
        ui.remindBtn.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java).apply {
                putExtra(SettingsActivity.EXTRA_SECTION, SettingsActivity.SECTION_REMINDER)
            })
        }
        // 多课表里现在能直接切换默认表，所以这两个入口都要带结果启动：
        // 返回时经 REQUEST_CODE_SCHEDULE_SETTING 分支 initView() 重载，否则主页还是旧表。
        ui.courseBtn.setOnClickListener {
            requireTable { table ->
                startActivityForResult(Intent(this, ScheduleManageActivity::class.java).apply {
                    putExtra("selectedTable", TableSelectBean(
                            id = table.id,
                            background = table.background,
                            tableName = table.tableName,
                            maxWeek = table.maxWeek,
                            nodes = table.nodes,
                            type = table.type
                    ))
                }, Const.REQUEST_CODE_SCHEDULE_SETTING)
            }
        }
    }

    /**
     * 首次启动的「许可与免费声明」，只讲一次（用 [Const.KEY_HAS_INTRO] 标记）。
     *
     * 三件事必须在这里说清楚：上游来源与具体版本、Apache-2.0 授权、完全免费。
     * 之所以单独给一个弹窗而不是塞进「关于」页：这三条是使用之前就该知道的信息，而「关于」页
     * 要用户主动点进去才看得到。
     *
     * 「完全免费」这类内容只在这里完整说一次；关于页只保留署名并顺带提一句，不做宣传。
     *
     * 注意「查看完整许可证」这条路：AlertDialog 的按钮点下去会关掉当前弹窗，所以声明弹窗会先
     * 消失、许可证弹窗接着弹出来，收尾动作必须由 [showLicenseDialog] 自己完成。
     */
    private fun initIntro() {
        MaterialAlertDialogBuilder(this)
                .setTitle(R.string.first_run_title)
                .setMessage(R.string.first_run_body)
                .setCancelable(false)
                .setPositiveButton(R.string.first_run_ok) { _, _ -> finishIntro() }
                .setNeutralButton(R.string.first_run_view_license) { _, _ -> showLicenseDialog() }
                .show()
    }

    /**
     * 声明讲完之后的收尾：记下已经讲过，再决定给用户哪个"下一步"。
     *
     * 判断依据是**此刻有没有课表**：有课表就展开底部面板（导入、添加课程的入口都在那里）；
     * 没有课表就把被声明挡下的导入引导补弹出来 —— 那才是用户此刻唯一能做的事，而"展开面板再压一个
     * 对话框"会让屏幕上同时出现两个下一步。
     */
    private fun finishIntro() {
        getPrefer().edit { putBoolean(Const.KEY_HAS_INTRO, true) }
        introPending = false
        if (importPromptDeferred) {
            importPromptDeferred = false
            showImportPrompt()
        } else {
            showBottomSheetDialog()
        }
    }

    /**
     * Apache-2.0 全文，从 assets/LICENSE 读，可滚动。
     *
     * 把全文随 APK 一起打包是 Apache-2.0 第 4 条的要求（再分发时要附带许可证副本），不是装饰。
     * 读不到时明确告知并指向 NOTICE/LICENSE，不静默给一个空框。
     */
    private fun showLicenseDialog() {
        val text = try {
            assets.open("LICENSE").bufferedReader().use { it.readText() }
        } catch (e: IOException) {
            Log.w("ScheduleActivity", "读取 assets/LICENSE 失败，许可证全文无法显示", e)
            getString(R.string.license_missing)
        }
        val body = TextView(this).apply {
            setText(text)
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(dip(20), dip(12), dip(20), dip(12))
        }
        val scroll = ScrollView(this).apply { addView(body) }
        MaterialAlertDialogBuilder(this)
                .setTitle(R.string.license_title)
                .setView(scroll)
                .setCancelable(false)
                .setPositiveButton(R.string.first_run_ok) { _, _ -> finishIntro() }
                .show()
    }

    override fun onStart() {
        super.onStart()
        ui.dateView.text = CourseUtils.getTodayDate()
    }

    /**
     * 侧栏抽屉四个去处的接线。
     *
     * 抽屉的行是 [ScheduleActivityUI] 自己搭的（NavigationView 的行样式被 Material 定死，
     * 做不出设计稿的胶囊 + 圆角图标底），所以这里给每一行挂点击，不再用
     * setNavigationItemSelectedListener。
     *
     * 每一行都先给一下 [Haptics.tap]：这一屏的点击全都立刻改变界面，按下去应该有回执，
     * 和其它入口保持同一套触感（见 [Haptics]）。
     */
    private fun initNavView() {
        // 「我的课表」就是本页：它已经是当前项（高亮），点它只把抽屉收起来。
        ui.navRowSchedule.setOnClickListener {
            Haptics.tap(ui.navRowSchedule)
            ui.drawerLayout.closeDrawer(GravityCompat.START)
        }

        ui.navRowCourse.setOnClickListener {
            Haptics.tap(ui.navRowCourse)
            // 抽屉随手就能展开，而课表要等 initView 的协程读完库才有（`table` 是 lateinit）。
            // 没就绪/没有课表时统一由 requireTable 拦下并给对应提示，原先那句
            // `postDelayed(360)` 只是把加载窗口掩盖小了，并没有消除它。
            ui.drawerLayout.closeDrawer(GravityCompat.START, false)
            requireTable { table ->
                startActivityForResult(Intent(this, ScheduleManageActivity::class.java).apply {
                    putExtra("selectedTable", TableSelectBean(
                            id = table.id,
                            background = table.background,
                            tableName = table.tableName,
                            maxWeek = table.maxWeek,
                            nodes = table.nodes,
                            type = table.type
                    ))
                }, Const.REQUEST_CODE_SCHEDULE_SETTING)
            }
        }

        ui.navRowSetting.setOnClickListener {
            Haptics.tap(ui.navRowSetting)
            goFromDrawer {
                startActivityForResult(Intent(this, SettingsActivity::class.java),
                        Const.REQUEST_CODE_SCHEDULE_SETTING)
            }
        }

        ui.navRowAbout.setOnClickListener {
            Haptics.tap(ui.navRowAbout)
            goFromDrawer { start<AboutActivity>() }
        }
    }

    /**
     * 从抽屉跳去另一个页面：抽屉**不做收起动画**，目标页面**立刻启动**。
     *
     * 这里原来是 `closeDrawer()` + `drawerLayout.postDelayed({ startActivity... }, 360)`：
     * 写死等 360ms 让抽屉先收完，结果用户先看一遍抽屉回弹、再看一遍 Activity 转场 ——
     * 两次动画串行，像卡了一拍（而且 360 是个估出来的常数，抽屉动画时长一变就不准了）。
     *
     * 另一条路是"两个动画同时跑"，那会让新页面在半路被还没收完的抽屉推一下。
     * 所以这里选第三条：**抽屉干脆不动画**，屏幕上只剩 Activity 这一次转场 ——
     * 没有先后等待，也没有互相打架，还顺手去掉了一个写死的时长。
     */
    private fun goFromDrawer(block: () -> Unit) {
        ui.drawerLayout.closeDrawer(GravityCompat.START, false)
        block()
    }

    /**
     * 新建一张空课表。
     *
     * 底部面板的「新建课表」和侧栏抽屉的「新建课表」是同一个动作，所以抽成一处：
     * 原先这段只写在按钮监听里，抽屉要加同一件事就只能整段复制，两处一旦分叉
     * （改了一处的提示、忘了另一处），用户就会在两个入口看到两种行为。
     */
    private fun createNewTable() {
        val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.setting_schedule_name)
                .setView(R.layout.dialog_edit_text)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.sure, null)
                .create()
        dialog.show()
        val inputLayout = dialog.findViewById<TextInputLayout>(R.id.text_input_layout)
        val editText = dialog.findViewById<TextInputEditText>(R.id.edit_text)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = editText?.text
            if (value.isNullOrBlank()) {
                inputLayout?.error = "名称不能为空哦>_<"
            } else {
                launch {
                    try {
                        // 全新安装是一张表都没有的状态，此时新建的这张会接管默认表 —— 首页必须
                        // 立刻重载，否则用户建完表仍停在「去导入」的引导上，看着像没建成。
                        val hadNoTable = viewModel.getDefaultTable() == null
                        viewModel.addBlankTable(editText.text.toString())
                        Toasty.success(this@ScheduleActivity, "新建成功~").show()
                        if (hadNoTable) initView()
                    } catch (e: Exception) {
                        Toasty.error(this@ScheduleActivity, "操作失败>_<").show()
                    }
                    dialog.dismiss()
                }
            }
        }
        // 建完表这件事从底部面板发起时就先让开，避免对话框压在面板上（原来是同样的顺序）。
        bottomSheetBehavior.state = BottomSheetBehavior.STATE_HIDDEN
    }

    private fun initViewPage(maxWeek: Int, table: TableBean) {
        if (mAdapter == null) {
            mAdapter = SchedulePagerAdapter(maxWeek, supportFragmentManager)
            ui.viewPager.adapter = mAdapter
            // 只保留旧版 ViewPager 的最低邻页缓存。课程数据由共享 Room LiveData 按需观察，
            // 不额外保留两侧页面，减少内存占用和无效视图重绘。
            ui.viewPager.offscreenPageLimit = 1
        }
        mAdapter!!.maxWeek = maxWeek
        mAdapter!!.notifyDataSetChanged()
        val restored = restoredWeek.takeIf { restoredTable == table.id && it in 1..maxWeek }
        restoredWeek = 0
        val target = restored ?: viewModel.currentWeek.coerceIn(1, maxWeek)
        ui.viewPager.setCurrentItem(target - 1, false)
        viewModel.selectedWeek = target
    }

    // 只保留一个已离屏的普通周骨架。当前周含独立高亮，不能混用。
    private var spareWeek: ScheduleUI? = null

    internal fun releaseWeek(page: ScheduleUI) {
        if (!isFinishing && !isDestroyed && page.matches(viewModel.table, viewModel.courseTimes)) {
            spareWeek = page
        }
    }

    internal fun takeWeek(): ScheduleUI? {
        val page = spareWeek ?: return null
        spareWeek = null
        return page.takeIf { it.root.parent == null && it.matches(viewModel.table, viewModel.courseTimes) }
    }

    private var restoredWeek = 0
    private var restoredTable = -1

    override fun onSaveInstanceState(outState: android.os.Bundle) {
        super.onSaveInstanceState(outState)
        if (viewModel.isTableReady() && mAdapter != null) {
            outState.putInt("visible_table", viewModel.table.id)
            outState.putInt("visible_week", ui.viewPager.currentItem + 1)
        }
    }

    private fun initEvent() {
        ui.addBtn.setOnClickListener {
            Haptics.tap(ui.addBtn)
            // 没有课表就没有可加课的表：全新安装点这个 + 号原先直接读 lateinit 必崩。
            requireTable { table ->
                start<AddCourseActivity> {
                    putExtra("tableId", table.id)
                    putExtra("maxWeek", table.maxWeek)
                    putExtra("nodes", table.nodes)
                    putExtra("id", -1)
                }
            }
        }

        ui.moreBtn.setOnClickListener {
            Haptics.tap(ui.moreBtn)
            showBottomSheetDialog()
            //ui.drawerLayout.openDrawer(Gravity.END)
        }

        ui.bottomSheet.setOnClickListener {
            // 点面板空白处 = 收起面板：这是"视图切换"，用轻一档的 tick。
            Haptics.tick(ui.bottomSheet)
            bottomSheetBehavior.state = BottomSheetBehavior.STATE_HIDDEN
        }

        ui.weekToggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                // check() 也会走到这里，而初始化定位、展开面板时对齐当前周都是程序化 check()。
                // 那些不是用户操作，不该震 —— 否则冷启动 1 秒后会凭空震一下。见 suppressWeekTick。
                if (!suppressWeekTick) Haptics.tick(ui.weekToggleGroup)
                ui.viewPager.currentItem = checkedId - 1
            }
        }

        ui.navBtn.setOnClickListener {
            Haptics.tap(ui.navBtn)
            ui.drawerLayout.openDrawer(GravityCompat.START)
        }

        ui.shareBtn.setOnClickListener {
            Haptics.tap(ui.shareBtn)
            // 导出的每一份内容（时间表、课表、课程）都以当前课表为依据：没有课表就没有
            // 可导出的东西，放行这个面板只会让下一步「选导出位置」读 lateinit 必崩。
            requireTable { ExportSettingsFragment().show(supportFragmentManager, null) }
        }

        ui.importBtn.setOnClickListener {
            Haptics.tap(ui.importBtn)
            ImportChooseFragment().show(supportFragmentManager, "importDialog")
        }

        // 顶栏那一行「9月16日 周三 第1周」就是"看第几周 / 换到第几周"的入口（设计稿 2）：
        // 点它从底部滑出周数面板。原来点周几是"跳回当前周"——那件事在面板里点当前周同样一步就成，
        // 而"换到任意一周"在没有面板时无处可去（只能绕到课表设置页里改）。
        for (entry in listOf(ui.dateView, ui.weekView, ui.weekDayView)) {
            entry.setOnClickListener {
                Haptics.tap(entry)
                // 周数面板要按课表的周数建按钮：没有课表就没有可展示的面板。
                requireTable { showWeekPicker(it.maxWeek) }
            }
        }

        ui.viewPager.addOnPageChangeListener(object : ViewPager.OnPageChangeListener {

            override fun onPageSelected(position: Int) {
                viewModel.selectedWeek = position + 1
                if (viewModel.currentWeek > 0) {
                    ui.weekView.text = getString(R.string.schedule_week_number, viewModel.selectedWeek)
                    ui.weekDayView.text =
                            if (viewModel.selectedWeek == viewModel.currentWeek) CourseUtils.getWeekday()
                            else "非本周"
                } else {
                    ui.weekView.text = getString(R.string.schedule_week_number, viewModel.selectedWeek)
                    ui.weekDayView.text = "还没有开学哦"
                }
                // 手指抬起、落点已定的这一帧就给回执（理由见下面 onPageScrollStateChanged 的说明）。
                if (weekPagerDragged) {
                    weekPagerDragged = false
                    Haptics.tick(ui.viewPager)
                }
            }

            override fun onPageScrolled(a: Int, b: Float, c: Int) {

            }

            /**
             * 翻周手势的闸门：只有真被手指拖过才置位。
             *
             * [onPageSelected] 对**程序化**换页同样会响（冷启动定位到当前周、点周数按钮都会），
             * 所以不能无条件在它里面震。点周数按钮那一路由按钮自己给回执，这里只认手势。
             *
             * ## 为什么不在 [ViewPager.SCROLL_STATE_IDLE] 里震
             *
             * 这是一处真实存在的时序缺陷：回执跟着**滚动器的账本**走，而用户看的是**画面**，
             * 两者差了 0.2～0.5 秒。两个原因叠加（均在真机 1220px 宽屏实测）：
             *
             * 1. ViewPager 的落位动画是五次方缓出插值（`t^5`）。一次 620ms 的翻页里，手指抬起后
             *    约 300ms 画面就已经走完 98%，剩下的十几像素肉眼分辨不出 —— 用户这时认为"动画播完了"，
             *    而滚动器还要再跑 300ms 才 `isFinished()`。
             * 2. 滚动器走完到 [ViewPager.SCROLL_STATE_IDLE] 回调之间，还夹着"邻页 Fragment resume +
             *    七天课程装配"的主线程工作，实测又晚约 160ms 才发出 IDLE。
             *
             * 所以回执必须挂在**用户动作落定的那一帧**（[onPageSelected] 正是"落点已定"，与手指抬起
             * 同帧），而不是挂在动画结束的记账回调上。
             *
             * IDLE 在这里只负责落下闸门：拖了但没翻过去（回弹）时 [onPageSelected] 不会响，
             * 闸门必须在这里清掉，否则下一次程序化换页会被误判成手势而多震一下。
             */
            override fun onPageScrollStateChanged(state: Int) {
                when (state) {
                    ViewPager.SCROLL_STATE_DRAGGING -> weekPagerDragged = true
                    ViewPager.SCROLL_STATE_IDLE -> weekPagerDragged = false
                }
            }
        })

    }

    private fun showBottomSheetDialog() {
        bottomSheetBehavior.state = BottomSheetBehavior.STATE_EXPANDED

    }

    /**
     * 拉起教学服务中心的引导式导入。
     *
     * 只负责打开 WebVPN 入口：登录、人机验证、进入课表页面都由用户自己在里面完成，
     * 到了课表页面点右下角按钮就取数入库。首次使用与学期过期都走这一条路。
     */
    private fun startSuesImport() {
        startActivityForResult(Intent(this, LoginWebActivity::class.java).apply {
            putExtra("import_type", Common.TYPE_SUES)
            putExtra("school_name", "上海工程技术大学")
            putExtra("url", Common.SUES_WEBVPN_URL)
        }, Const.REQUEST_CODE_IMPORT)
    }

    /**
     * 没有可用课表时唯一的出口：说清原因并直接去导入。
     *
     * 两种状态共用它 ——「课表一行都没有（用户删光了）」和「课表在、但开学日期还是空的」，
     * 对用户来说是同一件事：现在没有能看的课表。以前只有后者有出口，前者会在拿到 null 之后
     * 于后面的一连串渲染里崩掉。
     *
     * 首次启动时它会让位给 [initIntro]：后者是"使用之前就该知道"的声明，且 `setCancelable(false)`，
     * 两条一起弹就变成用户先读哪条由计时决定（见 [introPending]）。让位时只登记，收尾时补上。
     */
    private fun showImportPrompt() {
        if (introPending) {
            importPromptDeferred = true
            return
        }
        ui.weekView.text = "还没设置开学日期"
        MaterialAlertDialogBuilder(this)
                .setTitle("提示")
                .setMessage("还没有课表。去教学服务中心导入吧：登录后进到课表页面，" +
                        "点一下右下角的按钮就行，学期起止日期会一并从教务系统取回。")
                .setPositiveButton("去导入") { _, _ -> startSuesImport() }
                .setNegativeButton(R.string.cancel, null)
                .show()
    }

    /**
     * 「时间栏作息方案」在设置页可改，而 [ScheduleViewModel.courseTimes] 是 [initView] 时按
     * 当时的设置构建的。设置页还有一条**不返回结果**的入口（捷径 →「上课提醒」），
     * 所以这里比一次"已生效的取值 vs 当前偏好"，真的变了才重建 ——
     * 从那条入口改完回来才不会什么都没发生。null 表示还没建过，交给 onCreate 的 initView。
     */
    private var appliedAxisScheme: String? = null

    /** 用户是否正在用手指左右滑动翻周（见 onPageScrollStateChanged 的说明）。 */
    private var weekPagerDragged = false

    /** 正在程序化 check() 周数按钮：这一下不该发触感回执。 */
    private var suppressWeekTick = false

    /**
     * 程序化选中周数按钮。
     *
     * 与用户点击走同一条 `check()`，靠 [suppressWeekTick] 把"这不是用户操作"标出来：
     * 初始化定位与展开面板时对齐当前周都不该震，否则冷启动 1 秒后会凭空震一下。
     */
    private fun checkWeekSilently(week: Int) {
        suppressWeekTick = true
        ui.weekToggleGroup.check(week)
        suppressWeekTick = false
    }

    private var clockRevision = CourseClock.revision
    private var clockDay = ReminderTime.startOfDayMillis(CourseClock.nowMillis())
    private val clockHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var dateReceiverRegistered = false
    private val dateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshIfDayChanged()
        }
    }
    private val clockRefresh = object : Runnable {
        override fun run() {
            refreshIfDayChanged()
            clockHandler.postDelayed(this, 1000)
        }
    }

    /**
     * 日期或虚拟时钟发生变化时重建课表页（含顶栏周几、当前周与星期轴「今天」高亮）。
     * 普通版不跑 1 秒轮询，改由 [onResume] 与前台动态日期广播触发，兼顾零点切换与零功耗。
     */
    private fun refreshIfDayChanged(): Boolean {
        val day = ReminderTime.startOfDayMillis(CourseClock.nowMillis())
        if (clockRevision != CourseClock.revision || clockDay != day) {
            clockRevision = CourseClock.revision
            clockDay = day
            ui.dateView.text = CourseUtils.getTodayDate()
            initView()
            return true
        }
        return false
    }

    override fun onResume() {
        super.onResume()
        if (!dateReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(dateReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(dateReceiver, filter)
            }
            dateReceiverRegistered = true
        }
        if (CourseClock.controlsAvailable) clockHandler.post(clockRefresh)
        val reloaded = refreshIfDayChanged()
        if (!reloaded && appliedAxisScheme != null && appliedAxisScheme != currentAxisScheme()) {
            initView()
        }
    }

    override fun onPause() {
        if (dateReceiverRegistered) {
            unregisterReceiver(dateReceiver)
            dateReceiverRegistered = false
        }
        clockHandler.removeCallbacks(clockRefresh)
        super.onPause()
    }

    /** 设置里选的时间栏作息方案：空串 = 自动（导入时按占比写进默认分组的那一套）。 */
    private fun currentAxisScheme(): String =
            getPrefer().getString(Const.KEY_TIME_AXIS_SCHEME, "").orEmpty()

    private var observingTables = false

    private fun observeTablesOnce() {
        if (observingTables) return
        observingTables = true
        viewModel.initTableSelectList().observe(this, Observer {
            if (it == null) return@Observer
            val previousSize = viewModel.tableSelectList.size
            viewModel.tableSelectList.clear()
            viewModel.tableSelectList.addAll(it)
            if (ui.rvTableName.adapter == null) {
                initTableMenu(viewModel.tableSelectList)
            } else {
                ui.rvTableName.adapter?.let { target ->
                target.notifyItemRangeRemoved(0, previousSize)
                target.notifyItemRangeInserted(0, viewModel.tableSelectList.size)
            }
            }
        })
    }

    private fun initView() {
        spareWeek = null
        clockRevision = CourseClock.revision
        clockDay = ReminderTime.startOfDayMillis(CourseClock.nowMillis())
        initViewJob?.cancel()
        courseObservers.forEach { (liveData, observer) -> liveData.removeObserver(observer) }
        courseObservers = emptyList()
        initViewJob = launch {
            // 一张课表都没有（用户把课表删光了）时，后面所有初始化都没有依据 ——
            // 直接引导导入并结束，不要拿 null 去渲染界面和列表。
            val loaded = try {
                viewModel.getDefaultTable()
            } catch (e: IllegalStateException) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.e("Schedule", "无法打开课表数据库", e)
                MaterialAlertDialogBuilder(this@ScheduleActivity)
                        .setTitle("无法打开课表")
                        .setMessage("当前版本无法读取课表数据库。原数据已保留，请使用兼容的版本打开，避免清除应用数据。")
                        .setCancelable(false)
                        .setPositiveButton("关闭") { _, _ -> finish() }
                        .show()
                return@launch
            }
            observeTablesOnce()
            val table = loaded ?: run {
                // 记下「没有课表」这一状态：requireTable 据此把提示从「还在加载」换成
                // 「先导入或新建」—— 两种状态对用户是两件不同的事，出口也不同。
                tableMissing = true
                showImportPrompt()
                return@launch
            }
            tableMissing = false
            if (!CourseUtils.validTermDate(table.startDate)) {
                table.startDate = ""
                Toasty.error(this@ScheduleActivity, "开学日期无效，请在课表设置中重新选择日期").show()
            }
            viewModel.table = table
            viewModel.currentWeek = CourseUtils.countWeek(viewModel.table.startDate, viewModel.table.sundayFirst)
            viewModel.selectedWeek = viewModel.currentWeek
            when {
                // 「尚未设置开学日期」和「当前周超出设定周数」是两种状态，提示与出口都必须不同
                viewModel.table.startDate.isBlank() -> {
                    showImportPrompt()
                }
                viewModel.currentWeek > viewModel.table.maxWeek -> {
                    ui.weekView.text = "当前周已超出设定范围"
                    MaterialAlertDialogBuilder(this@ScheduleActivity)
                            .setTitle("提示")
                            .setMessage("当前周已超出这张课表设定的周数范围，学期可能已经结束。" +
                                    "重新导入新课表，或者去设置里修改「当前周」和「开学日期」。")
                            .setPositiveButton("重新导入") { _, _ -> startSuesImport() }
                            .setNeutralButton("打开设置") { _, _ ->
                                startActivityForResult(Intent(this@ScheduleActivity,
                                        ScheduleSettingsActivity::class.java).apply {
                                    putExtra("tableData", viewModel.table)
                                }, Const.REQUEST_CODE_SCHEDULE_SETTING)
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                }
                viewModel.currentWeek > 0 -> {
                    ui.weekView.text = getString(R.string.schedule_week_number, viewModel.currentWeek)
                }
                else -> {
                    ui.weekView.text = "还没有开学哦"
                }
            }

            ui.weekToggleGroup.removeAllViews()
            ui.weekToggleGroup.clearChecked()
            for (i in 1..viewModel.table.maxWeek) {
                ui.weekToggleGroup.addView(ui.createOutlineButton().apply {
                    id = i
                    text = context.getString(courseclock.timetable.R.string.schedule_integer, i)
                    textSize = 12f
                }, dip(48), dip(48))
            }

            ui.weekDayView.text = CourseUtils.getWeekday()

            initTheme()

            viewModel.timeList = viewModel.getTimeList(viewModel.table.timeTable)
            // 时间栏用哪一套作息由设置决定；「自动」按这张课表现在实际的安排重算
            viewModel.courseTimes = CourseTimes.ofPreferred(this@ScheduleActivity, viewModel.timeList,
                    viewModel.getDetailOfTable(viewModel.table.id))
            appliedAxisScheme = currentAxisScheme()

            viewModel.alphaInt = (255 * (viewModel.table.itemAlpha.toFloat() / 100)).roundToInt()

            initViewPage(viewModel.table.maxWeek, viewModel.table)
            checkWeekSilently(ui.viewPager.currentItem + 1)
            ui.weekScrollView.doOnLayout {
                val week = ui.viewPager.currentItem + 1
                ui.weekScrollView.scrollTo(if (week > 4) (week - 4) * dip(56) else 0, 0)
            }

            // 每次只为当前课表保留一组观察者；旧观察者已在 initView 开始时摘除，
            // 避免重载触发重复查询和重复刷新。
            courseObservers = (1..7).map { day ->
                val liveData = viewModel.getRawCourseByDay(day, viewModel.table.id)
                val observer = Observer<List<CourseBean>> { list ->
                    if (list.isNotEmpty() && list[0].tableId != viewModel.table.id) return@Observer
                    viewModel.allCourseList[day - 1].value = list
                }
                liveData.observe(this@ScheduleActivity, observer)
                liveData to observer
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK) {
            when (requestCode) {
                Const.REQUEST_CODE_EXPORT -> {
                    // 用户在系统选择器里按返回 = RESULT_CANCELED，是"不导了"而不是失败，
                    // 静默即可；其余非 OK 结果（选择器异常退出等）才提示重试。
                    if (resultCode != RESULT_CANCELED) {
                        ui.content.longSnack("导出失败了，请检查存储权限，或换一个目录后重试")
                    }
                }
            }
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        when (requestCode) {
            Const.REQUEST_CODE_SCHEDULE_SETTING -> initView()
            Const.REQUEST_CODE_IMPORT -> {
                // 导入的新表已经接管默认表，界面必须跟着重载，否则用户看不到刚导入的课表
                launch { refreshAfterDefaultTableChanged() }
                showBottomSheetDialog()
                showImportSummary(data)
            }
            Const.REQUEST_CODE_EXPORT, Const.REQUEST_CODE_EXPORT_ICS -> {
                val uri = data?.data
                if (uri == null) {
                    Toasty.error(this, "导出失败，未获取到保存位置").show()
                } else {
                    launch { exportSchedule(viewModel, uri, requestCode == Const.REQUEST_CODE_EXPORT_ICS) }
                }
            }
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onBackPressed() {
        when {
            ui.drawerLayout.isDrawerOpen(GravityCompat.START) -> ui.drawerLayout.closeDrawer(GravityCompat.START)
            ui.drawerLayout.isDrawerOpen(GravityCompat.END) -> ui.drawerLayout.closeDrawer(GravityCompat.END)
            bottomSheetBehavior.state == BottomSheetBehavior.STATE_EXPANDED -> bottomSheetBehavior.state = BottomSheetBehavior.STATE_HIDDEN
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        ui.viewPager.clearOnPageChangeListeners()
        ui.weekToggleGroup.clearOnButtonCheckedListeners()
        // 这里原先调 AppWidgetUtils.updateWidget() 想"离开课表页时顺手刷一遍小部件"。
        // 那个入口发的是受保护广播，发不出去（见 AppWidgetUtils.refreshAllWidgets 的说明），
        // 一直是空转；而现在真正改动课表的每条路（加课/删课/切表/导入/改课表设置）自己都会刷新，
        // 所以直接删掉，不再留一个触发不了的动作。
        super.onDestroy()
    }

}

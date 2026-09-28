package courseclock.timetable

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 集合型 RemoteViews 的硬约束：**不许对 AdapterView 调 setOnClickPendingIntent。**
 *
 * RemoteViews$SetOnClickResponse.apply() 内部会调 `AdapterView.setOnClickListener`，那里直接抛
 * `RuntimeException("Don't call setOnClickListener for an AdapterView. You probably want
 * setOnItemClickListener instead")`。要命的是这个异常抛在**宿主**（桌面）的 RemoteViews.apply 阶段：
 *
 * ```
 * W AppWidgetHostView: Error inflating RemoteViews
 * W AppWidgetHostView: java.lang.RuntimeException: Don't call setOnClickListener for an AdapterView...
 *     at android.widget.AdapterView.setOnClickListener(AdapterView.java:820)
 *     at android.widget.RemoteViews$SetOnClickResponse.apply(RemoteViews.java:1952)
 * E Launcher.Widget: widget load error: ...TodayCourseAppWidget
 * ```
 *
 * provider 侧什么都看不到（没有 ActionException），桌面上的表现永远是「载入窗口小部件时出现问题」，
 * 而且每次刷新都会重新抛一遍 —— 只靠日志很难定位（就是这次踩的坑）。
 *
 * 正确做法是集合型的原生机制：容器上 `setPendingIntentTemplate`，列表项根布局上
 * `setOnClickFillInIntent`。这条测试直接按 layout 里的实际控件类型来判，不写死控件 id。
 */
class WidgetAdapterViewClickTest {

    private val moduleDir: File by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "src/main/AndroidManifest.xml").isFile) return@lazy dir
            dir = dir.parentFile
        }
        throw AssertionError("从 ${File("").absolutePath} 向上找不到模块目录（src/main/AndroidManifest.xml）")
    }

    /** layout 里所有属于 AdapterView 家族的控件 id（简单名匹配，够用且不依赖 SDK 反射）。 */
    private fun adapterViewIds(): Map<String, String> {
        val adapterSimpleNames = listOf(
                "ListView", "GridView", "Spinner", "Gallery", "AbsListView", "ExpandableListView",
                "AdapterViewFlipper", "AdapterViewAnimator", "StackView"
        )
        val result = LinkedHashMap<String, String>()
        val tagRegex = Regex("<([A-Za-z_][\\w.]*)\\b([^>]*)>")
        val idRegex = Regex("android:id=\"@\\+id/(\\w+)\"")
        File(moduleDir, "src/main/res/layout").listFiles { f -> f.extension == "xml" }?.forEach { file ->
            val text = file.readText()
            tagRegex.findAll(text).forEach { m ->
                val simpleName = m.groupValues[1].substringAfterLast('.')
                if (adapterSimpleNames.any { it.equals(simpleName, ignoreCase = true) }) {
                    val id = idRegex.find(m.groupValues[2])?.groupValues?.get(1) ?: return@forEach
                    result[id] = "${file.name} 的 <$simpleName>"
                }
            }
        }
        return result
    }

    @Test
    fun `AdapterView 上没有 setOnClickPendingIntent`() {
        val adapterIds = adapterViewIds()
        assertTrue("一个 AdapterView 都没扫到，说明扫描逻辑失效了，这条测试等于没跑", adapterIds.isNotEmpty())

        val offenders = mutableListOf<String>()
        File(moduleDir, "src/main/java").walkTopDown()
                .filter { it.extension == "kt" }
                .forEach { file ->
                    file.readLines().forEachIndexed { index, line ->
                        adapterIds.forEach { (id, where) ->
                            if (line.contains("setOnClickPendingIntent(R.id.$id")) {
                                offenders += "${file.name}:${index + 1} 对 $where（id=$id）设了点击 PendingIntent"
                            }
                        }
                    }
                }
        if (offenders.isNotEmpty()) {
            fail("AdapterView 的点击必须用 setPendingIntentTemplate + setOnClickFillInIntent，" +
                    "否则宿主 apply RemoteViews 时会抛异常、桌面显示「载入窗口小部件时出现问题」：\n" +
                    offenders.joinToString("\n"))
        }
    }

    /**
     * 日视图点击入口的**现契约**：整张卡按下去打开主页（ScheduleActivity）。
     *
     * 这条断言的三段历史：
     * 1. 最初挂 `setPendingIntentTemplate` + `setOnClickFillInIntent`（集合型 RemoteViews
     *    的原生机制，躲开上面 AdapterView 的崩溃）；
     * 2. 第二版全禁 —— 「添加小部件」选择器里点一下被 PendingIntent 吃掉，打开 App
     *    而不是把小部件放上去，整个小部件被迫改成纯展示（当时没有任何办法区分点击来自
     *    桌面还是选择器：RemoteViews 不知道自己在哪）；
     * 3. 现在（第三版）恢复点击。恢复的依据：预览配置是**只写 previewImage、不写
     *    previewLayout**，选择器只显示静态 PNG、不会渲染 provider 发出去的 RemoteViews
     *    （info XML 的说明里也有实测记录）。previewLayout 是 HyperOS 上唯一被实测会用
     *    AppWidgetHostView 托管成真实 RemoteViews 的预览路径，所以它仍是禁区 ——
     *    下面把这一点一并钉进断言：有人往 info 里加 previewLayout 的话，选择器吃点击
     *    的老问题就会回来，这条测试要在提交前拦住它。
     *
     * 断言写成源码扫描：RemoteViews 的挂载发生在宿主侧，Robolectric 看不到效果，只有
     * "代码里必须出现/不许出现哪些调用"是 provider 侧可验证的事实。
     */
    @Test
    fun `日视图点击按契约挂载且预览保持静态`() {
        val utilsFile = File(moduleDir, "src/main/java/courseclock/timetable/utils/AppWidgetUtils.kt")
        val utils = stripComments(utilsFile.readText())
        assertTrue("扫描目标跑偏了：${utilsFile.name} 里找不到日视图的 setRemoteAdapter(R.id.lv_course",
                utils.contains("setRemoteAdapter(R.id.lv_course"))
        // 根面板 + 列表模板，两层缺一就有一块点不进去：列表（AdapterView）自己吃触摸，
        // 根面板的点击盖不到它；反过来模板也只对列表区域生效。
        assertTrue("日视图根面板必须挂点击（表头/内边距区域的入口）",
                utils.contains("setOnClickPendingIntent(R.id.rl_panel"))
        assertTrue("日视图列表必须挂模板（课程区域的入口，AdapterView 只能这么挂）",
                utils.contains("setPendingIntentTemplate(R.id.lv_course"))
        assertTrue("点击必须指向桌面入口 ScheduleActivity（与图标同一条任务栈路径）",
                utils.contains("ScheduleActivity::class.java"))

        val serviceFile = File(moduleDir,
                "src/main/java/courseclock/timetable/today_appwidget/TodayColorfulService.kt")
        val service = stripComments(serviceFile.readText())
        assertTrue("扫描目标跑偏了：${serviceFile.name} 里找不到 item_schedule_widget",
                service.contains("R.layout.item_schedule_widget"))
        assertTrue("行根布局必须挂 fillIn（没有它模板不生效、行不是可点项）",
                service.contains("setOnClickFillInIntent(R.id.ll_contentPanel"))

        // 周视图保持纯展示：格子是整周课表，点进去落到"今天"反而突兀（见 AppWidgetUtils
        // 里周视图刷新处的说明）。
        assertTrue("周视图仍是纯展示，不该挂点击入口",
                !utils.contains("setOnClickPendingIntent(R.id.lv_schedule"))

        // 选择器安全的根基：两个日视图 provider 都只写 previewImage、不写 previewLayout。
        for (infoName in listOf("today_course_app_widget_info.xml",
                "small_today_course_app_widget_info.xml")) {
            val info = File(moduleDir, "src/main/res/xml/$infoName")
            assertTrue("扫描目标跑偏了：找不到 $infoName", info.isFile)
            val text = stripComments(info.readText())
            assertTrue("$infoName 必须声明 previewImage（选择器静态预览的来源）",
                    text.contains("android:previewImage="))
            assertTrue("$infoName 不许声明 previewLayout：HyperOS 详情页会把它托管成真实" +
                    "RemoteViews 并挂「打开本应用」的点击，选择器吃点击的老问题会因此回来",
                    !text.contains("android:previewLayout"))
        }
    }

    /**
     * 剥掉行注释与块注释再比对（Kotlin 的 // 与 /\*\*，以及 XML 的 <!-- -->）。
     *
     * 必须剥：生产代码的注释里**故意**写着这些反面写法（info XML 的说明整段在讲
     * "为什么不声明 previewLayout"），不剥就会拿说明文字把自己绊倒 —— 同一个坑
     * `ReminderTimelinessGuardTest` 已经踩过一次，那里也是先剥注释再比对。
     */
    private fun stripComments(source: String): String =
            source.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
                    .replace(Regex("//[^\n]*"), "")
                    .replace(Regex("<!--[\\s\\S]*?-->"), "")
}

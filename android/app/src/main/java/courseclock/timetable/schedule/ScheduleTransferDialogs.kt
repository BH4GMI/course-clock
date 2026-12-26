package courseclock.timetable.schedule

import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.app.ShareCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import courseclock.timetable.R
import courseclock.timetable.utils.Const
import courseclock.timetable.utils.ViewUtils
import es.dmoral.toasty.Toasty
import kotlinx.coroutines.CancellationException
import splitties.dimensions.dip
import splitties.resources.styledDimenPxSize

internal fun ScheduleActivity.showImportSummary(data: Intent?) {
    MaterialAlertDialogBuilder(this)
            .setTitle("温馨提示")
            .setView(AppCompatTextView(this).apply {
                text = ViewUtils.getHtmlSpannedString(unscheduledNotice(data) +
                        "记得<b><font color='#fa6278'>仔细检查</font></b>有没有少课、课程信息对不对哦，不要到时候<b><font color='#fa6278'>一不小心就翘课</font></b>啦<br>解析算法不是100%可靠的哦<br>但会朝这个方向努力")
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                val space = styledDimenPxSize(androidx.appcompat.R.attr.dialogPreferredPadding)
                setPadding(space, dip(8), space, 0)
            })
            .setCancelable(false)
            .setPositiveButton("我知道啦", null)
            .show()
}

internal suspend fun ScheduleActivity.exportSchedule(model: ScheduleViewModel, uri: Uri, calendar: Boolean) {
    val skipped = try {
        if (calendar) model.exportICS(uri) else {
            model.exportData(uri)
            emptyList()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Toasty.error(this, "导出失败>_<${e.message}").show()
        return
    }
    if (isFinishing || isDestroyed) return
    val title = if (calendar) "分享日历文件" else "分享课程文件"
    if (skipped.isEmpty()) {
        showShareDialog(title, uri)
    } else {
        MaterialAlertDialogBuilder(this)
                .setTitle("有课程没有写入日历")
                .setMessage("这些课程的时间数据有问题（或不在学期周范围内），没能写入：\n" +
                        skipped.joinToString("、") + "\n\n其余课程已正常导出。")
                .setPositiveButton("知道了") { _, _ -> showShareDialog(title, uri) }
                .setCancelable(false)
                .show()
    }
}

/**
 * 导入结果里「教务系统还没排课、因此没进课表」的课程提示；没有这种课时返回空串。
 *
 * 真实数据里确实有这种课（军训、军事理论、大学物理实验A 上下）：接口 `scheduleText`
 * 的四个字段全是 null，学校还没给它们排时间。**这不是解析失败，但用户会以为少了课**，
 * 所以导入完立刻点名说清楚，而不是让人自己对着教务系统数。
 */
private fun unscheduledNotice(data: Intent?): String {
    val names = data?.getStringArrayListExtra(Const.EXTRA_UNSCHEDULED_COURSES).orEmpty()
    if (names.isEmpty()) return ""
    return "以下 ${names.size} 门课在教务系统里<b>还没有排上课时间</b>，不会出现在课表里：<br>" +
            "<b><font color='#fa6278'>${names.joinToString("、")}</font></b><br><br>"
}

private fun ScheduleActivity.showShareDialog(title: String, uri: Uri) {
    MaterialAlertDialogBuilder(this)
            .setTitle("分享")
            .setMessage("成功导出至你指定的路径啦，是否还要分享出去呢？")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("分享") { _, _ ->
                val shareIntent = ShareCompat.IntentBuilder.from(this)
                        .setChooserTitle(title)
                        .setStream(uri)
                        .setType("*/*")
                        .createChooserIntent()
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(shareIntent)
            }
            // 不再 setCancelable(false)：文件**已经导出成功**了，这个框只是在问"还要不要顺手
            // 分享"。用户点遮罩或按返回手势就是"不用了"，把它锁住只会让人以为卡死。
            .show()
}

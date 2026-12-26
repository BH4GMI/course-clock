package courseclock.timetable.schedule_import

/** 课表页路径。 */
internal const val SUES_COURSE_TABLE_PATH = "/student/for-std/course-table"

/** 教学服务中心（jxfw）的 SSO 入口：从服务门户点「教学服务信息系统」走的就是它，免二次登录。 */
internal const val SUES_SSO_PATH = "/student/sso/login"

/** 教学服务中心在 WebVPN 下的地址形态：/https/<主机编码>/student/… */
internal val SUES_JXFW_URL = Regex("""/https/[0-9a-f]+/student/""")

internal fun suesOrigin(url: String): String =
        Regex("""^https?://[^/]+""").find(url)?.value.orEmpty()

internal fun suesAbsolute(origin: String, href: String?): String? {
    if (href.isNullOrBlank()) return null
    return if (href.startsWith("http")) href else origin + href
}

/** 两个地址是不是同一个页面。只忽略末尾斜杠，避免把「跳走后的新页面」误判成原页面。 */
internal fun suesSamePage(probed: String?, current: String?): Boolean {
    if (probed.isNullOrEmpty() || current.isNullOrEmpty()) return false
    return probed.trimEnd('/') == current.trimEnd('/')
}

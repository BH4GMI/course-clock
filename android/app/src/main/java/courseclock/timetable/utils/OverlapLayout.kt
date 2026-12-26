package courseclock.timetable.utils

/**
 * 同日冲突课程的层叠排版：高优先级在上、同优先级长课垫底、被完全遮挡的课程隐藏。
 *
 * 1. Z 轴顺序（上层优先）：[Input.priority] 越小越靠上（本周正常 < 本周免听 < 非本周正常 < 非本周免听）；
 *    同优先级下高度越小（短课）越靠上，长课垫底；高度相同时保持原始顺序（先到的在上）。
 * 2. 完全遮挡判定：若某门课的纵向区间 `[top, bottom)` 被所有位于它上方的可见课程区间并集完全覆盖
 *    （例如两节同时间课程冲突），则该课标记为 [Placed.hidden] = true（不绘制、不抢点击，避免半透明叠字）。
 * 3. 部分遮挡：底层课程未被完全覆盖时（例如 1~10 节长课垫在 3~4 节短课下面），底层卡片的圆角背景与边框保持完整
 *    （覆盖重叠显示），同时记录相对自身顶部的被遮挡纵向区间 [Placed.occludedLocalRanges]，绘制时仅对文字层裁剪该区域，
 *    避免文字透出叠字。
 */
object OverlapLayout {

    /** 半开纵向区间 `[top, bottom)`，单位为像素。 */
    data class VerticalRange(val top: Int, val bottom: Int) {
        val height: Int get() = (bottom - top).coerceAtLeast(0)
    }

    data class Input<T>(
            val item: T,
            val priority: Int,
            val top: Int,
            val height: Int
    ) {
        val bottom: Int get() = top + height
    }

    data class Placed<T>(
            val item: T,
            val top: Int,
            val height: Int,
            /** true 表示被上层课程完全覆盖，应隐藏。 */
            val hidden: Boolean,
            /** 相对自身顶部 `[0, height)` 被上层可见课程遮挡的区间（已合并、升序）。 */
            val occludedLocalRanges: List<VerticalRange>,
            /** 归属到本课的隐藏重叠课程数量（用于周视图小部件「另有N门」）。 */
            val hiddenOverlapCount: Int
    ) {
        val bottom: Int get() = top + height
    }

    /**
     * 返回按绘制顺序（**从底层到顶层**）排列的 [Placed] 列表，可直接按顺序 `addView` 进 `FrameLayout`。
     */
    fun <T> layout(inputs: List<Input<T>>): List<Placed<T>> {
        if (inputs.isEmpty()) return emptyList()

        // 顶层优先：priority 升序，其次 height 升序（短课在上、长课垫底），相等保持输入顺序。
        val topToBottom = inputs.sortedWith(compareBy<Input<T>> { it.priority }.thenBy { it.height })

        val visibleAbove = ArrayList<Input<T>>()
        val hiddenCounts = IntArray(topToBottom.size)
        val visibleIndices = ArrayList<Int>()
        val resultsTopToBottom = arrayOfNulls<Placed<T>>(topToBottom.size)

        for ((index, current) in topToBottom.withIndex()) {
            val occludedGlobal = mergeClippedRanges(current.top, current.bottom, visibleAbove)
            val isCovered = current.height <= 0 ||
                    (occludedGlobal.size == 1 &&
                            occludedGlobal[0].top <= current.top &&
                            occludedGlobal[0].bottom >= current.bottom)

            if (isCovered) {
                // 把这门被完全遮挡的课归属给最上层与之相交的可见课程（用于小部件「另有N门」）。
                val ownerIdx = visibleIndices.firstOrNull { idx ->
                    val v = topToBottom[idx]
                    v.top < current.bottom && current.top < v.bottom
                }
                if (ownerIdx != null) {
                    hiddenCounts[ownerIdx]++
                }
                resultsTopToBottom[index] = Placed(
                        item = current.item,
                        top = current.top,
                        height = current.height,
                        hidden = true,
                        occludedLocalRanges = emptyList(),
                        hiddenOverlapCount = 0
                )
            } else {
                val localOccluded = occludedGlobal.map {
                    VerticalRange(it.top - current.top, it.bottom - current.top)
                }
                visibleAbove.add(current)
                visibleIndices.add(index)
                resultsTopToBottom[index] = Placed(
                        item = current.item,
                        top = current.top,
                        height = current.height,
                        hidden = false,
                        occludedLocalRanges = localOccluded,
                        hiddenOverlapCount = 0
                )
            }
        }

        // 回填归属到各可见课的隐藏重叠计数，并反转为底→顶绘制顺序。
        val bottomToTop = ArrayList<Placed<T>>(topToBottom.size)
        for (i in topToBottom.indices.reversed()) {
            val placed = resultsTopToBottom[i]!!
            val count = hiddenCounts[i]
            bottomToTop.add(if (count > 0) placed.copy(hiddenOverlapCount = count) else placed)
        }
        return bottomToTop
    }

    /**
     * 找出控件 `[0, totalHeight)` 中适合锚定文字的未遮挡纵向区间：
     * - 当 [minHeight] > 0 时，优先返回第一段高度 `>= minHeight` 的可见区间；若所有可见区间都不足 [minHeight]
     *   （例如顶部只剩错峰留下的窄缝），则回退到高度最大的可见区间，避免文字在窄缝内被裁切殆尽而下方大片留白。
     * - 当 [minHeight] <= 0 时，直接返回第一段可见区间。
     */
    fun firstVisibleSegment(
            totalHeight: Int,
            occludedLocalRanges: List<VerticalRange>,
            minHeight: Int = 0
    ): VerticalRange {
        if (totalHeight <= 0 || occludedLocalRanges.isEmpty()) {
            return VerticalRange(0, totalHeight.coerceAtLeast(0))
        }
        val segments = ArrayList<VerticalRange>()
        var cursor = 0
        for (range in occludedLocalRanges) {
            if (range.bottom <= cursor) continue
            if (range.top > cursor) {
                val end = range.top.coerceAtMost(totalHeight)
                if (end > cursor) {
                    segments.add(VerticalRange(cursor, end))
                }
            }
            cursor = range.bottom.coerceAtLeast(cursor)
            if (cursor >= totalHeight) break
        }
        if (cursor < totalHeight) {
            segments.add(VerticalRange(cursor, totalHeight))
        }
        if (segments.isEmpty()) {
            return VerticalRange(0, totalHeight)
        }
        if (minHeight <= 0) {
            return segments[0]
        }
        return segments.firstOrNull { it.height >= minHeight }
                ?: segments.maxByOrNull { it.height }!!
    }

    private fun <T> mergeClippedRanges(
            top: Int,
            bottom: Int,
            uppers: List<Input<T>>
    ): List<VerticalRange> {
        if (bottom <= top || uppers.isEmpty()) return emptyList()
        val clipped = ArrayList<VerticalRange>()
        for (u in uppers) {
            val s = maxOf(top, u.top)
            val e = minOf(bottom, u.bottom)
            if (e > s) {
                clipped.add(VerticalRange(s, e))
            }
        }
        if (clipped.isEmpty()) return emptyList()
        clipped.sortBy { it.top }
        val merged = ArrayList<VerticalRange>(clipped.size)
        var cur = clipped[0]
        for (i in 1 until clipped.size) {
            val next = clipped[i]
            if (next.top <= cur.bottom) {
                cur = VerticalRange(cur.top, maxOf(cur.bottom, next.bottom))
            } else {
                merged.add(cur)
                cur = next
            }
        }
        merged.add(cur)
        return merged
    }
}

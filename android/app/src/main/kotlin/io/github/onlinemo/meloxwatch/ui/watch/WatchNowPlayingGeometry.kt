package io.github.onlinemo.meloxwatch.ui.watch

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

internal data class HeroText(val top: Float, val width: Float, val height: Float)
internal data class HeroTextMeasurement(val height: Float, val baseline: Float, val lineBaseline: Float,
    val inkTop: Float, val inkBottom: Float)
internal data class HeroArtwork(val top: Float, val size: Float)
internal data class HeroControl(val left: Float, val top: Float, val size: Float,
    val visualSize: Float, val visualOffsetX: Float = 0f, val visualOffsetY: Float = 0f)
internal data class HeroTransport(val previous: HeroControl, val center: HeroControl, val next: HeroControl)

internal data class WatchPageMargins(val horizontalDp: Float, val verticalDp: Float)

/** App margins reserve a usable scrolling lane; they never resize the physical screen. */
internal fun watchPageMargins(width: Float, height: Float, horizontal: Float, vertical: Float): WatchPageMargins {
    if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return WatchPageMargins(0f, 0f)
    fun applied(request: Float, dimension: Float, minimum: Float): Float {
        if (!request.isFinite()) return 0f
        val room = (dimension - minOf(minimum, dimension)) / 2f
        return request.coerceIn(0f, 24f).coerceAtMost(room)
    }
    return WatchPageMargins(applied(horizontal, width, 96f), applied(vertical, height, 104f))
}

/** 各位置和尺寸以 dp 表示，原点为去除系统 inset 和应用 margin 后的 viewport 左上角。 */
internal data class NowPlayingGeometry(
    val centerX: Float,
    val menuLeft: Float,
    val menuTop: Float,
    val transportTop: Float,
    val transportWidth: Float,
    val centerSize: Float,
    val title: HeroText,
    val artist: HeroText?,
    val artwork: HeroArtwork?,
    val referenceTransport: HeroTransport? = null,
)

/** 最终稿的可见圆盘与触区分别定位；窗口、字形或缩放容不下时交给完整滚动路径。 */
internal fun referenceNowPlayingGeometry(
    width: Float, height: Float, windowWidth: Float, windowHeight: Float, leftInset: Float, topInset: Float,
    round: Boolean, titleHeight: Float, artistHeight: Float?, spacingScale: Float, fontScale: Float = 1f,
    titleMeasurement: HeroTextMeasurement? = null, artistMeasurement: HeroTextMeasurement? = null,
): NowPlayingGeometry? {
    if (listOf(width, height, windowWidth, windowHeight, leftInset, topInset, titleHeight, spacingScale, fontScale)
            .any { !it.isFinite() } || artistHeight?.isFinite() == false ||
        width < 176f || height < 176f || windowWidth <= 0f || windowHeight <= 0f || leftInset < 0f || topInset < 0f ||
        titleHeight < 1f || artistHeight != null && artistHeight < 1f ||
        abs(spacingScale - 1f) > 0.01f || abs(fontScale - 1f) > 0.01f) return null
    for ((measurement, height) in listOf(titleMeasurement to titleHeight, artistMeasurement to artistHeight)) {
        if (measurement != null && (height == null || abs(measurement.height - height) > 0.01f ||
            listOf(measurement.height, measurement.baseline, measurement.lineBaseline,
                measurement.inkTop, measurement.inkBottom).any { !it.isFinite() } ||
            measurement.inkTop > measurement.inkBottom)) return null
    }
    val diameter = minOf(windowWidth, windowHeight)
    if (round && (abs(width - windowWidth) > 0.5f || abs(height - windowHeight) > 0.5f ||
            leftInset > 0.5f || topInset > 0.5f || abs(windowWidth - windowHeight) > 0.5f)) return null
    val w = if (round) diameter else width
    val h = if (round) diameter else height
    if (round && w < 192f) return null
    val cx = if (round) windowWidth / 2f - leftInset else width / 2f
    val cy = if (round) windowHeight / 2f - topInset else height / 2f
    val originY = if (round) cy - h / 2f else 0f
    val art = kotlin.math.round(if (round) maxOf(56f, minOf(140f, 0.729f * w - 84f, w - 148f))
        else maxOf(56f, minOf(150f, maxOf(minOf(w * 0.4615f, h - 152f), minOf(w - 40f, h - 166f)))))
    val artTop = originY + kotlin.math.round(if (round) 46f + maxOf(0f, (w - 148f - art) / 2f)
        else {
            val top = if (art > w - 111f) 58f else 44f
            top + maxOf(0f, (h - 60f - top - (art + 47.5f)) / 2f)
        })
    val preferredTitleTop = artTop + art + if (artistHeight == null) (if (round) 12f else 18f) else (if (round) 5f else 10f)
    val artistLineTop = artTop + art + if (round) 24.5f else 30.5f
    // A fixed CSS line box has a font baseline, not a fallback paragraph's geometric center.
    // Keep that baseline while reserving the complete unclipped frame and its actual glyph ink.
    val titleTop = preferredTitleTop + (titleMeasurement?.let { it.lineBaseline - it.baseline }
        ?: ((19.5f - titleHeight) / 2f))
    val artistTop = artistLineTop + (artistMeasurement?.let { it.lineBaseline - it.baseline } ?: 0f)
    val titleInkTop = titleTop + (titleMeasurement?.inkTop ?: 0f)
    val titleInkBottom = titleTop + (titleMeasurement?.inkBottom ?: titleHeight)
    val artistInkTop = artistTop + (artistMeasurement?.inkTop ?: 0f)
    val inkGap = if (titleMeasurement != null && artistMeasurement != null) 0.5f else 0f
    if (titleInkTop < artTop + art + 0.5f ||
        artistHeight != null && titleInkBottom + inkGap > artistInkTop) return null
    val primary = HeroControl(cx - 28f, originY + h - (if (round) 64f else 59f), 56f, 46f,
        visualOffsetY = if (round) 3f else 0f)
    val sideBottom = if (round) maxOf(28f, kotlin.math.ceil(w / 2f - 17f -
        sqrt(maxOf(0f, (w / 2f - 27.2f) * (w / 2f - 27.2f) - 2809f)))) else 13f
    val sideVisual = if (round) 34f else 36f
    val sideCenterY = originY + h - sideBottom - sideVisual / 2f
    val previous = HeroControl(if (round) cx - 53f + 2.5f - 24f else 9f,
        sideCenterY - 24f - (if (round) 4f else 0f), 48f, sideVisual,
        visualOffsetX = if (round) -2.5f else 0f, visualOffsetY = if (round) 4f else 0f)
    val next = previous.copy(left = if (round) cx + 53f - 2.5f - 24f else width - 57f,
        visualOffsetX = -previous.visualOffsetX)
    val controls = listOf(previous, primary, next)
    val radius = diameter / 2f - 8f
    for (control in controls) {
        val half = control.size / 2f
        val x = control.left + half
        val y = control.top + half
        if (control.left < 0f || control.top < 0f || control.left + control.size > width ||
            control.top + control.size > height || round && hypot(x - cx, y - cy) + half > radius + 0.01f) return null
    }
    for (a in controls.indices) for (b in a + 1 until controls.size) {
        val first = controls[a]
        val second = controls[b]
        if (hypot(first.left + first.size / 2f - second.left - second.size / 2f,
                first.top + first.size / 2f - second.top - second.size / 2f) < (first.size + second.size) / 2f) return null
    }
    val lastTextBottom = maxOf(titleInkBottom,
        artistHeight?.let { artistTop + (artistMeasurement?.inkBottom ?: it) } ?: 0f)
    if (artTop < 0f || artTop + art > height || cx - art / 2f < 0f || cx + art / 2f > width ||
        lastTextBottom > primary.top + (primary.size - primary.visualSize) / 2f + primary.visualOffsetY - 2f) return null
    val titleWidth = minOf(width, w - if (round) 60f else 24f)
    val artistWidth = minOf(width, w - if (round) 76f else 24f)
    if (cx - titleWidth / 2f < 0f || cx + titleWidth / 2f > width || titleTop < 0f || titleTop + titleHeight > height ||
        artistHeight != null && (cx - artistWidth / 2f < 0f || cx + artistWidth / 2f > width ||
            artistTop < 0f || artistTop + artistHeight > height)) return null
    val menuDisc = if (round) 32f else 34f
    val menuLeft = if (round) cx - w / 2f + w * 0.1355f + 4f - (48f - menuDisc) / 2f + 3.5f else 8.5f
    val menuTop = if (round) originY + w * 0.1575f + 2.8f - (48f - menuDisc) / 2f - 6.5f else 11.5f
    return NowPlayingGeometry(cx, menuLeft, menuTop, primary.top, width, primary.size,
        HeroText(titleTop, titleWidth, titleHeight), artistHeight?.let { HeroText(artistTop, artistWidth, it) },
        HeroArtwork(artTop, art), HeroTransport(previous, primary, next))
}

/**
 * 使用调用方通过 TextMeasurer 得到的当前字形高度，安排一屏的菜单、文字及独立圆形控制。
 *
 * 输入及输出均为 dp；[width]/[height] 是当前可见窗口，物理圆仍由 [windowWidth]/[windowHeight]
 * 和 [leftInset]/[topInset] 决定，输入法缩窗不能改变它。方屏保留矩形边角。
 * 无法保留完整触区、曲名及艺人时返回 null，由页面提供完整滚动路径，不缩小文字或控制。
 */
internal fun nowPlayingGeometry(
    width: Float,
    height: Float,
    windowWidth: Float,
    windowHeight: Float,
    leftInset: Float,
    topInset: Float,
    round: Boolean,
    titleHeight: Float,
    artistHeight: Float?,
    spacingScale: Float = 1f,
): NowPlayingGeometry? {
    val dimensions = listOf(width, height, windowWidth, windowHeight, leftInset, topInset, titleHeight)
    if (dimensions.any { !it.isFinite() } || artistHeight?.isFinite() == false ||
        width <= 0f || height < 48f || windowWidth <= 0f || windowHeight <= 0f ||
        leftInset < 0f || topInset < 0f || titleHeight <= 0f || (artistHeight != null && artistHeight <= 0f) ||
        !spacingScale.isFinite() || spacingScale !in 0.85f..1.2f) return null

    val centerX = if (round) windowWidth / 2f - leftInset else width / 2f
    val centerY = if (round) windowHeight / 2f - topInset else height / 2f
    val radius = minOf(windowWidth, windowHeight) / 2f - maxOf(8f, 8f * spacingScale)
    val innerRadius = radius - maxOf(1f, spacingScale)
    val centerSize = maxOf(48f, (if (width >= 208f) 64f else 56f) * spacingScale)
    val controlGap = 8f * spacingScale
    val clearance = maxOf(6f, 6f * spacingScale)
    val textGap = 2f * spacingScale
    val edgeSpacing = 12f * spacingScale
    val sideDistance = centerSize / 2f + controlGap + 24f
    val transportWidth = 96f + centerSize + controlGap * 2f
    if (width < transportWidth || (round && innerRadius <= 24f)) return null
    // A finite extreme value can still lose a 48dp separation in Float coordinates.
    if (centerX + sideDistance == centerX || centerX - sideDistance == centerX) return null
    // Even before the round edge and menu are considered, these regions must fit without
    // overlap. Let the scrolling page retain large text rather than discard the artist.
    if (titleHeight + (artistHeight ?: 0f) + centerSize + controlGap > height) return null

    fun containsCircle(x: Float, y: Float, size: Float): Boolean {
        val half = size / 2f
        if (x - half < 0f || x + half > width || y - half < 0f || y + half > height) return false
        return !round || hypot(x - centerX, y - centerY) + half <= radius
    }

    fun containsRectangle(left: Float, top: Float, rectangleWidth: Float, rectangleHeight: Float): Boolean {
        if (left < 0f || top < 0f || left + rectangleWidth > width || top + rectangleHeight > height) return false
        if (!round) return true
        val farthestX = maxOf(abs(left - centerX), abs(left + rectangleWidth - centerX))
        val farthestY = maxOf(abs(top - centerY), abs(top + rectangleHeight - centerY))
        return hypot(farthestX, farthestY) <= radius
    }

    // 48dp 菜单比 Swift 参考的大；沿左上圆边内移，不能占掉整条封面行。
    val menuRoom = innerRadius - 24f
    val preferredTransportCenter = if (round) {
        val sideRoom = radius - 24f
        if (sideDistance > sideRoom) return null
        val verticalRoom = minOf(sqrt(sideRoom.toDouble() * sideRoom - sideDistance.toDouble() * sideDistance).toFloat(),
            radius - centerSize / 2f)
        minOf(centerY + verticalRoom - textGap, height - centerSize / 2f - edgeSpacing)
    } else height - centerSize / 2f - edgeSpacing

    // A small round window can retain both text rows by moving the menu nearer the top and
    // the controls to the center. These six fixed placements keep layout work bounded.
    val menuFractions = if (round) listOf(0.75f, 0.64f, 0.44f) else listOf(0f)
    val transportCenters = listOf(preferredTransportCenter, centerY).distinct()
    var fallback: NowPlayingGeometry? = null
    for (menuFraction in menuFractions) {
        for (transportCenter in transportCenters) {
            val menuHorizontal = if (round) menuRoom * menuFraction else 0f
            val menuVertical = if (round) {
                sqrt(menuRoom.toDouble() * menuRoom - menuHorizontal.toDouble() * menuHorizontal).toFloat()
            } else 0f
            val menuCenterX = if (round) (centerX - menuHorizontal).coerceIn(24f, width - 24f) else 24f + edgeSpacing
            val menuCenterY = if (round) (centerY - menuVertical).coerceIn(24f, height - 24f) else 24f + edgeSpacing
            if (!containsCircle(menuCenterX, menuCenterY, 48f)) continue

            fun separatedFromMenu(left: Float, top: Float, rectangleWidth: Float, rectangleHeight: Float): Boolean {
                val nearestX = menuCenterX.coerceIn(left, left + rectangleWidth)
                val nearestY = menuCenterY.coerceIn(top, top + rectangleHeight)
                return hypot(menuCenterX - nearestX, menuCenterY - nearestY) >= 24f + clearance
            }

            fun textSlot(top: Float, textHeight: Float): HeroText? {
                if (top < 0f || top + textHeight > height) return null
                val available = if (round) {
                    val farthestY = maxOf(abs(top - centerY), abs(top + textHeight - centerY))
                    if (farthestY >= innerRadius) return null
                    minOf(width * 0.78f,
                        (2.0 * sqrt(innerRadius.toDouble() * innerRadius - farthestY.toDouble() * farthestY)).toFloat())
                } else width - edgeSpacing * 2f
                val textWidth = minOf(available, 2f * minOf(centerX, width - centerX))
                val left = centerX - textWidth / 2f
                if (textWidth < 48f || !containsRectangle(left, top, textWidth, textHeight) ||
                    !separatedFromMenu(left, top, textWidth, textHeight)) return null
                return HeroText(top, textWidth, textHeight)
            }

            // 逐个检查实际圆形热区；三键整行的空白外角不构成触区。
            val controlsFit = listOf(centerX to centerSize, centerX - sideDistance to 48f, centerX + sideDistance to 48f)
                .all { (x, size) ->
                    containsCircle(x, transportCenter, size) &&
                        hypot(x - menuCenterX, transportCenter - menuCenterY) >= 24f + size / 2f + clearance
                }
            if (!controlsFit) continue

            val transportTop = transportCenter - centerSize / 2f
            val transportBottom = transportCenter + centerSize / 2f
            val combinedTop = transportTop - clearance - titleHeight - (artistHeight?.let { it + textGap } ?: 0f)
            val combinedTitle = textSlot(combinedTop, titleHeight)
            val combinedArtist = artistHeight?.let { textSlot(combinedTop + titleHeight + textGap, it) }
            val title: HeroText
            val artist: HeroText?
            if (combinedTitle != null && (artistHeight == null || combinedArtist != null)) {
                title = combinedTitle
                artist = combinedArtist
            } else {
                val titleBeforeControls = textSlot(transportTop - clearance - titleHeight, titleHeight)
                if (titleBeforeControls != null) {
                    title = titleBeforeControls
                    artist = artistHeight?.let { textSlot(transportBottom + clearance, it) }
                } else {
                    title = textSlot(transportBottom + clearance, titleHeight) ?: continue
                    artist = artistHeight?.let { textSlot(title.top + titleHeight + textGap, it) }
                }
            }
            if (artistHeight != null && artist == null) continue

            // 封面只用有界的静态尺寸候选；先保留实测文字和控件，再检查圆边及菜单间隔。
            var artwork: HeroArtwork? = null
            if (title.top < transportTop) {
                for (baseSize in listOf(104f, 96f, 88f, 80f, 72f, 64f, 56f, 48f)) {
                    val size = maxOf(48f, baseSize * spacingScale)
                    if (size > width * 0.44f || (round && size / 2f >= innerRadius)) continue
                    val top = if (round) {
                        maxOf(0f, centerY - sqrt(innerRadius.toDouble() * innerRadius - size.toDouble() * size / 4.0).toFloat())
                    } else edgeSpacing
                    val left = centerX - size / 2f
                    if (top + size + clearance > title.top || !containsRectangle(left, top, size, size) ||
                        !separatedFromMenu(left, top, size, size)) continue
                    artwork = HeroArtwork(top, size)
                    break
                }
            }
            val geometry = NowPlayingGeometry(centerX, menuCenterX - 24f, menuCenterY - 24f, transportTop, transportWidth,
                centerSize, title, artist, artwork)
            if (artwork != null) return geometry
            // Prefer a complete cover layout; otherwise keep the first complete text layout
            // so an inset change does not move the menu merely to change empty space.
            if (fallback == null) fallback = geometry
        }
    }
    return fallback
}

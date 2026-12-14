package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser

private val referenceGlyphs = setOf(WatchGlyph.BACK, WatchGlyph.PLAY, WatchGlyph.PAUSE,
    WatchGlyph.MUSIC, WatchGlyph.LIBRARY, WatchGlyph.ALBUM, WatchGlyph.ARTIST, WatchGlyph.FOLDER,
    WatchGlyph.SETTINGS, WatchGlyph.SEARCH, WatchGlyph.HELP, WatchGlyph.CHEVRON, WatchGlyph.MINUS,
    WatchGlyph.TAP, WatchGlyph.WATCH, WatchGlyph.BATTERY)

private val referenceStroke21 = Stroke(2.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val referenceStroke28 = Stroke(2.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val referenceStroke25 = Stroke(2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val referenceStroke20 = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val referenceStroke19 = Stroke(1.9f)
private val referenceStroke18 = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val referenceStroke15 = Stroke(1.5f)
private val referenceGearInnerStroke = Stroke(2.2f)
// 原生虚线效果仅在齿轮首次绘制时创建。
private val referenceGearOuterStroke by lazy(LazyThreadSafetyMode.NONE) {
    Stroke(3.2f, cap = StrokeCap.Butt,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.3f, 2.67f)))
}

// 固定图形在首次绘制时解析并保留；UI 绘制只读取路径，不逐帧创建或改变它们。
private fun referencePath(data: String): Lazy<Path> = lazy(LazyThreadSafetyMode.NONE) {
    PathParser().parsePathString(data).toPath()
}

private object ReferenceGlyphPaths {
    val back by referencePath("M14.6 5.2 7.8 12l6.8 6.8")
    val chevron by referencePath("M9.4 5.2 16.2 12l-6.8 6.8")
    val play by referencePath("M8 5.3v13.4a1 1 0 0 0 1.52.85l10.9-6.7a1 1 0 0 0 0-1.7L9.52 4.45A1 1 0 0 0 8 5.3z")
    val music by referencePath("M9 17.6V6.5a1.1 1.1 0 0 1 .87-1.08l8-1.7A1.1 1.1 0 0 1 19.2 4.8v10.8a3 3 0 1 1-2-2.83V8L11 9.3v8.3a3 3 0 1 1-2-2.83z")
    val library by referencePath("M6.5 5.2h11M9 2.4h6")
    val artist by referencePath("M4.4 20a7.6 7.6 0 0 1 15.2 0 .6.6 0 0 1-.6.6H5a.6.6 0 0 1-.6-.6z")
    val folder by referencePath("M3.2 7.4A2.6 2.6 0 0 1 5.8 4.8h3.5c.8 0 1.5.35 2 1l.9 1.2h5.9a2.6 2.6 0 0 1 2.6 2.6v7.1a2.6 2.6 0 0 1-2.6 2.6H5.8a2.6 2.6 0 0 1-2.6-2.6z")
    val gearOuter by referencePath("M19.6 12a7.6 7.6 0 1 1-15.2 0a7.6 7.6 0 1 1 15.2 0z")
    val search by referencePath("M15.4 15.4 20.2 20.2")
    val help by referencePath("M9.6 9.4a2.5 2.5 0 1 1 3.7 2.2c-.8.5-1.3 1-1.3 2")
    val minus by referencePath("M6 12h12")
    val watchBands by referencePath("M9 6.2 9.6 3h4.8l.6 3.2M9 17.8l.6 3.2h4.8l.6-3.2")
    val batteryTerminal by referencePath("M21.6 10.8v2.4")
}

/** 默认图标以同一 24 单位坐标绘制，线宽与几何一起缩放；主题图标仍由外层选择。 */
internal fun DrawScope.drawWatchReferenceGlyph(glyph: WatchGlyph, color: Color): Boolean {
    if (glyph !in referenceGlyphs) return false
    withTransform({ scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) }) {
        when (glyph) {
            WatchGlyph.BACK -> drawPath(ReferenceGlyphPaths.back, color, style = referenceStroke28)
            WatchGlyph.CHEVRON -> drawPath(ReferenceGlyphPaths.chevron, color, style = referenceStroke28)
            WatchGlyph.PLAY -> drawPath(ReferenceGlyphPaths.play, color)
            WatchGlyph.PAUSE -> {
                drawRoundRect(color, Offset(5.5f, 4.5f), Size(5f, 15f), CornerRadius(1.4f))
                drawRoundRect(color, Offset(13.5f, 4.5f), Size(5f, 15f), CornerRadius(1.4f))
            }
            WatchGlyph.MUSIC -> drawPath(ReferenceGlyphPaths.music, color)
            WatchGlyph.LIBRARY -> {
                drawRoundRect(color, Offset(3.5f, 8.5f), Size(17f, 12f), CornerRadius(3.2f),
                    style = referenceStroke21)
                drawPath(ReferenceGlyphPaths.library, color, style = referenceStroke21)
            }
            WatchGlyph.ALBUM -> {
                drawRoundRect(color, Offset(3.8f, 3.8f), Size(16.4f, 16.4f), CornerRadius(4.2f),
                    style = referenceStroke21)
                drawCircle(color, 3.6f, Offset(12f, 12f), style = referenceStroke20)
                drawCircle(color, 1.1f, Offset(12f, 12f))
            }
            WatchGlyph.ARTIST -> {
                drawCircle(color, 3.9f, Offset(12f, 8f))
                drawPath(ReferenceGlyphPaths.artist, color)
            }
            WatchGlyph.FOLDER -> drawPath(ReferenceGlyphPaths.folder, color, style = referenceStroke21)
            WatchGlyph.SETTINGS -> {
                drawPath(ReferenceGlyphPaths.gearOuter, color, style = referenceGearOuterStroke)
                drawCircle(color, 4.9f, Offset(12f, 12f), style = referenceGearInnerStroke)
            }
            WatchGlyph.SEARCH -> {
                drawCircle(color, 6.2f, Offset(10.5f, 10.5f), style = referenceStroke25)
                drawPath(ReferenceGlyphPaths.search, color, style = referenceStroke25)
            }
            WatchGlyph.HELP -> {
                drawCircle(color, 8.6f, Offset(12f, 12f), style = referenceStroke21)
                drawPath(ReferenceGlyphPaths.help, color, style = referenceStroke21)
                drawCircle(color, 1.25f, Offset(12f, 17.1f))
            }
            WatchGlyph.MINUS -> drawPath(ReferenceGlyphPaths.minus, color, style = referenceStroke28)
            WatchGlyph.TAP -> {
                drawCircle(color, 3.4f, Offset(12f, 12f))
                drawCircle(color, 6.8f, Offset(12f, 12f), style = referenceStroke19)
                drawCircle(color.copy(alpha = color.alpha * 0.5f), 10.2f, Offset(12f, 12f), style = referenceStroke15)
            }
            WatchGlyph.WATCH -> {
                drawRoundRect(color, Offset(6.6f, 6.4f), Size(10.8f, 11.2f), CornerRadius(3.2f),
                    style = referenceStroke21)
                drawPath(ReferenceGlyphPaths.watchBands, color, style = referenceStroke21)
            }
            WatchGlyph.BATTERY -> {
                drawRoundRect(color, Offset(2.4f, 7.6f), Size(17.4f, 8.8f), CornerRadius(2.8f),
                    style = referenceStroke18)
                drawRoundRect(color, Offset(4.4f, 9.6f), Size(11f, 4.8f), CornerRadius(1.3f))
                drawPath(ReferenceGlyphPaths.batteryTerminal, color, style = referenceStroke20)
            }
            else -> Unit
        }
    }
    return true
}

package io.github.onlinemo.meloxwatch.data.themes

import android.graphics.Bitmap
import java.util.Collections
import java.util.EnumMap

/** All declared masks share one display lease within the existing image-owner quota. */
internal class ThemeIconAtlas(
    private val image: ThemeBitmapLease,
    regions: Map<ThemeIconRole, ThemeIconRegion>,
) : AutoCloseable {
    private val regions = Collections.unmodifiableMap(EnumMap<ThemeIconRole, ThemeIconRegion>(ThemeIconRole::class.java).apply {
        putAll(regions)
    })

    fun contains(role: ThemeIconRole): Boolean = role in regions

    fun retain(role: ThemeIconRole): ThemeIconImage? {
        val region = regions[role] ?: return null
        val pin = image.retain() ?: return null
        return ThemeIconImage(image.bitmap, region, pin)
    }

    override fun close() = image.close()
}

internal data class ThemeIconRegion(val left: Int, val top: Int, val width: Int, val height: Int)

/** A draw retains the atlas pixels without consuming another ThemeBitmapOwner lease. */
internal class ThemeIconImage(val bitmap: Bitmap, val region: ThemeIconRegion, private val pin: AutoCloseable) : AutoCloseable {
    override fun close() = pin.close()
}

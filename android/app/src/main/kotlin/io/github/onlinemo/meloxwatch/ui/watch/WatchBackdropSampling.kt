package io.github.onlinemo.meloxwatch.ui.watch

import kotlin.math.max
import kotlin.math.min

/** Keep the same visual sigma while blurring fewer pixels; the output is smoothly enlarged. */
internal fun watchBackdropSampleScale(width: Float, height: Float, sigmaPx: Float): Float =
    min(1f, min(256f / max(width, height), 4f / sigmaPx))

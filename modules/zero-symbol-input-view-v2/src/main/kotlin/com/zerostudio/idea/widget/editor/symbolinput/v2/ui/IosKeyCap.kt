package com.zerostudio.idea.widget.editor.symbolinput.v2.ui

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable

/**
 * iOS 27 keyboard-accessory "key cap" used by every symbol cell.
 *
 * Colours are derived from the resolved text colour (and accent when pressed), so the
 * cap works on light, dark, black and plugin themes without hard-coded fills:
 * a quiet 8% tint at rest, an accent wash while pressed, 12dp concentric corners
 * and a soft fade when the finger lifts.
 */
internal object IosKeyCap {
    private const val RADIUS_DP = 12f

    fun create(context: Context, onSurface: Int, accent: Int): Drawable {
        val density = context.resources.displayMetrics.density
        fun shape(fill: Int) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = RADIUS_DP * density
            setColor(fill)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(withAlpha(accent, 0x3D)))
            addState(intArrayOf(), shape(withAlpha(onSurface, 0x14)))
            setEnterFadeDuration(0)
            setExitFadeDuration(220)
        }
    }

    fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)
}

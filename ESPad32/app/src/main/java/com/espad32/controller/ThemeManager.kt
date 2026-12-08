package com.espad32.controller

import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ToggleButton

/**
 * Styles the main control panel. There used to be three user-selectable
 * themes (Dark Glass, Minimal Flat, Tactical HUD); they were removed so the
 * whole app has a single consistent look, which is the old Dark Glass one.
 */
object ThemeManager {

    fun apply(panel: ViewGroup) {
        panel.setBackgroundColor(0xEE0D1E26.toInt())
        applyToChildren(panel)
    }

    private fun applyToChildren(view: View) {
        when (view) {
            is ToggleButton -> styleButton(view)
            is Button       -> styleButton(view)
            is ViewGroup    -> for (i in 0 until view.childCount) applyToChildren(view.getChildAt(i))
        }
    }

    private fun styleButton(btn: Button) {
        btn.setBackgroundResource(R.drawable.btn_glass)
        btn.setTextColor(0xFFFFFFFF.toInt())
        btn.textSize = 11f
        btn.typeface = Typeface.DEFAULT
        btn.isAllCaps = false
        btn.minHeight = 0
        btn.minimumHeight = 0
        val heightDp = 48
        val px = (heightDp * btn.context.resources.displayMetrics.density).toInt()
        btn.layoutParams?.height = px
    }
}

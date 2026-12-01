package com.gourav.nightdaycamera

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View

class VignetteView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var amount = 0f
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        GradeEngine.drawVignette(canvas, width.toFloat(), height.toFloat(), amount)
    }
}

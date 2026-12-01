
package com.gourav.nightdaycamera

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View

class VignetteView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var amount: Float = 0f
        set(value) {
            val newValue = value.coerceIn(0f, 1f)

            if (field != newValue) {
                field = newValue
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (amount <= 0f || width <= 0 || height <= 0) {
            return
        }

        GradeEngine.drawVignette(
            canvas,
            width.toFloat(),
            height.toFloat(),
            amount
        )
    }
}

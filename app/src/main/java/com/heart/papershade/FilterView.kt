package com.heart.papershade

import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.view.View

/** 색 필터 + 어둡게 + 질감을 한 번에 그리는 정적 뷰. */
class FilterView(context: Context) : View(context) {
    private val texturePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private var shaderKey = -1 to -1

    var look: Look? = null
        set(value) {
            if (field == value) return
            field = value
            updateShader()
            invalidate()
        }

    private fun updateShader() {
        val l = look ?: return
        val key = l.texture to l.textureScale
        if (key != shaderKey) {
            shaderKey = key
            val tile = Texture.tile(l.texture)
            texturePaint.shader = tile?.let {
                BitmapShader(it, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                    val scale = l.textureScale / 10f
                    matrix.setScale(scale, scale)
                    setLocalMatrix(matrix)
                }
            }
        }
        texturePaint.alpha = (l.textureStrength * 255 / 100f).toInt()
    }

    override fun onDraw(canvas: Canvas) {
        val l = look ?: return
        canvas.drawColor(l.tintColor)
        if (l.dim > 0) canvas.drawColor(l.dimColor)
        if (texturePaint.shader != null && l.textureStrength > 0) canvas.drawPaint(texturePaint)
    }
}

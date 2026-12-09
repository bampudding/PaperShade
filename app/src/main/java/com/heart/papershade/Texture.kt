package com.heart.papershade

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 이음매 없이 반복되는 질감 타일을 코드로 생성한다(이미지 리소스 없음).
 * 픽셀 값 v ∈ [-1, 1]: 양수는 밝은 반점(흰색), 음수는 어두운 반점(검정)이며 |v|가 불투명도다.
 */
object Texture {
    const val NONE = 0
    const val PAPER = 1
    const val CANVAS = 2
    const val GRAIN = 3

    // 이전의 512px 타일은 1.5x 확대 시 종이 얼룩과 반복 주기가 눈에 띄었다.
    // GPU에 올리는 이미지는 한 질감당 4MiB인 1024px 타일로 유지한다.
    private const val SIZE = 1024
    private val cache = HashMap<Int, Bitmap>()

    @Synchronized
    fun tile(type: Int): Bitmap? {
        if (type == NONE) return null
        return cache.getOrPut(type) {
            when (type) {
                CANVAS -> canvas()
                GRAIN -> grain()
                else -> paper()
            }
        }
    }

    private fun paper(): Bitmap {
        val rnd = Random(7)
        // 큰 얼룩을 만들던 4/16셀 주파수는 제외하고 펄프의 미세한 요철만 남긴다.
        val pulp = noise(64, rnd)
        val fine = noise(256, rnd)
        val micro = noise(512, rnd)
        val v = FloatArray(SIZE * SIZE) { i ->
            0.035f * pulp[i] + 0.075f * fine[i] + 0.09f * micro[i] + 0.18f * gauss(rnd)
        }
        val bmp = toBitmap(v)
        drawFibers(bmp, rnd)
        return bmp
    }

    private fun canvas(): Bitmap {
        val rnd = Random(11)
        val irregularity = noise(128, rnd)
        val micro = noise(512, rnd)
        // 실의 간격을 조금씩 흔들어 직선 격자의 '인쇄된 무늬' 느낌을 줄인다.
        val columns = FloatArray(SIZE / 8) { (rnd.nextFloat() - 0.5f) * 0.9f }
        val rows = FloatArray(SIZE / 8) { (rnd.nextFloat() - 0.5f) * 0.9f }
        val v = FloatArray(SIZE * SIZE) { i ->
            val x = i % SIZE
            val y = i / SIZE
            val column = x / 8
            val row = y / 8
            val dx = (x % 8 - 3.5f - columns[column]) / 4f
            val dy = (y % 8 - 3.5f - rows[row]) / 4f
            // 교차점마다 위로 올라오는 가로/세로 실을 번갈아 바꾸고
            // 실 중앙의 둥근 하이라이트와 홈의 그림자를 함께 표현한다.
            val vertical = cos(PI * dx.coerceIn(-1f, 1f)).toFloat()
            val horizontal = cos(PI * dy.coerceIn(-1f, 1f)).toFloat()
            val over = if ((column + row) % 2 == 0) vertical else horizontal
            val under = if ((column + row) % 2 == 0) horizontal else vertical
            val twist = if ((column + row) % 2 == 0) {
                sin(y * PI / 2.25).toFloat()
            } else {
                sin(x * PI / 2.25).toFloat()
            }
            // 매 교차점의 실을 도드라지게 그리면 C자 격자처럼 보인다.
            // 가로/세로 실의 기본 결을 동일하게 두고 위아래 차이만 아주 얇게 얹는다.
            0.055f * (vertical + horizontal) + 0.025f * (over - under) +
                0.018f * twist + 0.11f * irregularity[i] +
                0.09f * micro[i] + 0.17f * gauss(rnd)
        }
        return toBitmap(v)
    }

    private fun grain(): Bitmap {
        val rnd = Random(3)
        // 큰 흐릿한 얼룩 없이 고운 아날로그 필름 그레인으로 유지한다.
        val soft = noise(512, rnd)
        val v = FloatArray(SIZE * SIZE) { i -> 0.30f * gauss(rnd) + 0.055f * soft[i] }
        return toBitmap(v)
    }

    /** 주기적인(타일 경계가 맞물리는) 값 노이즈. cells는 SIZE의 약수. */
    private fun noise(cells: Int, rnd: Random): FloatArray {
        val grid = FloatArray(cells * cells) { rnd.nextFloat() * 2 - 1 }
        val step = SIZE.toFloat() / cells
        val out = FloatArray(SIZE * SIZE)
        for (y in 0 until SIZE) {
            val gy = y / step
            val y0 = gy.toInt()
            val ty = smooth(gy - y0)
            val r0 = (y0 % cells) * cells
            val r1 = ((y0 + 1) % cells) * cells
            for (x in 0 until SIZE) {
                val gx = x / step
                val x0 = gx.toInt()
                val tx = smooth(gx - x0)
                val c0 = x0 % cells
                val c1 = (x0 + 1) % cells
                val top = lerp(grid[r0 + c0], grid[r0 + c1], tx)
                val bottom = lerp(grid[r1 + c0], grid[r1 + c1], tx)
                out[y * SIZE + x] = lerp(top, bottom, ty)
            }
        }
        return out
    }

    /** 종이 섬유: 짧은 곡선을 타일 경계 너머까지 반복해 그려 이음매를 없앤다. */
    private fun drawFibers(bmp: Bitmap, rnd: Random) {
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        val path = Path()
        repeat(2400) {
            val x = rnd.nextFloat() * SIZE
            val y = rnd.nextFloat() * SIZE
            val len = 3f + rnd.nextFloat() * 13f
            val angle = rnd.nextFloat() * 2 * PI.toFloat()
            val bend = (rnd.nextFloat() - 0.5f) * len * 0.6f
            val ex = x + cos(angle) * len
            val ey = y + sin(angle) * len
            val mx = (x + ex) / 2 - sin(angle) * bend
            val my = (y + ey) / 2 + cos(angle) * bend
            path.reset()
            path.moveTo(x, y)
            path.quadTo(mx, my, ex, ey)
            val light = rnd.nextFloat() < 0.55f
            paint.color = if (light) Color.WHITE else Color.BLACK
            paint.alpha = 12 + rnd.nextInt(26)
            paint.strokeWidth = 0.25f + rnd.nextFloat() * 0.5f
            c.drawPath(path, paint)
            // 타일 경계에 걸친 섬유만 이웃 타일에 복제한다. 모든 섬유를 9번 그리지 않는다.
            val minX = minOf(x, ex, mx)
            val maxX = maxOf(x, ex, mx)
            val minY = minOf(y, ey, my)
            val maxY = maxOf(y, ey, my)
            val dx = when {
                minX < 0f -> SIZE.toFloat()
                maxX >= SIZE -> -SIZE.toFloat()
                else -> 0f
            }
            val dy = when {
                minY < 0f -> SIZE.toFloat()
                maxY >= SIZE -> -SIZE.toFloat()
                else -> 0f
            }
            if (dx != 0f) {
                c.save()
                c.translate(dx, 0f)
                c.drawPath(path, paint)
                c.restore()
            }
            if (dy != 0f) {
                c.save()
                c.translate(0f, dy)
                c.drawPath(path, paint)
                c.restore()
            }
            if (dx != 0f && dy != 0f) {
                c.save()
                c.translate(dx, dy)
                c.drawPath(path, paint)
                c.restore()
            }
        }
    }

    private fun toBitmap(v: FloatArray): Bitmap {
        val pixels = IntArray(v.size) { i ->
            val a = (abs(v[i]).coerceAtMost(1f) * 255).toInt()
            if (v[i] >= 0) Color.argb(a, 255, 255, 255) else Color.argb(a, 0, 0, 0)
        }
        return Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888)
            .copy(Bitmap.Config.ARGB_8888, true)
    }

    private fun gauss(rnd: Random): Float =
        (rnd.nextFloat() + rnd.nextFloat() + rnd.nextFloat() - 1.5f) / 1.5f

    private fun smooth(t: Float) = t * t * (3 - 2 * t)
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}

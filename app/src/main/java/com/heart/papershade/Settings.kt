package com.heart.papershade

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.provider.Settings
import android.service.quicksettings.TileService
import java.util.Calendar
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

object Keys {
    const val ENABLED = "enabled"
    const val TEMPERATURE = "temperature"
    const val INTENSITY = "intensity"
    const val DIM = "dim"
    const val TEXTURE = "texture"
    const val TEXTURE_STRENGTH = "texture_strength"
    const val TEXTURE_SCALE = "texture_scale"
    const val SCHEDULE = "schedule"
    const val START = "start"
    const val END = "end"
    const val SCHEDULE_LAST = "schedule_last"
    const val RULES = "rules"
}

object Defaults {
    const val TEMPERATURE = 3400
    const val INTENSITY = 30
    const val DIM = 0
    const val TEXTURE = Texture.PAPER
    const val TEXTURE_STRENGTH = 35
    // 기본 1x: 1.5x 확대에서 발생하던 보간 흐림을 피한다.
    const val TEXTURE_SCALE = 10
    const val START = 22 * 60
    const val END = 7 * 60
}

fun Context.prefs(): SharedPreferences = getSharedPreferences("settings", Context.MODE_PRIVATE)

/** 필터 오버레이의 모양. */
data class Look(
    val temperature: Int,
    val intensity: Int,
    val dim: Int,
    val texture: Int,
    val textureStrength: Int,
    val textureScale: Int,
) {
    val tintColor: Int get() = kelvinToColor(temperature, (intensity * 255 / 100f).roundToInt())
    val dimColor: Int get() = Color.argb((dim * 255 / 100f).roundToInt(), 0, 0, 0)

    companion object {
        fun from(p: SharedPreferences) = Look(
            p.getInt(Keys.TEMPERATURE, Defaults.TEMPERATURE),
            p.getInt(Keys.INTENSITY, Defaults.INTENSITY),
            p.getInt(Keys.DIM, Defaults.DIM),
            p.getInt(Keys.TEXTURE, Defaults.TEXTURE),
            p.getInt(Keys.TEXTURE_STRENGTH, Defaults.TEXTURE_STRENGTH),
            p.getInt(Keys.TEXTURE_SCALE, Defaults.TEXTURE_SCALE),
        )
    }
}

/** 흑체 복사 근사(Tanner Helland)로 색온도를 RGB로 바꾼다. */
fun kelvinToColor(kelvin: Int, alpha: Int): Int {
    val t = kelvin / 100.0
    val r = if (t <= 66) 255.0 else 329.698727446 * (t - 60).pow(-0.1332047592)
    val g = if (t <= 66) 99.4708025861 * ln(t) - 161.1195681661
    else 288.1221695283 * (t - 60).pow(-0.0755148492)
    val b = when {
        t >= 66 -> 255.0
        t <= 19 -> 0.0
        else -> 138.5177312231 * ln(t - 10) - 305.0447927307
    }
    fun c(v: Double) = v.coerceIn(0.0, 255.0).roundToInt()
    return Color.argb(alpha.coerceIn(0, 255), c(r), c(g), c(b))
}

object Schedule {
    fun minuteOfDay(c: Calendar) = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)

    fun inWindow(minute: Int, start: Int, end: Int): Boolean = when {
        start == end -> false
        start < end -> minute in start until end
        else -> minute >= start || minute < end
    }

    /** 다음 시작 또는 종료 시각까지 남은 밀리초. */
    fun millisToNextBoundary(now: Calendar, start: Int, end: Int): Long =
        minOf(millisUntil(now, start), millisUntil(now, end))

    private fun millisUntil(now: Calendar, minute: Int): Long {
        val c = now.clone() as Calendar
        c.set(Calendar.HOUR_OF_DAY, minute / 60)
        c.set(Calendar.MINUTE, minute % 60)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        if (!c.after(now)) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis - now.timeInMillis
    }

    fun format(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)
}

/** 앱별 규칙: 패키지 → true(항상 켜기) / false(항상 끄기). */
object Rules {
    fun read(p: SharedPreferences): Map<String, Boolean> {
        val set = p.getStringSet(Keys.RULES, null) ?: return emptyMap()
        val out = HashMap<String, Boolean>(set.size)
        for (entry in set) {
            val i = entry.lastIndexOf('|')
            if (i > 0) out[entry.substring(0, i)] = entry.endsWith("|1")
        }
        return out
    }

    fun write(p: SharedPreferences, rules: Map<String, Boolean>) {
        val set = rules.mapTo(HashSet()) { (pkg, on) -> "$pkg|${if (on) 1 else 0}" }
        p.edit().putStringSet(Keys.RULES, set).apply()
    }
}

object Access {
    fun serviceEnabled(context: Context): Boolean {
        val target = ComponentName(context, FilterService::class.java)
        val list = Settings.Secure.getString(
            context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return list.split(':').any { ComponentName.unflattenFromString(it) == target }
    }

    fun refreshTile(context: Context) {
        TileService.requestListeningState(
            context, ComponentName(context, FilterTileService::class.java)
        )
    }
}

package com.heart.papershade

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import java.util.Calendar

/**
 * 접근성 오버레이(TYPE_ACCESSIBILITY_OVERLAY)는 상태바·내비게이션 바·알림창보다 위에 그려지고,
 * 신뢰된 창이라 Android 12+의 '가려진 터치 차단'에도 걸리지 않는다.
 * 같은 서비스에서 창 전환 이벤트로 전면 앱을 알아내 앱별 규칙을 적용한다.
 */
class FilterService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {

    companion object {
        @Volatile
        var instance: FilterService? = null
            private set
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var windowManager: WindowManager
    private lateinit var displayManager: DisplayManager
    private lateinit var powerManager: PowerManager
    private val handler = Handler(Looper.getMainLooper())
    private val activityCache = HashMap<String, Boolean>()

    private var view: FilterView? = null
    private var foregroundPackage: String? = null
    private var previewing = false
    private var overlayRetries = 0

    private val scheduleTick = Runnable { checkSchedule() }
    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> removeOverlay()
                Intent.ACTION_SCREEN_ON -> {
                    checkSchedule()
                    update()
                }
                else -> checkSchedule()
            }
        }
    }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) update()
        }
    }

    override fun onServiceConnected() {
        instance = this
        overlayRetries = 0
        prefs = prefs()
        windowManager = getSystemService(WindowManager::class.java)
        displayManager = getSystemService(DisplayManager::class.java)
        powerManager = getSystemService(PowerManager::class.java)
        prefs.registerOnSharedPreferenceChangeListener(this)
        displayManager.registerDisplayListener(displayListener, handler)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(timeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(timeReceiver, filter)
        }
        checkSchedule()
        update()
        Access.refreshTile(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        // 키보드·알림창·토스트 등은 액티비티가 아니므로 무시하고 직전 앱을 유지한다.
        if (pkg == foregroundPackage || !isActivity(pkg, cls)) return
        foregroundPackage = pkg
        update()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 화면 회전 / 폴더블 크기 변경 시 기존 Surface의 크기가 고정되지 않도록
        // WindowManager가 변경된 디스플레이 영역에 맞춰 다시 레이아웃하게 한다.
        view?.let { v ->
            runCatching { windowManager.updateViewLayout(v, overlayParams()) }
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        instance = null
        if (::displayManager.isInitialized) displayManager.unregisterDisplayListener(displayListener)
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(timeReceiver) }
        if (::prefs.isInitialized) prefs.unregisterOnSharedPreferenceChangeListener(this)
        removeOverlay()
        Access.refreshTile(this)
        super.onDestroy()
    }

    override fun onSharedPreferenceChanged(p: SharedPreferences, key: String?) {
        when (key) {
            Keys.SCHEDULE, Keys.START, Keys.END, Keys.SCHEDULE_LAST -> checkSchedule()
            Keys.ENABLED -> {
                update()
                Access.refreshTile(this)
            }
            else -> update()
        }
    }

    /** 설정 화면에서 슬라이더를 조작하는 동안 필터가 꺼져 있어도 실제 모습을 보여준다. */
    fun preview(on: Boolean) {
        if (previewing == on) return
        previewing = on
        update()
    }

    fun isFilterActive(): Boolean {
        val rule = foregroundPackage?.let { Rules.read(prefs)[it] }
        return rule ?: prefs.getBoolean(Keys.ENABLED, false)
    }

    private fun update() {
        // AOD에서도 픽셀이 켜질 수 있으므로 일반 화면 상태에서만 필터를 표시한다.
        if (!powerManager.isInteractive ||
            displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.state != Display.STATE_ON
        ) {
            removeOverlay()
        } else if (previewing || isFilterActive()) {
            show(Look.from(prefs))
        } else {
            hide()
        }
    }

    private fun show(look: Look) {
        val v = view ?: FilterView(this).also {
            it.alpha = 0f
            try {
                windowManager.addView(it, overlayParams())
            } catch (_: WindowManager.BadTokenException) {
                // 접근성 서비스가 막 활성화되거나 재바인딩될 때 토큰이 아직 준비되지
                // 않았을 수 있다. 프로세스를 종료하지 말고 횟수를 제한해 재시도한다.
                if (overlayRetries < 3) {
                    overlayRetries++
                    handler.postDelayed({ update() }, 350L * overlayRetries)
                }
                return
            }
            overlayRetries = 0
            view = it
        }
        v.look = look
        v.animate().cancel()
        if (v.alpha < 1f) v.animate().alpha(1f).setDuration(250).start()
    }

    private fun hide() {
        val v = view ?: return
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(250).withEndAction {
            if (view === v) removeOverlay()
        }.start()
    }

    private fun removeOverlay() {
        val v = view ?: return
        view = null
        v.animate().cancel()
        runCatching { windowManager.removeViewImmediate(v) }
    }

    private fun overlayParams(): WindowManager.LayoutParams {
        // 기존 긴 변 기준 정사각형은 실제 화면과 크기가 달라 불필요한 Surface를
        // 만들고 IME / 폴더블 전환 시 일부 영역이 잘리는 원인이 될 수 있다.
        // MATCH_PARENT + fitInsetsTypes=0 으로 상태바·내비바 포함 전체 화면을 요청한다.
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "PaperShade"
            // 키보드가 나와도 필터 창을 위로 팬하거나 높이를 축소하지 않는다.
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= 30) {
                fitInsetsTypes = 0
                fitInsetsSides = 0
            }
        }
    }

    /**
     * 일정은 Night Light처럼 경계 시각에 메인 스위치를 바꾼다. 그 사이 사용자가
     * 타일·앱에서 직접 바꾼 상태는 다음 경계까지 유지된다.
     * 화면이 꺼진 깊은 절전 중에는 타이머가 멈추지만 화면이 켜질 때 다시 평가한다.
     */
    private fun checkSchedule() {
        handler.removeCallbacks(scheduleTick)
        if (!prefs.getBoolean(Keys.SCHEDULE, false)) return
        val start = prefs.getInt(Keys.START, Defaults.START)
        val end = prefs.getInt(Keys.END, Defaults.END)
        if (start == end) return
        val now = Calendar.getInstance()
        val inWindow = Schedule.inWindow(Schedule.minuteOfDay(now), start, end)
        if (!prefs.contains(Keys.SCHEDULE_LAST) || prefs.getBoolean(Keys.SCHEDULE_LAST, false) != inWindow) {
            prefs.edit()
                .putBoolean(Keys.SCHEDULE_LAST, inWindow)
                .putBoolean(Keys.ENABLED, inWindow)
                .apply()
        }
        handler.postDelayed(scheduleTick, Schedule.millisToNextBoundary(now, start, end) + 500)
    }

    @Suppress("DEPRECATION")
    private fun isActivity(pkg: String, cls: String): Boolean =
        activityCache.getOrPut("$pkg/$cls") {
            runCatching { packageManager.getActivityInfo(ComponentName(pkg, cls), 0) }.isSuccess
        }
}

package com.heart.papershade

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity(), SharedPreferences.OnSharedPreferenceChangeListener {

    private class App(val pkg: String, val label: String, val icon: Drawable?)

    private lateinit var prefs: SharedPreferences
    private lateinit var permissionBox: LinearLayout
    private lateinit var enabledSwitch: Switch
    private lateinit var scheduleSwitch: Switch
    private lateinit var startButton: Button
    private lateinit var endButton: Button
    private lateinit var rulesBox: LinearLayout
    private val textureControls = ArrayList<View>()

    private val handler = Handler(Looper.getMainLooper())
    private val endPreview = Runnable { FilterService.instance?.preview(false) }
    private var syncing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = prefs()
        // API 35+는 targetSdk 36에서 항상 edge-to-edge이므로 API 30~34에서만 의미가 있다.
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(24))
        }
        val scroll = ScrollView(this).apply {
            clipToPadding = false
            addView(column)
            setOnApplyWindowInsetsListener { v, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val i = insets.getInsets(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    )
                    v.setPadding(i.left, i.top, i.right, i.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    v.setPadding(
                        insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                    )
                }
                insets
            }
        }
        setContentView(scroll)

        column.addView(buildPermissionBox())

        enabledSwitch = Switch(this).apply {
            text = getString(R.string.filter)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(0, dp(16), 0, dp(16))
            setOnCheckedChangeListener { _, checked ->
                if (!syncing) prefs.edit().putBoolean(Keys.ENABLED, checked).apply()
            }
        }
        column.addView(enabledSwitch)

        column.addView(header(R.string.section_look))
        column.addView(slider(R.string.temperature, Keys.TEMPERATURE, 1200, 6500, 100, Defaults.TEMPERATURE) { "${it}K" })
        column.addView(slider(R.string.intensity, Keys.INTENSITY, 0, 80, 1, Defaults.INTENSITY) { "$it%" })
        column.addView(slider(R.string.dim, Keys.DIM, 0, 80, 1, Defaults.DIM) { "$it%" })
        column.addView(label(R.string.texture).apply { setPadding(0, dp(12), 0, 0) })
        column.addView(textureGroup())
        val strength = slider(R.string.texture_strength, Keys.TEXTURE_STRENGTH, 0, 100, 1, Defaults.TEXTURE_STRENGTH) { "$it%" }
        val scale = slider(R.string.texture_scale, Keys.TEXTURE_SCALE, 10, 40, 1, Defaults.TEXTURE_SCALE) { "%.1f×".format(it / 10f) }
        textureControls += strength
        textureControls += scale
        column.addView(strength)
        column.addView(scale)

        column.addView(header(R.string.section_schedule))
        scheduleSwitch = Switch(this).apply {
            text = getString(R.string.schedule_switch)
            setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, checked ->
                if (!syncing) {
                    prefs.edit().putBoolean(Keys.SCHEDULE, checked).remove(Keys.SCHEDULE_LAST).apply()
                }
            }
        }
        column.addView(scheduleSwitch)
        startButton = timeButton(Keys.START, Defaults.START, R.string.start)
        endButton = timeButton(Keys.END, Defaults.END, R.string.end)
        column.addView(LinearLayout(this).apply {
            addView(startButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(12), 1))
            addView(endButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })

        column.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(20), 0, 0)
            addView(header(R.string.section_apps).apply { setPadding(0, 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply {
                text = getString(R.string.add_app)
                setOnClickListener { pickApp() }
            })
        })
        rulesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(rulesBox)
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(this)
        sync()
        renderRules()
    }

    override fun onPause() {
        super.onPause()
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        handler.removeCallbacks(endPreview)
        FilterService.instance?.preview(false)
    }

    override fun onSharedPreferenceChanged(p: SharedPreferences, key: String?) {
        when (key) {
            Keys.ENABLED -> {
                sync()
                Access.refreshTile(this)
            }
            Keys.SCHEDULE -> sync()
            Keys.RULES -> renderRules()
        }
    }

    private fun sync() {
        syncing = true
        permissionBox.visibility = if (Access.serviceEnabled(this)) View.GONE else View.VISIBLE
        enabledSwitch.isChecked = prefs.getBoolean(Keys.ENABLED, false)
        scheduleSwitch.isChecked = prefs.getBoolean(Keys.SCHEDULE, false)
        syncing = false
    }

    // ── 권한 안내 ─────────────────────────────────────────────

    private fun buildPermissionBox(): LinearLayout {
        permissionBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(attrColor(android.R.attr.colorControlHighlight))
            }
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.permission_message)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            })
            if (Build.VERSION.SDK_INT >= 33) {
                addView(TextView(this@MainActivity).apply {
                    text = getString(R.string.permission_restricted)
                    setTextColor(attrColor(android.R.attr.textColorSecondary))
                    setPadding(0, dp(6), 0, 0)
                })
            }
            val buttons = LinearLayout(this@MainActivity).apply { gravity = Gravity.END }
            if (Build.VERSION.SDK_INT >= 33) {
                buttons.addView(Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply {
                    text = getString(R.string.open_app_info)
                    setOnClickListener {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                        )
                    }
                })
            }
            buttons.addView(Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply {
                text = getString(R.string.open_accessibility)
                setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            })
            addView(buttons)
        }
        return permissionBox
    }

    // ── 모양 ──────────────────────────────────────────────────

    private fun slider(
        labelRes: Int, key: String, min: Int, max: Int, step: Int, default: Int,
        format: (Int) -> String,
    ): View {
        val title = label(labelRes)
        val value = TextView(this).apply { setTextColor(attrColor(android.R.attr.textColorSecondary)) }
        val bar = SeekBar(this).apply {
            id = View.generateViewId()
            this.max = (max - min) / step
            progress = (prefs.getInt(key, default).coerceIn(min, max) - min) / step
            contentDescription = title.text
        }
        title.labelFor = bar.id
        fun show(v: Int) {
            value.text = format(v)
            if (Build.VERSION.SDK_INT >= 30) bar.stateDescription = value.text
        }
        show(min + bar.progress * step)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) {
                val v = min + progress * step
                show(v)
                if (fromUser) prefs.edit().putInt(key, v).apply()
            }

            override fun onStartTrackingTouch(s: SeekBar) {
                handler.removeCallbacks(endPreview)
                FilterService.instance?.preview(true)
            }

            override fun onStopTrackingTouch(s: SeekBar) {
                handler.postDelayed(endPreview, 600)
            }
        })
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
            addView(LinearLayout(this@MainActivity).apply {
                addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(value)
            })
            addView(bar)
        }
    }

    private fun textureGroup(): RadioGroup {
        val options = listOf(
            Texture.NONE to R.string.texture_none,
            Texture.PAPER to R.string.texture_paper,
            Texture.CANVAS to R.string.texture_canvas,
            Texture.GRAIN to R.string.texture_grain,
        )
        val current = prefs.getInt(Keys.TEXTURE, Defaults.TEXTURE)
        return RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            for ((type, res) in options) {
                addView(RadioButton(this@MainActivity).apply {
                    id = View.generateViewId()
                    tag = type
                    text = getString(res)
                    setPadding(0, 0, dp(12), 0)
                }, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            for (i in 0 until childCount) {
                val b = getChildAt(i) as RadioButton
                if (b.tag == current) check(b.id)
            }
            updateTextureControls(current)
            setOnCheckedChangeListener { group, id ->
                val type = group.findViewById<View>(id)?.tag as? Int ?: return@setOnCheckedChangeListener
                prefs.edit().putInt(Keys.TEXTURE, type).apply()
                updateTextureControls(type)
                handler.removeCallbacks(endPreview)
                FilterService.instance?.preview(true)
                handler.postDelayed(endPreview, 1500)
            }
        }
    }

    private fun updateTextureControls(type: Int) {
        val enabled = type != Texture.NONE
        for (group in textureControls) setEnabledDeep(group, enabled)
    }

    private fun setEnabledDeep(v: View, enabled: Boolean) {
        v.isEnabled = enabled
        v.alpha = if (enabled) 1f else 0.5f
        if (v is ViewGroup) for (i in 0 until v.childCount) v.getChildAt(i).isEnabled = enabled
    }

    // ── 일정 ──────────────────────────────────────────────────

    private fun timeButton(key: String, default: Int, labelRes: Int): Button {
        val button = Button(this)
        fun render() {
            button.text = "${getString(labelRes)}  ${Schedule.format(prefs.getInt(key, default))}"
        }
        render()
        button.setOnClickListener {
            val m = prefs.getInt(key, default)
            TimePickerDialog(this, { _, h, min ->
                prefs.edit().putInt(key, h * 60 + min).remove(Keys.SCHEDULE_LAST).apply()
                render()
            }, m / 60, m % 60, DateFormat.is24HourFormat(this)).show()
        }
        return button
    }

    // ── 앱별 규칙 ─────────────────────────────────────────────

    private fun renderRules() {
        rulesBox.removeAllViews()
        val rules = Rules.read(prefs)
        val apps = rules.keys.map { loadApp(it) }.sortedBy { it.label.lowercase() }
        for (app in apps) {
            val on = rules[app.pkg] == true
            rulesBox.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                background = attrDrawable(android.R.attr.selectableItemBackground)
                isClickable = true
                isFocusable = true
                addView(icon(app.icon, 32))
                addView(TextView(this@MainActivity).apply {
                    text = app.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setPadding(dp(16), 0, dp(8), 0)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(this@MainActivity).apply {
                    text = getString(if (on) R.string.rule_on else R.string.rule_off)
                    setTextColor(attrColor(android.R.attr.textColorSecondary))
                })
                setOnClickListener { editRule(app, on) }
            })
        }
    }

    private fun editRule(app: App, current: Boolean?) {
        val checked = when (current) { true -> 0; false -> 1; null -> -1 }
        val builder = AlertDialog.Builder(this)
            .setTitle(app.label)
            .setSingleChoiceItems(
                arrayOf(getString(R.string.rule_on), getString(R.string.rule_off)), checked
            ) { dialog, which ->
                val rules = Rules.read(prefs).toMutableMap()
                rules[app.pkg] = which == 0
                Rules.write(prefs, rules)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
        if (current != null) {
            builder.setNeutralButton(R.string.remove) { _, _ ->
                Rules.write(prefs, Rules.read(prefs) - app.pkg)
            }
        }
        builder.show()
    }

    private fun pickApp() {
        val existing = Rules.read(prefs).keys
        Thread {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = packageManager.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { it != packageName && it !in existing }
                .map { loadApp(it) }
                .sortedBy { it.label.lowercase() }
            runOnUiThread { if (!isFinishing) showPicker(apps) }
        }.start()
    }

    private fun showPicker(all: List<App>) {
        var shown = all
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(52)
                    setPadding(dp(20), 0, dp(20), 0)
                    addView(icon(null, 32))
                    addView(TextView(this@MainActivity).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                        setPadding(dp(16), 0, 0, 0)
                    })
                }
                val app = shown[position]
                (row.getChildAt(0) as ImageView).setImageDrawable(app.icon)
                (row.getChildAt(1) as TextView).text = app.label
                return row
            }
        }
        val search = EditText(this).apply {
            hint = getString(R.string.search_apps)
            isSingleLine = true
        }
        val list = ListView(this).apply { this.adapter = adapter }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(20), dp(4), dp(20), dp(4))
            })
            addView(list, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.55f).toInt()
            ))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.add_app)
            .setView(content)
            .setNegativeButton(R.string.cancel, null)
            .create()
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s.toString().trim()
                shown = if (q.isEmpty()) all else all.filter {
                    it.label.contains(q, ignoreCase = true) || it.pkg.contains(q, ignoreCase = true)
                }
                adapter.notifyDataSetChanged()
            }
        })
        list.setOnItemClickListener { _, _, position, _ ->
            val app = shown[position]
            dialog.dismiss()
            editRule(app, null)
        }
        dialog.show()
    }

    private fun loadApp(pkg: String): App = runCatching {
        val info = packageManager.getApplicationInfo(pkg, 0)
        App(pkg, info.loadLabel(packageManager).toString(), info.loadIcon(packageManager))
    }.getOrElse { App(pkg, pkg, null) }

    // ── 공통 ──────────────────────────────────────────────────

    private fun header(res: Int) = TextView(this).apply {
        text = getString(res)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(attrColor(android.R.attr.colorAccent))
        setPadding(0, dp(28), 0, dp(4))
        isAccessibilityHeading = true
    }

    private fun label(res: Int) = TextView(this).apply {
        text = getString(res)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
    }

    private fun icon(d: Drawable?, sizeDp: Int) = ImageView(this).apply {
        setImageDrawable(d)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun attrColor(attr: Int): Int {
        val tv = TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return if (tv.resourceId != 0) getColor(tv.resourceId) else tv.data
    }

    private fun attrDrawable(attr: Int): Drawable? {
        val tv = TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return getDrawable(tv.resourceId)
    }
}

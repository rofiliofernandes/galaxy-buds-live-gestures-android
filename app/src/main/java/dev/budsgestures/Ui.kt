package dev.budsgestures

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** One UI–style building blocks shared by all screens. Values that change are re-read on [refresh]. */
class Ui(private val a: Activity) {

    object C {
        val BG = Color.parseColor("#000000")
        val CARD = Color.parseColor("#17171A")
        val DIVIDER = Color.parseColor("#2A2A2E")
        val TEXT = Color.parseColor("#FAFAFA")
        val SUB = Color.parseColor("#9A9AA0")
        val ACCENT = Color.parseColor("#3E91FF")
        val GREEN = Color.parseColor("#34C759")
        val AMBER = Color.parseColor("#FF9F0A")
        val RED = Color.parseColor("#FF453A")
        val PILL = Color.parseColor("#26262B")
    }

    private val refreshers = mutableListOf<() -> Unit>()
    private var updating = false

    /** Re-reads every bound value (switch states, subtitles…). */
    fun refresh() { updating = true; try { refreshers.forEach { it() } } finally { updating = false } }
    fun bind(r: () -> Unit) { refreshers += r }

    fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
    fun toast(s: String) = Toast.makeText(a, s, Toast.LENGTH_SHORT).show()

    fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radiusDp).toFloat() }

    fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(a).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    fun gap(w: Int = 8) = View(a).apply { layoutParams = LinearLayout.LayoutParams(dp(w), 1) }

    /** Full screen: big title, optional back arrow, scrolling content. Returns the content column. */
    fun screen(title: String, subtitle: String? = null, back: Boolean = false): LinearLayout {
        a.window.statusBarColor = C.BG
        a.window.navigationBarColor = C.BG
        a.actionBar?.hide()
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(if (back) 40 else 56), dp(16), dp(40))
        }
        if (back) root.addView(text("‹", 34f, C.TEXT).apply {
            setPadding(dp(8), 0, dp(24), 0); setOnClickListener { a.finish() }
        })
        root.addView(text(title, if (back) 30f else 34f, C.TEXT, bold = true).apply { setPadding(dp(8), dp(if (back) 8 else 24), 0, dp(4)) })
        if (subtitle != null) root.addView(text(subtitle, 14f, C.SUB).apply { setPadding(dp(8), 0, 0, dp(20)) })
        else root.addView(gap(1).apply { layoutParams = LinearLayout.LayoutParams(1, dp(16)) })
        a.setContentView(ScrollView(a).apply { setBackgroundColor(C.BG); isVerticalScrollBarEnabled = false; addView(root) })
        return root
    }

    fun sectionLabel(s: String) = text(s, 14f, C.SUB, bold = true).apply { setPadding(dp(22), dp(26), 0, dp(10)) }

    fun padded(v: View) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(16))
        addView(v)
    }

    /** Rounded card holding rows with thin dividers. */
    fun card(vararg rows: View) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(C.CARD, 26)
        clipToOutline = true
        rows.forEachIndexed { i, r ->
            if (i > 0) addView(View(a).apply {
                setBackgroundColor(C.DIVIDER)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    leftMargin = dp(20); rightMargin = dp(20)
                }
            })
            addView(r)
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun rowTexts(title: String, sub: String?): Pair<LinearLayout, TextView> {
        val subView = text(sub ?: "", 13f, C.SUB).apply { setPadding(0, dp(2), 0, 0); visibility = if (sub.isNullOrEmpty()) View.GONE else View.VISIBLE }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 17f, C.TEXT))
            addView(subView)
        }
        return box to subView
    }

    /** Tappable row with "›". [sub] may be dynamic. */
    fun actionRow(title: String, sub: (() -> String)? = null, staticSub: String? = null, onClick: () -> Unit): View {
        val (box, subView) = rowTexts(title, staticSub)
        if (sub != null) bind { val v = sub(); subView.text = v; subView.visibility = if (v.isEmpty()) View.GONE else View.VISIBLE }
        return LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
            addView(box, weighted())
            addView(text("›", 22f, C.SUB))
            background = RippleDrawable(ColorStateList.valueOf(C.DIVIDER), null, null)
            setOnClickListener { onClick() }
        }
    }

    /** Switch row bound to a getter, so it also follows changes made on the buds. */
    @Suppress("DEPRECATION")
    fun switchRow(title: String, sub: String?, get: () -> Boolean, enabled: () -> Boolean = { true }, set: (Boolean) -> Unit): View {
        val sw = Switch(a).apply {
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.WHITE, Color.parseColor("#D0D0D5")))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(C.ACCENT, Color.parseColor("#48484E")))
            setOnCheckedChangeListener { _, v -> if (!updating) { set(v); refresh() } }
        }
        val (box, _) = rowTexts(title, sub)
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(16), dp(16))
            addView(box, weighted().apply { rightMargin = dp(12) })
            addView(sw)
            setOnClickListener { if (sw.isEnabled) sw.toggle() }
        }
        bind {
            sw.isChecked = get()
            val on = enabled()
            sw.isEnabled = on; row.alpha = if (on) 1f else 0.45f
        }
        return row
    }

    /** Row of pill buttons, one selected. */
    fun segmented(title: String, sub: String?, options: List<String>, get: () -> Int, set: (Int) -> Unit): View {
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        options.forEachIndexed { i, label ->
            row.addView(text(label, 14f, C.TEXT, bold = true).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(9), 0, dp(9))
                setOnClickListener { set(i); refresh() }
            }, weighted().apply { if (i > 0) leftMargin = dp(6) })
        }
        bind {
            for (i in 0 until row.childCount) {
                val v = row.getChildAt(i) as TextView
                val on = i == get()
                v.background = rounded(if (on) C.ACCENT else C.PILL, 18); v.setTextColor(if (on) Color.WHITE else C.TEXT)
            }
        }
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(18))
            addView(text(title, 17f, C.TEXT))
            if (sub != null) addView(text(sub, 13f, C.SUB).apply { setPadding(0, dp(2), 0, 0) })
            addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
    }

    /** List where one item has a check mark (like the Galaxy equalizer list). */
    fun choiceRows(options: List<String>, get: () -> Int, set: (Int) -> Unit): List<View> = options.mapIndexed { i, label ->
        val check = text("✓", 18f, C.ACCENT, bold = true)
        bind { check.visibility = if (get() == i) View.VISIBLE else View.INVISIBLE }
        LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
            addView(text(label, 17f, C.TEXT), weighted())
            addView(check)
            background = RippleDrawable(ColorStateList.valueOf(C.DIVIDER), null, null)
            setOnClickListener { set(i); refresh() }
        }
    }

    /** Slider row 0..max. Calls [set] when the user lets go. */
    fun slider(title: String, left: String, right: String, max: Int, get: () -> Int, set: (Int) -> Unit): View {
        val bar = SeekBar(a).apply {
            this.max = max
            progressTintList = ColorStateList.valueOf(C.ACCENT); thumbTintList = ColorStateList.valueOf(C.ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { set(progress) }
            })
        }
        bind { if (!bar.isPressed) bar.progress = get() }
        val labels = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(text(left, 13f, C.SUB), weighted())
            addView(text(right, 13f, C.SUB))
        }
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
            addView(text(title, 17f, C.TEXT))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            addView(labels)
        }
    }

    /** Big pill button; label and colour can follow state. */
    fun bigButton(label: () -> String, primary: () -> Boolean = { true }, onClick: () -> Unit): TextView =
        text("", 16f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { onClick(); refresh() }
            bind { text = label(); background = rounded(if (primary()) C.ACCENT else C.PILL, 28) }
        }

    /** Short explanatory text under a card. */
    fun note(s: String) = text(s, 13f, C.SUB).apply { setPadding(dp(22), dp(10), dp(22), 0) }

    fun confirm(title: String, message: String, action: String, onYes: () -> Unit) {
        AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title).setMessage(message)
            .setPositiveButton(action) { _, _ -> onYes(); refresh() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun pick(title: String, options: List<String>, selected: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setSingleChoiceItems(options.toTypedArray(), selected) { d, which -> d.dismiss(); onPick(which); refresh() }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

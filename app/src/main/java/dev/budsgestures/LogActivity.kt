package dev.budsgestures

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Full activity log: everything saved (survives disconnects and restarts), with details, copy, share and clear. */
class LogActivity : Activity() {

    companion object {
        fun copyToClipboard(ctx: Context, text: String) {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Galaxy Buds log", text))
            // Android 13+ shows its own "copied" confirmation
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(ctx, "Log copied", Toast.LENGTH_SHORT).show()
        }

        fun exportText(ctx: Context, details: Boolean): String = buildString {
            append("Galaxy Buds log – ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n")
            append("Connection: ${AppState.connection}\n\n")
            AppState.logLines(details, fullDate = true).forEach { append(hidePrivate(it)).append('\n') }
        }
    }

    private val bg = Color.parseColor("#000000")
    private val card = Color.parseColor("#17171A")
    private val pill = Color.parseColor("#26262B")
    private val textColor = Color.parseColor("#FAFAFA")
    private val sub = Color.parseColor("#9A9AA0")
    private val accent = Color.parseColor("#3E91FF")

    private lateinit var logView: TextView
    private lateinit var detailsButton: TextView
    private var showDetails = true
    private val refresh: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppState.init(this)
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(48), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "‹  Activity log"; textSize = 28f; setTextColor(textColor)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(4), dp(8), 0, dp(16))
            setOnClickListener { finish() }
        })

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        detailsButton = pillButton("") { showDetails = !showDetails; render() }
        buttons.addView(detailsButton, weighted())
        buttons.addView(pillButton("Copy") { copyToClipboard(this, exportText(this, showDetails)) }, weighted(left = 8))
        buttons.addView(pillButton("Share") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, exportText(this@LogActivity, showDetails))
            }, "Share log"))
        }, weighted(left = 8))
        buttons.addView(pillButton("Clear") {
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Clear the log?")
                .setMessage("This deletes all saved log entries.")
                .setPositiveButton("Clear") { _, _ -> AppState.clearLog() }
                .setNegativeButton("Cancel", null)
                .show()
        }, weighted(left = 8))
        root.addView(buttons)

        logView = TextView(this).apply {
            setTextColor(sub); textSize = 12f; typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.15f)
        }
        val logCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(card); cornerRadius = dp(26).toFloat() }
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(HorizontalScrollView(this@LogActivity).apply { addView(logView) })
        }
        root.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(logCard)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(14) })

        root.addView(TextView(this).apply {
            text = "Newest first · \"·\" marks detail lines · saved on the phone, kept after restarts"
            textSize = 12f; setTextColor(sub); gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); AppState.addListener(refresh); render() }
    override fun onPause() { AppState.removeListener(refresh); super.onPause() }

    private fun render() {
        detailsButton.text = if (showDetails) "Details: on" else "Details: off"
        val lines = AppState.logLines(showDetails, fullDate = true)
        logView.text = if (lines.isEmpty()) "Nothing logged yet" else lines.joinToString("\n")
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun weighted(left: Int = 0) =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(left) }

    private fun pillButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; setTextColor(textColor); gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(0, dp(11), 0, dp(11))
        background = GradientDrawable().apply { setColor(pill); cornerRadius = dp(20).toFloat() }
        setOnClickListener { onClick() }
        if (label == "Copy") setTextColor(accent)
    }
}

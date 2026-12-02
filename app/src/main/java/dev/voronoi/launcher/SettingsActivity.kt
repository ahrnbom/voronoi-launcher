package dev.voronoi.launcher

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/** Plain programmatic settings page; every change is saved immediately. */
class SettingsActivity : Activity() {
    private val dp: Float get() = resources.displayMetrics.density
    private val grey = 0xFF9E9E9E.toInt()
    private lateinit var col: LinearLayout
    private lateinit var store: Store

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        store = Store(this)
        val pad = (20 * dp).toInt()
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        col.addView(label("Launcher settings", 26f))

        header("App names in cells")
        row("Show app names", toggle(store.showLabels) { store.showLabels = it })
        slider("Text size", 8, 24, store.labelSp, "sp") { store.labelSp = it }

        header("Cells")
        slider("Padding between cells", 0, 16, store.gapPx, "px") { store.gapPx = it }
        row("White icons (off: original icons)", toggle(store.whiteIcons) { store.whiteIcons = it })

        header("Cell colors")
        col.addView(label("Tap an app to choose its color. Without a custom color, it's taken from the app's icon, or picked at random.", 13f, grey))
        val pkgs = store.items().map { it.pkg }.distinct().sortedBy { (Apps.forPkg(it)?.label ?: it).lowercase() }
        for (pkg in pkgs) {
            val swatch = View(this).apply { background = Squircle(Apps.color(store, pkg)) }
            row(Apps.forPkg(pkg)?.label ?: pkg, swatch, (32 * dp).toInt()).setOnClickListener {
                colorDialog(this, store, pkg) { swatch.background = Squircle(Apps.color(store, pkg)) }
            }
        }

        header("About")
        row("Version", label(packageManager.getPackageInfo(packageName, 0).versionName ?: "?", 16f, grey))
        row("Choose default home app", label("›", 22f)).setOnClickListener {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        }

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(col)
            setOnApplyWindowInsetsListener { v, i ->
                val s = i.getInsets(WindowInsets.Type.systemBars()); v.setPadding(0, s.top, 0, s.bottom); i
            }
        })
    }

    private fun label(t: String, size: Float, color: Int = Color.WHITE) =
        TextView(this).apply { text = t; textSize = size; setTextColor(color) }

    private fun header(t: String) = col.addView(label(t, 14f, 0xFFFFC857.toInt()).apply {
        setPadding(0, (28 * dp).toInt(), 0, (6 * dp).toInt())
    })

    private fun row(t: String, right: View, rightSize: Int = WRAP_CONTENT) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = (52 * dp).toInt()
        addView(label(t, 16f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(right, rightSize, rightSize)
        col.addView(this)
    }

    private fun toggle(on: Boolean, set: (Boolean) -> Unit) =
        Switch(this).apply { isChecked = on; setOnCheckedChangeListener { _, v -> set(v) } }

    private fun slider(name: String, min: Int, max: Int, value: Int, unit: String, set: (Int) -> Unit) {
        val t = label("$name: $value $unit", 16f)
        val s = SeekBar(this).apply {
            this.min = min; this.max = max; progress = value
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { t.text = "$name: $p $unit"; set(p) }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }
        col.addView(t, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = (12 * dp).toInt() })
        col.addView(s)
    }
}

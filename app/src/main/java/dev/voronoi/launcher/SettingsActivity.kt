package dev.voronoi.launcher

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.text.TextUtils
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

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
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        col.addView(label("Launcher settings", 26f))
        col.addView(label("Version $version", 13f, grey))

        header("App names in cells")
        row("Show app names", toggle(store.showLabels) { store.showLabels = it })
        slider("Text size", 8, 24, 1, store.labelSp, { "$it sp" }) { store.labelSp = it }

        header("Cells")
        slider("Padding between cells", 0, 16, 1, store.gapPx, { "$it px" }) { store.gapPx = it }
        row("White icons (off: original icons)", toggle(store.whiteIcons) { store.whiteIcons = it })
        val themeSwatch = View(this)
        val themeLabel = label("", 16f, grey)
        fun showTheme() {
            val t = store.themeColor
            themeSwatch.background = if (t != null) Squircle(t) else Squircle(stroke = grey, strokeWidth = 1.5f * dp)
            themeLabel.text = if (t != null) Store.hex(t) else "off"
            themeLabel.setPadding(0, 0, (10 * dp).toInt(), 0)
        }
        showTheme()
        row("Theme color", LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(themeLabel)
            addView(themeSwatch, (28 * dp).toInt(), (28 * dp).toInt())
        }).setOnClickListener {
            colorPicker(this, "Theme color", store.themeColor ?: Color.parseColor("#7B2D4B"), "No theme") { c ->
                store.themeColor = c
                showTheme()
            }
        }
        col.addView(label("One color for every cell. Each cell's own color comes back when the theme is off.", 13f, grey))

        header("Behavior")
        slider("Open/close animation", 0, 1000, 50, store.animMs, { if (it == 0) "off" else "$it ms" }) { store.animMs = it }
        row("Swipe down at the top opens notifications", toggle(store.pullDown) { store.pullDown = it })
        row("Show tips", toggle(store.tips) { store.tips = it })
        row("White rim on apps with notifications", toggle(store.notifRims) { on ->
            store.notifRims = on
            NotifListener.sync(this, on)
            if (on && !NotifListener.hasAccess(this)) {
                toast("Allow notification access for Voronoi")
                startActivity(NotifListener.accessIntent(this))
            }
        })
        col.addView(label("Needs notification access. If Android says it's a restricted setting, open App info → ⋮ → Allow restricted settings, then try again.", 13f, grey))

        header("Cell colors")
        col.addView(label("Tap an app to choose its color. Without a custom color, it's taken from the app's icon, or picked at random. While a theme color is on, these colors are kept but not shown.", 13f, grey))
        val names = store.items().associate { it.pkg to (if (it.folder) "📁 " + it.name.ifEmpty { "Folder" } else Apps.forPkg(it.pkg)?.label ?: it.pkg) }
        val pkgs = names.keys.sortedBy { names[it]!!.lowercase() }
        val colors = GridLayout(this).apply { columnCount = 2 }
        for (pkg in pkgs) {
            val swatch = View(this).apply { background = Squircle(Apps.ownColor(store, pkg)) }
            val name = label(names[pkg]!!, 15f).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding((10 * dp).toInt(), 0, (8 * dp).toInt(), 0)
            }
            val cell = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (48 * dp).toInt()
                addView(swatch, (28 * dp).toInt(), (28 * dp).toInt())
                addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            cell.setOnClickListener {
                colorDialog(this, store, pkg) { swatch.background = Squircle(Apps.ownColor(store, pkg)) }
            }
            // Two equal columns: width 0 + column weight 1.
            colors.addView(cell, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0 })
        }
        col.addView(colors, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        header("Layout")
        col.addView(label("A layout file holds your cells, colors and these settings. Widgets come along when the system allows it; otherwise add them again.", 13f, grey))
        row("Export layout…", label("›", 22f)).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, "voronoi-layout.json"), REQ_EXPORT)
        }
        row("Import layout…", label("›", 22f)).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"), REQ_IMPORT)  // many file pickers don't tag .json files as application/json
        }

        header("About")
        row("Version", label(version, 16f, grey))
        row("Source code", label("›", 22f)).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL)))
        }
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

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        try {
            when (requestCode) {
                REQ_EXPORT -> {
                    contentResolver.openOutputStream(uri, "wt")!!.use { it.write(store.exportJson().toByteArray()) }
                    toast("Layout exported")
                }
                REQ_IMPORT -> {
                    val json = contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
                    store.importJson(json)
                    toast("Layout imported")
                    recreate() // show the imported settings
                }
            }
        } catch (e: Exception) {
            toast(if (requestCode == REQ_IMPORT) "That isn't a Voronoi layout file" else "Couldn't write the file")
        }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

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

    /** SeekBar from [min] to [max] in steps of [step]; [fmt] renders the value. */
    private fun slider(name: String, min: Int, max: Int, step: Int, value: Int, fmt: (Int) -> String, set: (Int) -> Unit) {
        val t = label("$name: ${fmt(value)}", 16f)
        val s = SeekBar(this).apply {
            this.max = (max - min) / step
            progress = ((value - min) / step).coerceIn(0, this.max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    val v = min + p * step
                    t.text = "$name: ${fmt(v)}"
                    if (fromUser) set(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }
        col.addView(t, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = (12 * dp).toInt() })
        col.addView(s)
    }

    private companion object {
        const val REQ_EXPORT = 1
        const val REQ_IMPORT = 2
        const val SOURCE_URL = "https://github.com/ahrnbom/voronoi-launcher"
    }
}

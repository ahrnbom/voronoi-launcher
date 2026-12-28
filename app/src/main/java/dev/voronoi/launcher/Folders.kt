package dev.voronoi.launcher

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.BreakIterator

private val SUGGESTED = listOf(
    "⭐", "📁", "🙂", "❤️", "🏠", "💼", "💬", "🎵",
    "🎮", "📷", "🛒", "💰", "📚", "✈️", "🍔", "🛠️",
)

/**
 * A folder's pop-up: its emoji and name at the top (tap either to change it) and a grid of its
 * apps. Tap an app to open it, long-press it to take it out of the folder.
 */
class FolderDialog(
    private val ctx: Activity,
    private val store: Store,
    private val folder: Item,
    private val changed: () -> Unit,            // folder edited: save and redraw
    private val launch: (String, View) -> Unit, // open an app, animating from the given view
) {
    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Float) = (v * dp).toInt()
    private val icon = ImageView(ctx)
    private val title = TextView(ctx)
    private val grid = GridLayout(ctx).apply { columnCount = 4 }
    private lateinit var dialog: AlertDialog

    fun show() {
        icon.setPadding(px(10f), px(10f), px(10f), px(10f))
        icon.setOnClickListener { pickEmoji() }
        title.apply {
            textSize = 22f; setTextColor(Color.WHITE); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(px(14f), 0, 0, 0)
            setOnClickListener { rename() }
        }
        val header = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(icon, px(52f), px(52f))
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20f), px(20f), px(20f), px(8f))
            addView(header)
            if (store.tips) addView(TextView(ctx).apply {
                text = "Tap the icon or the name to change them. Long-press the folder on the home screen for more options."
                textSize = 13f; setTextColor(0xB3FFFFFF.toInt())
                setPadding(0, px(10f), 0, 0)
            })
            addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(16f) })
        }
        refreshHeader()
        fillGrid()
        dialog = AlertDialog.Builder(ctx).setView(ScrollView(ctx).apply { addView(column) }).show()
    }

    private fun refreshHeader() {
        val e = Apps.folderEntry(folder)
        icon.background = Squircle(Apps.color(store, folder.pkg))
        icon.setImageBitmap(e?.let { if (store.whiteIcons) it.white else it.original })
        title.text = folder.name.ifEmpty { "Folder" }
    }

    private fun fillGrid() {
        grid.removeAllViews()
        val apps = folder.apps.mapNotNull { Apps.get(it) }
        if (apps.isEmpty()) {
            grid.addView(TextView(ctx).apply {
                text = "Empty. Open the app drawer, long-press an app and drop it on this folder."
                textSize = 14f; setTextColor(0xB3FFFFFF.toInt())
            }, GridLayout.LayoutParams(GridLayout.spec(0), GridLayout.spec(0, 4)).apply { width = px(260f) })
            return
        }
        for (e in apps) {
            val image = ImageView(ctx).apply {
                val p = px(8f); setPadding(p, p, p, p)
                setImageBitmap(if (store.whiteIcons) e.white else e.original)
                background = if (store.whiteIcons) Squircle(Apps.color(store, e.pkg)) else null
            }
            val tile = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(px(4f), px(6f), px(4f), px(6f))
                addView(image, px(52f), px(52f))
                addView(TextView(ctx).apply {
                    text = e.label; textSize = 12f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                    setTextColor(0xEEFFFFFF.toInt())
                    gravity = Gravity.CENTER; setPadding(0, px(4f), 0, 0)
                }, MATCH_PARENT, WRAP_CONTENT)
                setOnClickListener { dialog.dismiss(); launch(e.comp, image) }
                setOnLongClickListener {
                    AlertDialog.Builder(ctx).setTitle(e.label)
                        .setItems(arrayOf("Remove from folder")) { _, _ ->
                            folder.apps.remove(e.comp)
                            changed()
                            fillGrid()
                        }
                        .show()
                    true
                }
            }
            // Four equal columns across the full width (width 0 + column weight 1), icon centred.
            grid.addView(tile, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f))
                .apply { width = 0 })
        }
    }

    fun rename() {
        val field = EditText(ctx).apply {
            setText(folder.name); setSelection(text.length)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        AlertDialog.Builder(ctx).setTitle("Folder name")
            .setView(LinearLayout(ctx).apply { setPadding(px(20f), px(8f), px(20f), 0); addView(field, MATCH_PARENT, WRAP_CONTENT) })
            .setPositiveButton("Save") { _, _ ->
                folder.name = field.text.toString().trim().ifEmpty { "Folder" }
                changed(); refreshHeader()
            }
            .setNegativeButton("Cancel", null)
            .show()
        field.requestFocus()
    }

    /** Any emoji: a few suggestions, or type/paste one (only the first character is kept). */
    fun pickEmoji() {
        lateinit var picker: AlertDialog
        fun use(e: String) { folder.emoji = e; picker.dismiss(); changed(); refreshHeader() }
        val suggestions = GridLayout(ctx).apply { columnCount = 8 }
        for (e in SUGGESTED) suggestions.addView(TextView(ctx).apply {
            text = e; textSize = 24f; gravity = Gravity.CENTER
            setOnClickListener { use(e) }
        }, GridLayout.LayoutParams().apply { width = px(38f); height = px(44f) })
        val field = EditText(ctx).apply { hint = "Or type an emoji"; isSingleLine = true }
        picker = AlertDialog.Builder(ctx).setTitle("Folder icon")
            .setView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(20f), px(8f), px(20f), 0)
                addView(suggestions)
                addView(field, MATCH_PARENT, WRAP_CONTENT)
            })
            .setPositiveButton("Use") { _, _ -> firstCharacter(field.text.toString())?.let { use(it) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** First user-perceived character (emoji sequences with joiners and modifiers stay whole). */
    private fun firstCharacter(s: String): String? {
        val t = s.trim(); if (t.isEmpty()) return null
        val chars = BreakIterator.getCharacterInstance().apply { setText(t) }
        return t.substring(0, chars.next().coerceAtLeast(1))
    }
}

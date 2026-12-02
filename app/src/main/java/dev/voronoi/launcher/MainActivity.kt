package dev.voronoi.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import kotlin.concurrent.thread
import kotlin.random.Random

class MainActivity : Activity(), VoronoiView.Host {

    override val items = mutableListOf<Item>()
    private lateinit var store: Store
    private lateinit var voronoi: VoronoiView
    private lateinit var scroll: ScrollView
    private lateinit var drawer: GridView
    private lateinit var editBtn: TextView
    private lateinit var midBtn: TextView
    private lateinit var awm: AppWidgetManager
    private lateinit var widgetHost: AppWidgetHost
    private val launcherApps by lazy { getSystemService(LauncherApps::class.java) }
    private var drawerApps = emptyList<AppEntry>()
    private var pendingWidget = -1
    private var dirty = true
    private val dp: Float get() = resources.displayMetrics.density

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, k -> if (k != "items") dirty = true }

    private val appsChanged = object : LauncherApps.Callback() {
        override fun onPackageRemoved(p: String, u: UserHandle) = loadApps()
        override fun onPackageAdded(p: String, u: UserHandle) = loadApps()
        override fun onPackageChanged(p: String, u: UserHandle) = loadApps()
        override fun onPackagesAvailable(p: Array<String>, u: UserHandle, r: Boolean) = loadApps()
        override fun onPackagesUnavailable(p: Array<String>, u: UserHandle, r: Boolean) = loadApps()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        store = Store(this)
        store.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        awm = AppWidgetManager.getInstance(this)
        widgetHost = AppWidgetHost(this, 0x766F72)
        buildUi()
        items += store.items()
        items.removeAll { it.widget && !attachWidget(it) }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { goBack(false) }
        launcherApps.registerCallback(appsChanged)
        loadApps()
    }

    override fun onStart() { super.onStart(); widgetHost.startListening() }
    override fun onStop() { super.onStop(); widgetHost.stopListening() }
    override fun onResume() { super.onResume(); if (dirty) applySettings() }

    override fun onDestroy() {
        launcherApps.unregisterCallback(appsChanged)
        store.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onDestroy()
    }

    /** Home button: while already on the launcher it closes things / scrolls to top. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (hasWindowFocus()) goBack(true) else { showDrawer(false); setEdit(false) }
    }

    private fun goBack(home: Boolean) {
        when {
            drawer.visibility == View.VISIBLE -> showDrawer(false)
            voronoi.editMode -> setEdit(false)
            else -> scroll.smoothScrollTo(0, 0)
        }
        if (home) { showDrawer(false); setEdit(false) }
    }

    // ---- UI ----------------------------------------------------------------------------------

    private fun buildUi() {
        val px = { v: Float -> (v * dp).toInt() }
        voronoi = VoronoiView(this, this)
        editBtn = button("edit") { setEdit(!voronoi.editMode) }
        midBtn = button("apps") { if (voronoi.editMode) pickWidget() else showDrawer(true) }
        val settingsBtn = button("settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        val bar = LinearLayout(this).apply {
            for (b in listOf(editBtn, midBtn, settingsBtn))
                addView(b, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(px(8f), 0, px(8f), 0) })
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(voronoi, MATCH_PARENT, WRAP_CONTENT)
            addView(bar, MATCH_PARENT, WRAP_CONTENT)
        }
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(column)
        }
        voronoi.scroller = scroll

        drawer = GridView(this).apply {
            numColumns = 4
            visibility = View.GONE
            isVerticalScrollBarEnabled = false
            setBackgroundColor(Color.BLACK)
            adapter = drawerAdapter
            setOnItemClickListener { _, _, i, _ -> showDrawer(false); launch(drawerApps[i].comp, null) }
            setOnItemLongClickListener { _, v, i, _ ->
                val icon = (v as ViewGroup).getChildAt(0)
                icon.startDragAndDrop(ClipData.newPlainText(DRAG_LABEL, drawerApps[i].comp), View.DragShadowBuilder(icon), null, 0)
                showDrawer(false)
                true
            }
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); addView(scroll); addView(drawer) }
        root.setOnApplyWindowInsetsListener { _, ins ->
            val s = ins.getInsets(WindowInsets.Type.systemBars())
            scroll.setPadding(0, s.top + px(4f), 0, 0)          // the black strip under the status bar
            bar.setPadding(px(8f), px(28f), px(8f), s.bottom + px(28f))
            drawer.setPadding(px(8f), s.top + px(16f), px(8f), s.bottom)
            ins
        }
        // The cells fill at least the visible area above the button bar.
        scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val m = scroll.height - scroll.paddingTop - bar.height
            if (m != voronoi.minH) { voronoi.minH = m; voronoi.post { voronoi.refresh() } }
        }
        setContentView(root)
    }

    private fun button(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 15f
        gravity = Gravity.CENTER
        val p = (13 * dp).toInt(); setPadding(0, p, 0, p)
        background = Squircle(stroke = Color.WHITE, strokeWidth = 1.2f * dp, corner = 0.45f)
        setOnClickListener { onClick() }
    }

    private val drawerAdapter = object : BaseAdapter() {
        override fun getCount() = drawerApps.size
        override fun getItem(i: Int) = drawerApps[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convert: View?, parent: ViewGroup?): View {
            val v = convert as? LinearLayout ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
                val p = (9 * dp).toInt()
                addView(ImageView(context).apply { setPadding(p, p, p, p) }, (56 * dp).toInt(), (56 * dp).toInt())
                addView(TextView(context).apply {
                    setTextColor(Color.WHITE); textSize = 12f; maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER; setPadding(p / 2, p / 2, p / 2, 0)
                }, MATCH_PARENT, WRAP_CONTENT)
            }
            val e = drawerApps[i]
            (v.getChildAt(0) as ImageView).apply {
                setImageBitmap(if (store.whiteIcons) e.white else e.original)
                background = if (store.whiteIcons) Squircle(Apps.color(store, e.pkg)) else null
            }
            (v.getChildAt(1) as TextView).text = e.label
            return v
        }
    }

    private fun showDrawer(on: Boolean) { drawer.visibility = if (on) View.VISIBLE else View.GONE }

    private fun setEdit(on: Boolean) {
        if (voronoi.editMode == on) return
        voronoi.editMode = on
        editBtn.text = if (on) "done" else "edit"
        midBtn.text = if (on) "+ widget" else "apps"
        if (on) Toast.makeText(this, "Hold a cell briefly, then drag to move its core", Toast.LENGTH_SHORT).show()
        else store.save(items)
    }

    private fun applySettings() {
        dirty = false
        voronoi.gap = store.gapPx.toFloat()
        voronoi.labels = store.showLabels
        voronoi.labelPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, store.labelSp.toFloat(), resources.displayMetrics)
        voronoi.whiteIcons = store.whiteIcons
        voronoi.refresh()
        drawerAdapter.notifyDataSetChanged()
    }

    // ---- apps --------------------------------------------------------------------------------

    private fun loadApps() {
        thread {
            Apps.load(applicationContext)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                drawerApps = Apps.list
                if (store.firstRun && items.isEmpty()) seed()
                prune()
                applySettings()
            }
        }
    }

    /** First run: scatter some apps over roughly one screen. */
    private fun seed() {
        Apps.list.shuffled().take(15).forEachIndexed { i, e ->
            items += Item(false, e.comp, -1,
                (i % 3 + 0.5f + Random.nextFloat() * 0.6f - 0.3f) / 3f,
                (i / 3 + 0.5f + Random.nextFloat() * 0.6f - 0.3f) * 0.4f)
        }
        store.save(items)
    }

    /** Drop cells whose app or widget provider was uninstalled. */
    private fun prune() {
        if (Apps.list.isEmpty()) return
        items.filter { if (it.widget) awm.getAppWidgetInfo(it.widgetId) == null else Apps.forPkg(it.pkg) == null }
            .forEach { remove(it) }
    }

    private fun remove(item: Item) {
        items.remove(item)
        if (item.widget) {
            voronoi.widgetView(item.widgetId)?.let { voronoi.removeView(it) }
            widgetHost.deleteAppWidgetId(item.widgetId)
        }
        store.save(items)
        voronoi.refresh()
    }

    private fun launch(comp: String, opts: Bundle?) {
        val cn = ComponentName.unflattenFromString(comp) ?: return
        try {
            launcherApps.startMainActivity(cn, Process.myUserHandle(), null, opts)
        } catch (e: Exception) {
            Toast.makeText(this, "Can't open this app", Toast.LENGTH_SHORT).show()
        }
    }

    // ---- VoronoiView.Host --------------------------------------------------------------------

    override fun color(pkg: String) = Apps.color(store, pkg)

    override fun onTap(item: Item, bounds: Rect) {
        val entry = if (item.widget) Apps.forPkg(item.pkg) else Apps.get(item.comp) ?: Apps.forPkg(item.pkg)
        val opts = ActivityOptions.makeScaleUpAnimation(voronoi, bounds.left, bounds.top, bounds.width(), bounds.height()).toBundle()
        entry?.let { launch(it.comp, opts) }
    }

    override fun onLongPress(item: Item) {
        val name = Apps.forPkg(item.pkg)?.label ?: item.pkg
        AlertDialog.Builder(this)
            .setTitle(if (item.widget) "$name widget" else name)
            .setItems(arrayOf("Edit layout", "Cell color…", "App info", "Remove from home")) { _, which ->
                when (which) {
                    0 -> setEdit(true)
                    1 -> colorDialog(this, store, item.pkg) { applySettings() }
                    2 -> ComponentName.unflattenFromString(item.comp)?.let {
                        launcherApps.startAppDetailsActivity(it, Process.myUserHandle(), null, null)
                    }
                    3 -> remove(item)
                }
            }
            .show()
    }

    override fun onMoved() = store.save(items)

    override fun onDrop(comp: String, x: Float, y: Float) {
        val w = voronoi.width.toFloat()
        items += Item(false, comp, -1, x / w + Random.nextFloat() * 1e-3f, y / w)
        store.save(items)
        voronoi.refresh()
    }

    // ---- widgets -----------------------------------------------------------------------------

    private fun attachWidget(item: Item): Boolean {
        val info = awm.getAppWidgetInfo(item.widgetId) ?: return false
        voronoi.addView(widgetHost.createView(this, item.widgetId, info).apply { tag = item.widgetId })
        return true
    }

    private fun pickWidget() {
        val list = awm.installedProviders
            .map { (Apps.forPkg(it.provider.packageName)?.label ?: it.provider.packageName) + ": " + it.loadLabel(packageManager) to it }
            .sortedBy { it.first.lowercase() }
        AlertDialog.Builder(this).setTitle("Add widget")
            .setItems(list.map { it.first }.toTypedArray()) { _, i -> bindWidget(list[i].second) }
            .show()
    }

    private fun bindWidget(info: AppWidgetProviderInfo) {
        pendingWidget = widgetHost.allocateAppWidgetId()
        if (awm.bindAppWidgetIdIfAllowed(pendingWidget, info.profile, info.provider, null)) configureWidget()
        else startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidget)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile), REQ_BIND)
    }

    private fun configureWidget() {
        val info = awm.getAppWidgetInfo(pendingWidget) ?: return
        val needsConfig = info.configure != null &&
            (info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) == 0
        if (!needsConfig) return addWidget()
        try {
            widgetHost.startAppWidgetConfigureActivityForResult(this, pendingWidget, 0, REQ_CONFIG, null)
        } catch (e: Exception) {
            addWidget()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (pendingWidget < 0) return
        if (resultCode != RESULT_OK) { widgetHost.deleteAppWidgetId(pendingWidget); pendingWidget = -1; return }
        if (requestCode == REQ_BIND) configureWidget() else addWidget()
    }

    /** New widgets appear in the middle of the visible part of the surface. */
    private fun addWidget() {
        val id = pendingWidget; pendingWidget = -1
        val w = voronoi.width.toFloat().coerceAtLeast(1f)
        val item = Item(true, awm.getAppWidgetInfo(id)?.provider?.flattenToString() ?: return, id,
            0.5f + Random.nextFloat() * 1e-3f, (scroll.scrollY + (scroll.height - scroll.paddingTop) / 2f) / w)
        items += item
        attachWidget(item)
        store.save(items)
        voronoi.refresh()
    }

    private companion object { const val REQ_BIND = 1; const val REQ_CONFIG = 2 }
}

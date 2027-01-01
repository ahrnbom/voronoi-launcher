package dev.voronoi.launcher

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.app.StatusBarManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.graphics.Color
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.random.Random

class MainActivity : Activity(), VoronoiView.Host {

    override val items = mutableListOf<Item>()
    private lateinit var store: Store
    private lateinit var voronoi: VoronoiView
    private lateinit var scroll: ScrollView
    private lateinit var launchOverlay: LaunchOverlay
    private lateinit var drawer: LinearLayout
    private lateinit var grid: GridView
    private lateinit var search: EditText
    private lateinit var editBtn: TextView
    private lateinit var midBtn: TextView
    private lateinit var settingsBtn: TextView
    private lateinit var banner: TextView
    private lateinit var awm: AppWidgetManager
    private lateinit var widgetHost: AppWidgetHost
    private val launcherApps by lazy { getSystemService(LauncherApps::class.java) }
    private var drawerApps = emptyList<AppEntry>()
    private var pendingWidget = -1
    private var dirty = true
    private var reloadPending = false
    // Reverse animation bookkeeping. A cell launched an app and the overlay covers the screen;
    // shrink it back only once we know the user really came back. Android 17 can resume the
    // launcher while the app is still opening, so onResume alone isn't proof.
    private var returning = false
    private var leftSinceLaunch = false  // onStop seen after the launch: the app really covered us
    private var launchedAt = 0L
    private var appsTapAt = 0L           // for double-tapping "apps"
    private var appsTapX = 0f
    private var appsTapY = 0f
    private val dp: Float get() = resources.displayMetrics.density

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (k == Store.IMPORTED) reloadPending = true else if (k != "items") dirty = true
    }

    private val appsChanged = object : LauncherApps.Callback() {
        override fun onPackageRemoved(p: String, u: UserHandle) = packagesChanged(p)
        override fun onPackageAdded(p: String, u: UserHandle) = packagesChanged(p)
        override fun onPackageChanged(p: String, u: UserHandle) = packagesChanged(p)
        override fun onPackagesAvailable(p: Array<String>, u: UserHandle, r: Boolean) = packagesChanged(*p)
        override fun onPackagesUnavailable(p: Array<String>, u: UserHandle, r: Boolean) = packagesChanged(*p)
    }

    // Icon work runs on one background thread, one job at a time. Package changes that happen
    // while the launcher isn't visible (app updates overnight, say) are saved up and handled
    // together when it comes back, instead of waking the CPU for each one.
    private val worker = Executors.newSingleThreadExecutor()
    private val changedPkgs = mutableSetOf<String>()
    private var visible = false

    private fun packagesChanged(vararg p: String) {
        changedPkgs += p
        if (visible) flushChanges()
    }

    private fun flushChanges() {
        if (changedPkgs.isEmpty()) return
        loadApps(changedPkgs.toSet())
        changedPkgs.clear()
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

    override fun onStart() {
        super.onStart()
        visible = true
        flushChanges()
        widgetHost.startListening()
        NotifListener.onChange = { showNotifications() }
        showNotifications()
    }

    override fun onStop() {
        super.onStop()
        visible = false
        if (returning) leftSinceLaunch = true
        widgetHost.stopListening()
        NotifListener.onChange = null
    }

    private fun showNotifications() {
        voronoi.notified = if (store.notifRims) NotifListener.active else emptySet()
    }

    override fun onResume() {
        super.onResume()
        if (reloadPending) reloadLayout() else if (dirty) applySettings()
        if (!returning) launchOverlay.clear()
        else if (leftSinceLaunch) playReturn()
        // else: resumed while the app is still opening; keep the cell color up.
    }

    /** Fallback for systems that never stop the launcher: back in front with focus, a while later. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && returning && SystemClock.uptimeMillis() - launchedAt > 1000) playReturn()
    }

    private fun playReturn() {
        returning = false
        leftSinceLaunch = false
        launchOverlay.animateTo(0f, store.animMs.toLong())
    }

    override fun onDestroy() {
        launcherApps.unregisterCallback(appsChanged)
        store.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        worker.shutdown()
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

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val px = { v: Float -> (v * dp).toInt() }
        voronoi = VoronoiView(this, this)
        editBtn = button("edit") { setEdit(!voronoi.editMode) }
        midBtn = button("apps") { if (voronoi.editMode) pickWidget() else showDrawer(true) }
        midBtn.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) { appsTapAt = e.eventTime; appsTapX = e.rawX; appsTapY = e.rawY }
            false
        }
        settingsBtn = button("settings") { if (voronoi.editMode) addFolder() else startActivity(Intent(this, SettingsActivity::class.java)) }
        val bar = LinearLayout(this).apply {
            for (b in listOf(editBtn, midBtn, settingsBtn))
                addView(b, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(px(8f), 0, px(8f), 0) })
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(voronoi, MATCH_PARENT, WRAP_CONTENT)
            addView(bar, MATCH_PARENT, WRAP_CONTENT)
        }
        scroll = PullScroll().apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(column)
        }
        voronoi.scroller = scroll

        grid = GridView(this).apply {
            numColumns = 4
            isVerticalScrollBarEnabled = false
            adapter = drawerAdapter
            setOnItemClickListener { _, v, i, _ -> launchFromDrawer(drawerApps[i], (v as ViewGroup).getChildAt(0)) }
            setOnItemLongClickListener { _, v, i, _ ->
                val icon = (v as ViewGroup).getChildAt(0)
                icon.startDragAndDrop(ClipData.newPlainText(DRAG_LABEL, drawerApps[i].comp), View.DragShadowBuilder(icon), null, 0)
                showDrawer(false)
                true
            }
        }
        search = EditText(this).apply {
            hint = "Search apps"
            setTextColor(Color.WHITE)
            setHintTextColor(0x99FFFFFF.toInt())
            textSize = 16f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO
            background = Squircle(stroke = Color.WHITE, strokeWidth = 1.2f * dp, corner = 0.45f)
            setPadding(px(16f), px(12f), px(16f), px(12f))
            doAfterTextChanged { filterApps() }
            setOnEditorActionListener { _, _, _ -> drawerApps.firstOrNull()?.let { launchFromDrawer(it) }; true }
        }
        drawer = DoubleTapDrawer().apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true // don't let touches fall through to the cells underneath
            setBackgroundColor(Color.BLACK)
            addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(search, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(px(8f), px(8f), px(8f), px(12f)) })
        }
        launchOverlay = LaunchOverlay(this)

        banner = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 14f
            setPadding(px(18f), px(10f), px(18f), px(10f))
            background = Squircle(0xEE202020.toInt(), 0x66FFFFFF, 1f * dp, 0.5f)
            visibility = View.GONE
            setOnClickListener { hideBanner.run() }
        }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(scroll); addView(drawer)
            addView(banner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            addView(launchOverlay)
        }
        root.setOnApplyWindowInsetsListener { _, ins ->
            val s = ins.getInsets(WindowInsets.Type.systemBars())
            val ime = ins.getInsets(WindowInsets.Type.ime())
            scroll.setPadding(0, s.top + px(4f), 0, 0)          // the black strip under the status bar
            bar.setPadding(px(8f), px(28f), px(8f), s.bottom + px(28f))
            drawer.setPadding(px(8f), s.top + px(16f), px(8f), maxOf(s.bottom, ime.bottom))
            (banner.layoutParams as FrameLayout.LayoutParams).setMargins(px(24f), s.top + px(12f), px(24f), 0)
            banner.requestLayout()
            ins
        }
        // The cells fill at least the visible area above the button bar.
        scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val m = scroll.height - scroll.paddingTop - bar.height
            if (m != voronoi.minH) { voronoi.minH = m; voronoi.post { voronoi.refresh() } }
        }
        setContentView(root)
    }

    /** ScrollView that opens the notification shade when pulled down while already at the top. */
    private inner class PullScroll : ScrollView(this@MainActivity) {
        private var x0 = 0f
        private var y0 = 0f
        private var armed = false

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            val handled = super.dispatchTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.x; y0 = e.y
                    armed = store.pullDown && scrollY == 0 && !voronoi.editMode && !voronoi.touchOnWidget && !launchOverlay.busy
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.y - y0
                    if (armed && scrollY == 0 && dy > 48 * dp && abs(e.x - x0) < dy / 2) { armed = false; expandNotifications() }
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> armed = false
            }
            return handled
        }
    }

    /**
     * There's no public API for this; StatusBarManager.expandNotificationsPanel() is a hidden
     * (greylisted, still allowed) method that most third-party launchers call the same way.
     */
    private fun expandNotifications() {
        try {
            val sbm = getSystemService(StatusBarManager::class.java)
            StatusBarManager::class.java.getMethod("expandNotificationsPanel").invoke(sbm)
        } catch (e: Exception) {
            message("Couldn't open notifications on this device")
        }
    }

    /** The drawer opens on the first tap of "apps"; a quick second tap in the same spot focuses search. */
    private inner class DoubleTapDrawer : LinearLayout(this@MainActivity) {
        private var swallow = false

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                val slop = ViewConfiguration.get(context).scaledDoubleTapSlop
                swallow = e.eventTime - appsTapAt < ViewConfiguration.getDoubleTapTimeout() &&
                    hypot(e.rawX - appsTapX, e.rawY - appsTapY) < slop
                if (swallow) { appsTapAt = 0; focusSearchField() }
            }
            if (swallow) return true
            return super.dispatchTouchEvent(e)
        }
    }

    private val hideBanner = Runnable {
        banner.animate().alpha(0f).setDuration(200).withEndAction { banner.visibility = View.GONE }
    }

    /**
     * A message at the top of the screen. (Toasts sit right on top of the buttons, and their
     * position can't be changed any more.) Tips are skipped when they're turned off in settings.
     */
    private fun message(text: String, tip: Boolean = false, long: Boolean = false) {
        if (tip && !store.tips) return
        banner.removeCallbacks(hideBanner)
        banner.animate().cancel()
        banner.text = text
        banner.alpha = 0f
        banner.visibility = View.VISIBLE
        banner.animate().alpha(1f).setDuration(150)
        banner.postDelayed(hideBanner, if (long) 5000L else 3000L)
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
                setIcon(if (store.whiteIcons) e.white else e.original)
                background = if (store.whiteIcons) Squircle(Apps.color(store, e.pkg)) else null
            }
            (v.getChildAt(1) as TextView).text = e.label
            return v
        }
    }

    /** Case- and accent-insensitive substring match; names starting with the query come first. */
    private fun filterApps() {
        val q = searchKey(search.text.trim())
        drawerApps = if (q.isEmpty()) Apps.list else Apps.list
            .filter { q in it.searchKey }
            .sortedBy { !it.searchKey.startsWith(q) }
        drawerAdapter.notifyDataSetChanged()
        grid.setSelection(0)
    }

    private fun focusSearchField() {
        search.requestFocus()
        search.windowInsetsController?.show(WindowInsets.Type.ime())
    }

    private fun showDrawer(on: Boolean) {
        if (on == (drawer.visibility == View.VISIBLE)) return
        drawer.visibility = if (on) View.VISIBLE else View.GONE
        if (!on) {
            search.windowInsetsController?.hide(WindowInsets.Type.ime())
            search.clearFocus()
            search.text.clear()
        }
    }

    private fun setEdit(on: Boolean) {
        if (voronoi.editMode == on) return
        voronoi.editMode = on
        editBtn.text = if (on) "done" else "edit"
        midBtn.text = if (on) "+ widget" else "apps"
        settingsBtn.text = if (on) "+ folder" else "settings"
        if (on) message("Hold a cell briefly, then drag its dot to reshape the cells. + widget and + folder add cells at the bottom.", tip = true, long = true)
        else {
            store.save(items)
            banner.removeCallbacks(hideBanner); hideBanner.run()
        }
    }

    private fun applySettings() {
        dirty = false
        voronoi.gap = store.gapPx.toFloat()
        voronoi.labels = store.showLabels
        voronoi.labelPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, store.labelSp.toFloat(), resources.displayMetrics)
        voronoi.whiteIcons = store.whiteIcons
        NotifListener.sync(this, store.notifRims) // also covers imported layouts
        showNotifications()
        voronoi.refresh()
        drawerAdapter.notifyDataSetChanged()
    }

    // ---- apps --------------------------------------------------------------------------------

    /** Reloads the app list; with [only], just those packages' icons are made again. */
    private fun loadApps(only: Set<String>? = null) {
        worker.execute {
            Apps.load(applicationContext, store, only)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (store.firstRun && items.isEmpty()) seed()
                filterApps()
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
    /** Drop cells whose app or widget provider was uninstalled, and uninstalled apps from folders. */
    private fun prune() {
        if (Apps.list.isEmpty()) return
        var changed = false
        for (f in items) if (f.folder && f.apps.removeAll { Apps.get(it) == null }) changed = true
        if (changed) store.save(items)
        items.filter { !it.folder && if (it.widget) awm.getAppWidgetInfo(it.widgetId) == null else Apps.forPkg(it.pkg) == null }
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

    /** Returns false if the app couldn't be started. */
    private fun launch(comp: String, opts: Bundle?): Boolean {
        val cn = ComponentName.unflattenFromString(comp) ?: return false
        return try {
            launcherApps.startMainActivity(cn, Process.myUserHandle(), null, opts)
            true
        } catch (e: Exception) {
            message("Can't open this app")
            false
        }
    }

    /**
     * Replaces the system's default sideways slide. Android ignores custom enter/exit animations
     * when a launch starts a new task (every launch from a home screen), but it does honor the
     * classic launcher "scale-up" style: the app grows out of [from] while fading in, and the
     * launcher stays put underneath. Starting from the whole screen leaves only the fade.
     */
    private fun launchOptions(from: View = window.decorView) =
        ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.width, from.height).toBundle()

    /** From the drawer the app grows out of the tapped icon. */
    private fun launchFromDrawer(e: AppEntry, from: View? = null) {
        showDrawer(false)
        launch(e.comp, if (from != null) launchOptions(from) else launchOptions())
    }

    // ---- VoronoiView.Host --------------------------------------------------------------------

    override fun color(pkg: String) = Apps.color(store, pkg)

    override fun onTap(index: Int) {
        if (launchOverlay.busy) return
        val item = items[index]
        if (item.folder) { openFolder(item); return }
        val entry = (if (item.widget) Apps.forPkg(item.pkg) else Apps.get(item.comp) ?: Apps.forPkg(item.pkg)) ?: return
        // Animation off (here or system-wide): no overlay at all, so nothing flashes.
        if (store.animMs <= 0 || !ValueAnimator.areAnimatorsEnabled()) { launch(entry.comp, launchOptions()); return }
        val poly = voronoi.polygon(index) ?: return
        val ctr = voronoi.center(index) ?: return
        if (poly.size < 6) return
        // VoronoiView -> launchOverlay coordinates (both measured in the window).
        val a = IntArray(2); val b = IntArray(2)
        voronoi.getLocationInWindow(a); launchOverlay.getLocationInWindow(b)
        launchOverlay.setCell(poly, ctr.x, ctr.y, (a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat(),
            voronoi.cellColor(index), voronoi.iconBitmap(index), voronoi.iconBox(index))
        launchOverlay.animateTo(1f, store.animMs.toLong()) {
            leftSinceLaunch = false
            launchedAt = SystemClock.uptimeMillis()
            returning = launch(entry.comp, launchOptions())
            if (!returning) launchOverlay.animateTo(0f, store.animMs.toLong())
            // If the app never shows up (and we never lose focus), don't stay covered.
            else launchOverlay.postDelayed({ if (returning && !leftSinceLaunch && hasWindowFocus()) playReturn() }, 3000)
        }
    }

    override fun onLongPress(item: Item) {
        if (item.folder) return folderMenu(item)
        val name = Apps.forPkg(item.pkg)?.label ?: item.pkg
        AlertDialog.Builder(this)
            .setTitle(if (item.widget) "$name widget" else name)
            .setItems(arrayOf("Edit layout", "Cell color…", "Icon style…", "App info", "Remove from home")) { _, which ->
                when (which) {
                    0 -> setEdit(true)
                    1 -> colorDialog(this, store, item.pkg) { applySettings() }
                    2 -> iconDialog(this, store, item.pkg, { Apps.icon(this, Apps.forPkg(item.pkg)?.comp ?: item.comp) }) { loadApps(setOf(item.pkg)) }
                    3 -> ComponentName.unflattenFromString(item.comp)?.let {
                        launcherApps.startAppDetailsActivity(it, Process.myUserHandle(), null, null)
                    }
                    4 -> remove(item)
                }
            }
            .show()
    }

    override fun onMoved() = store.save(items)

    override fun onDrop(comp: String, x: Float, y: Float) {
        val target = voronoi.cellAt(x, y)?.let { items[it] }
        if (target != null && target.folder) {
            if (comp !in target.apps) target.apps += comp
            store.save(items)
            voronoi.refresh()
            message("Added to ${target.name.ifEmpty { "Folder" }}")
            return
        }
        val w = voronoi.width.toFloat()
        items += Item(false, comp, -1, x / w + Random.nextFloat() * 1e-3f, y / w)
        store.save(items)
        voronoi.refresh()
    }

    // ---- imported layouts --------------------------------------------------------------------

    /**
     * Swap in a layout written by Settings → Import. Widget ids only mean something to this
     * install, so a widget is kept if its id still points at the same provider, re-bound if the
     * system lets us do that silently, and skipped otherwise.
     */
    private fun reloadLayout() {
        reloadPending = false
        setEdit(false)
        val oldIds = items.filter { it.widget }.map { it.widgetId }.toSet()
        oldIds.forEach { id -> voronoi.widgetView(id)?.let { voronoi.removeView(it) } }
        items.clear()
        items += store.items()
        var skipped = 0
        items.removeAll { item ->
            if (!item.widget) return@removeAll false
            val cn = ComponentName.unflattenFromString(item.comp)
            val sameWidget = item.widgetId in oldIds && cn != null && awm.getAppWidgetInfo(item.widgetId)?.provider == cn
            val ok = (sameWidget || rebind(item, cn)) && attachWidget(item)
            if (!ok) skipped++
            !ok
        }
        val keep = items.filter { it.widget }.map { it.widgetId }.toSet()
        (oldIds - keep).forEach { widgetHost.deleteAppWidgetId(it) }
        store.save(items)
        prune()
        applySettings()
        if (skipped > 0) message("Layout imported. Add $skipped widget(s) again with edit → + widget", long = true)
    }

    private fun rebind(item: Item, cn: ComponentName?): Boolean {
        if (cn == null) return false
        val id = widgetHost.allocateAppWidgetId()
        if (awm.bindAppWidgetIdIfAllowed(id, cn)) { item.widgetId = id; return true }
        widgetHost.deleteAppWidgetId(id)
        return false
    }

    // ---- widgets -----------------------------------------------------------------------------

    private fun attachWidget(item: Item): Boolean {
        val info = awm.getAppWidgetInfo(item.widgetId) ?: return false
        voronoi.addView(widgetHost.createView(this, item.widgetId, info).apply { tag = item.widgetId })
        return true
    }

    /** Widget picker with previews; rows (and their previews) are only built when scrolled into view. */
    private fun pickWidget() {
        val list = awm.installedProviders
            .map { (Apps.forPkg(it.provider.packageName)?.label ?: it.provider.packageName) + ": " + it.loadLabel(packageManager) to it }
            .sortedBy { it.first.lowercase() }
        val rows = arrayOfNulls<View>(list.size)
        val dialog = AlertDialog.Builder(this).setTitle("Add widget").setNegativeButton("Cancel", null).create()
        val listView = ListView(this).apply {
            divider = null
            adapter = object : BaseAdapter() {
                override fun getCount() = list.size
                override fun getItem(i: Int) = list[i]
                override fun getItemId(i: Int) = i.toLong()
                override fun getView(i: Int, convert: View?, parent: ViewGroup) =
                    rows[i] ?: widgetRow(list[i].first, list[i].second, parent).also { rows[i] = it }
            }
            setOnItemClickListener { _, _, i, _ -> dialog.dismiss(); bindWidget(list[i].second) }
        }
        dialog.setView(listView)
        dialog.show()
    }

    private fun widgetRow(label: String, info: AppWidgetProviderInfo, parent: ViewGroup): View {
        val px = { v: Float -> (v * dp).toInt() }
        // Previews are only for looking at: swallow touches so the row gets the click.
        val frame = object : FrameLayout(this) {
            override fun onInterceptTouchEvent(e: MotionEvent) = true
        }.apply {
            background = Squircle(Apps.color(store, info.provider.packageName))
            setPadding(px(8f), px(8f), px(8f), px(8f))
        }
        val w = info.minWidth.coerceIn(px(80f), px(280f)); val h = info.minHeight.coerceIn(px(48f), px(160f))
        frame.addView(widgetPreview(info, frame), FrameLayout.LayoutParams(w, h, Gravity.CENTER))
        val cells = if (info.targetCellWidth > 0 && info.targetCellHeight > 0) "  ${info.targetCellWidth}×${info.targetCellHeight}" else ""
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setPadding(px(20f), px(10f), px(20f), px(10f))
            addView(TextView(context).apply { text = label + cells; textSize = 15f; setPadding(0, 0, 0, px(6f)) })
            addView(frame, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }

    /** Best available preview: generated (Android 15+), preview layout, preview image, app icon. */
    private fun widgetPreview(info: AppWidgetProviderInfo, parent: ViewGroup): View {
        try {
            awm.getWidgetPreview(info.provider, info.profile, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
                ?.let { return it.apply(this, parent) }
        } catch (e: Exception) { /* fall through */ }
        if (info.previewLayout != 0) try {
            return RemoteViews(info.provider.packageName, info.previewLayout).apply(this, parent)
        } catch (e: Exception) { /* fall through */ }
        val image = info.loadPreviewImage(this, 0) ?: info.loadIcon(this, 0)
        return ImageView(this).apply { setImageDrawable(image); scaleType = ImageView.ScaleType.FIT_CENTER }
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

    /**
     * New widgets go below every other core, far enough down that their (full-width) cell is
     * tall enough for the widget. Then we scroll there and pulse the cell.
     */
    private fun addWidget() {
        val id = pendingWidget; pendingWidget = -1
        val info = awm.getAppWidgetInfo(id) ?: return
        val w = voronoi.width.toFloat().coerceAtLeast(1f)
        // Cell height we want, in screen widths. The cell reaches from halfway to the previous
        // bottom core down to the end of the surface, 0.22 widths below its own core.
        val need = max(0.4f, info.minHeight * 1.25f / w + 0.05f)
        val item = Item(true, info.provider.flattenToString(), id, 0.5f + Random.nextFloat() * 1e-3f, bottomY(need))
        items += item
        attachWidget(item)
        store.save(items)
        reveal(item)
    }

    /**
     * Core y (in screen widths) for a new cell below all others, so that its full-width cell is
     * about [need] tall: it reaches from halfway to the previous bottom core down to the end of
     * the surface, 0.22 widths below its own core.
     */
    private fun bottomY(need: Float): Float {
        val bottom = items.maxOfOrNull { it.y } ?: return need
        return bottom + max(0.3f, 2 * (need - 0.22f))
    }

    /** After adding a cell: scroll to the bottom once laid out, and pulse it. */
    private fun reveal(item: Item) {
        scroll.getChildAt(0).addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                v.removeOnLayoutChangeListener(this)
                scroll.smoothScrollTo(0, v.height)
                voronoi.highlight(item)
            }
        })
        voronoi.refresh()
    }

    // ---- folders -----------------------------------------------------------------------------

    /** New folder at the bottom, with a random color (none is stored) and a smiley. */
    private fun addFolder() {
        val item = Item.newFolder(0.5f + Random.nextFloat() * 1e-3f, bottomY(0.4f))
        items += item
        store.save(items)
        reveal(item)
    }

    private fun folderDialog(item: Item) = FolderDialog(this, store, item,
        changed = { store.save(items); voronoi.refresh() },
        launch = { comp, from -> launch(comp, launchOptions(from)) },
    )

    private fun openFolder(item: Item) = folderDialog(item).show()

    private fun folderMenu(item: Item) {
        val name = item.name.ifEmpty { "Folder" }
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(arrayOf("Open", "Rename…", "Change emoji…", "Icon style…", "Cell color…", "Edit layout", "Remove folder")) { _, which ->
                when (which) {
                    0 -> openFolder(item)
                    1 -> folderDialog(item).rename()
                    2 -> folderDialog(item).pickEmoji()
                    3 -> iconDialog(this, store, item.pkg, { Apps.emojiDrawable(item.emoji) }) { voronoi.refresh() }
                    4 -> colorDialog(this, store, item.pkg) { applySettings() }
                    5 -> setEdit(true)
                    6 -> AlertDialog.Builder(this)
                        .setMessage("Remove the folder \"$name\"? The apps in it stay installed and in the app drawer.")
                        .setPositiveButton("Remove") { _, _ -> remove(item) }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            .show()
    }

    private companion object { const val REQ_BIND = 1; const val REQ_CONFIG = 2 }
}

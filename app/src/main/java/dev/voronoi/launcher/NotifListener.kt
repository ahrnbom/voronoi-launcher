package dev.voronoi.launcher

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Tracks which packages have notifications showing, for the white cell rims. The component is
 * disabled in the manifest and only enabled while the setting is on, so it costs nothing when off.
 * Needs the user to grant notification access (Settings → Notification access).
 */
class NotifListener : NotificationListenerService() {

    override fun onListenerConnected() = update()
    override fun onListenerDisconnected() { active = emptySet(); onChange?.invoke() }
    override fun onNotificationPosted(sbn: StatusBarNotification) = update()
    override fun onNotificationRemoved(sbn: StatusBarNotification) = update()

    /** Ongoing notifications (music, navigation, screen recording…) don't count. */
    private fun update() {
        val all = try { activeNotifications } catch (e: Exception) { null } ?: return
        active = all.filter { !it.isOngoing }.map { it.packageName }.toSet()
        onChange?.invoke()
    }

    companion object {
        /** Packages with at least one dismissable notification. Updated on the main thread. */
        @Volatile var active: Set<String> = emptySet(); private set
        /** Set by MainActivity while it's visible. */
        var onChange: (() -> Unit)? = null

        private fun component(ctx: Context) = ComponentName(ctx, NotifListener::class.java)

        fun hasAccess(ctx: Context) =
            ctx.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(ctx))

        /** Settings screen where the user grants access to this listener. */
        fun accessIntent(ctx: Context): Intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(ctx).flattenToString())

        /** Enables/disables the service to match the setting (no-op if it already does). */
        fun sync(ctx: Context, on: Boolean) {
            val pm = ctx.packageManager
            val want = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (pm.getComponentEnabledSetting(component(ctx)) != want)
                pm.setComponentEnabledSetting(component(ctx), want, PackageManager.DONT_KILL_APP)
            if (on) try { NotificationListenerService.requestRebind(component(ctx)) } catch (e: Exception) { /* no access yet */ }
            else { active = emptySet(); onChange?.invoke() }
        }
    }
}

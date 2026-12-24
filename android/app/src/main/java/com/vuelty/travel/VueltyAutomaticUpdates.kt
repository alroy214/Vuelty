package com.vuelty.travel

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Passive foreground checks: no scheduled jobs, network requests to the OS, or permission dialogs. */
internal object VueltyAutomaticUpdates {
    const val openAction = "com.vuelty.travel.OPEN_SYSTEM_UPDATE"
    const val channelId = "system_updates"
    private const val notificationId = 7301
    private const val enabledKey = "automatic_update_check"
    private const val previewPackage = "com.vuelty.travel.preview"

    private fun prefs(context: Context) = context.getSharedPreferences("system_updates", Context.MODE_PRIVATE)
    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    fun supported(context: Context) = context.packageName == previewPackage &&
        context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) == PackageManager.PERMISSION_GRANTED

    fun enabled(context: Context) = prefs(context).getBoolean(enabledKey, false)

    /** Called only by the explicit checkbox control. Declaring a channel is not a permission request. */
    fun setEnabled(context: Context, enabled: Boolean) {
        if (enabled) {
            manager(context)?.createNotificationChannel(
                NotificationChannel(channelId, context.getString(R.string.system_updates_category),
                    NotificationManager.IMPORTANCE_DEFAULT)
            )
        } else {
            manager(context)?.cancel(notificationId)
        }
        prefs(context).edit().putBoolean(enabledKey, enabled).apply()
    }

    private fun notificationsAllowed(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager(context)?.areNotificationsEnabled() == true

    private fun channelAllowed(context: Context): Boolean =
        manager(context)?.getNotificationChannel(channelId)?.importance?.let {
            it != NotificationManager.IMPORTANCE_NONE
        } == true

    fun canNotify(context: Context) = notificationsAllowed(context) && channelAllowed(context)

    /** Expose Android settings only as an explicit user action, never from the observer. */
    fun notificationSettings(context: Context): Intent =
        if (notificationsAllowed(context)) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
        } else {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }

    private fun validatedNetwork(context: Context): Boolean {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return try {
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            val current = connectivity?.activeNetwork
            val capabilities = current?.let { connectivity?.getNetworkCapabilities(it) }
            capabilities?.let {
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } == true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun eligibility(context: Context, foreground: Boolean) = VueltyAutomaticPreviewEligibility(
        enabled = supported(context) && enabled(context),
        foreground = foreground,
        validatedNetwork = validatedNetwork(context),
        notificationsAllowed = notificationsAllowed(context),
        updateCategoryAllowed = channelAllowed(context),
    )

    private fun changes(context: Context) = callbackFlow {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        if (connectivity == null || !supported(context) ||
            context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED) {
            close()
            return@callbackFlow
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(Unit) }
            override fun onLost(network: Network) { trySend(Unit) }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { trySend(Unit) }
        }
        val preferences = prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == enabledKey) trySend(Unit)
        }
        try {
            // registerDefaultNetworkCallback observes an already selected default network.
            connectivity.registerDefaultNetworkCallback(callback)
        } catch (_: RuntimeException) {
            close()
            return@callbackFlow
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose {
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
            try { connectivity.unregisterNetworkCallback(callback) } catch (_: RuntimeException) { }
        }
    }.buffer(Channel.CONFLATED)

    suspend fun observe(context: Context, lifecycle: Lifecycle, onOffer: (VueltyPreviewOffer) -> Unit) {
        if (!supported(context)) return
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            changes(context).map { eligibility(context, true) }.distinctUntilChanged().collectLatest { gate ->
                if (!gate.permitsCheck()) return@collectLatest
                delay(400) // coalesce transitions while an existing network stabilizes
                val attempt = currentCoroutineContext()
                val live = { eligibility(context, attempt.isActive && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
                if (!live().permitsCheck()) return@collectLatest
                val offer = try {
                    withContext(Dispatchers.IO) {
                        if (!live().permitsCheck()) return@withContext null
                        val installed = VueltyPreviewPackages(context.applicationContext).installed()
                        VueltyPreviewDiscovery.findAutomatically(installed, live)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null // manual check remains available; no automatic error notification or retry loop
                }
                if (offer != null && live().permitsCheck()) {
                    postIfNew(context, offer)
                    if (live().permitsCheck()) onOffer(offer)
                }
            }
        }
    }

    @SuppressLint("MissingPermission") // Checked immediately before posting and caught on permission races.
    private fun postIfNew(context: Context, offer: VueltyPreviewOffer) {
        if (!canNotify(context) || !enabled(context)) return
        val preferences = prefs(context)
        val lastKey = "last_notified_" + offer.runtime.name
        if (preferences.getLong(lastKey, 0L) >= offer.build) return
        val open = Intent(context, MainActivity::class.java).setAction(openAction)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val action = PendingIntent.getActivity(context, notificationId, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(context.getString(R.string.system_updates_category))
            .setContentText(context.getString(R.string.automatic_update_available, offer.build))
            .setContentIntent(action)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        try {
            val manager = manager(context) ?: return
            manager.notify(notificationId, notification)
            preferences.edit().putLong(lastKey, offer.build).apply()
        } catch (_: SecurityException) {
            // A revoked permission does not become a posted notification or a new permission request.
        }
    }
}

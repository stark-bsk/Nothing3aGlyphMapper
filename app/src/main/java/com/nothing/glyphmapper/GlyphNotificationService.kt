package com.nothing.glyphmapper

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Collections

class GlyphNotificationService : NotificationListenerService() {

    companion object {
        private const val TAG = "GlyphNotifService"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var preferences: GlyphPreferences

    @Volatile
    private var currentSettings: GlyphSettings = GlyphSettings()

    @Volatile
    private var isListenerConnected = false

    @Volatile
    private var lastUnlockTime: Long = 0L

    private val acknowledgedKeys: MutableSet<String> =
        Collections.synchronizedSet(mutableSetOf())

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT) {
                lastUnlockTime = System.currentTimeMillis()
                acknowledgeCurrentNotifications()
                GlyphController.turnOff()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        preferences = GlyphPreferences(applicationContext)
        GlyphController.init(applicationContext)

        ContextCompat.registerReceiver(
            this,
            unlockReceiver,
            IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_EXPORTED
        )

        serviceScope.launch {
            preferences.settingsFlow.collectLatest { settings ->
                currentSettings = settings
                if (isListenerConnected) {
                    refreshGlyphs()
                }
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isListenerConnected = true
        refreshGlyphs()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isListenerConnected = false
        GlyphController.turnOff()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn != null && isLockedOrScreenOff() && sbn.postTime > lastUnlockTime) {
            acknowledgedKeys.remove(sbn.key)
        }
        refreshGlyphs()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        sbn?.key?.let { acknowledgedKeys.remove(it) }
        refreshGlyphs()
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(unlockReceiver)
        } catch (_: Exception) {
            // Receiver already unregistered
        }
        serviceScope.cancel()
        GlyphController.turnOff()
        super.onDestroy()
    }

    private fun isLockedOrScreenOff(): Boolean {
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isKeyguardLocked = keyguardManager?.isKeyguardLocked == true
        val isInteractive = powerManager?.isInteractive == true
        return isKeyguardLocked || !isInteractive
    }

    private fun acknowledgeCurrentNotifications() {
        val active = try {
            activeNotifications
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query activeNotifications on unlock", e)
            null
        } ?: return

        for (sbn in active) {
            acknowledgedKeys.add(sbn.key)
        }
    }

    private fun refreshGlyphs() {
        val settings = currentSettings
        if (!settings.masterEnabled || !isLockedOrScreenOff()) {
            GlyphController.turnOff()
            return
        }

        val active = try {
            activeNotifications
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query activeNotifications", e)
            null
        }

        if (active.isNullOrEmpty() || settings.mappings.isEmpty()) {
            GlyphController.turnOff()
            return
        }

        val stripModes = mutableMapOf<GlyphStrip, GlyphMode>()

        for (sbn in active) {
            if (sbn.key in acknowledgedKeys) continue
            val rule = settings.mappings[sbn.packageName] ?: continue
            for (strip in rule.strips) {
                val existing = stripModes[strip]
                // Prioritize PULSE if two active notifications map to the same strip with different modes
                if (existing == null || (existing == GlyphMode.SOLID && rule.mode == GlyphMode.PULSE)) {
                    stripModes[strip] = rule.mode
                }
            }
        }

        if (stripModes.isEmpty()) {
            GlyphController.turnOff()
        } else {
            GlyphController.updateActiveStrips(
                context = applicationContext,
                stripModes = stripModes,
                shouldContinue = { isLockedOrScreenOff() && currentSettings.masterEnabled }
            )
        }
    }
}

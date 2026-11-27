package com.nothing.glyphmapper

import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.nothing.ketchum.Common
import com.nothing.ketchum.Glyph
import com.nothing.ketchum.GlyphFrame
import com.nothing.ketchum.GlyphManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * Singleton controller for the Nothing Phone (3a) / (3a) Pro strip-based Glyph Interface.
 *
 * Uses KetchumSDK's GlyphManager, GlyphFrame, Glyph.Code_24111, and Common.is24111().
 */
object GlyphController {

    private const val TAG = "GlyphController"
    private const val MAX_BRIGHTNESS = 4095
    private const val MIN_PULSE_BRIGHTNESS = 200
    private const val PULSE_FRAME_INTERVAL_MS = 40L
    private const val PULSE_PHASE_STEP = 0.14

    private val STRIP_A_CHANNELS = intArrayOf(
        Glyph.Code_24111.A_1,
        Glyph.Code_24111.A_2,
        Glyph.Code_24111.A_3,
        Glyph.Code_24111.A_4,
        Glyph.Code_24111.A_5,
        Glyph.Code_24111.A_6,
        Glyph.Code_24111.A_7,
        Glyph.Code_24111.A_8,
        Glyph.Code_24111.A_9,
        Glyph.Code_24111.A_10,
        Glyph.Code_24111.A_11
    )

    private val STRIP_B_CHANNELS = intArrayOf(
        Glyph.Code_24111.B_1,
        Glyph.Code_24111.B_2,
        Glyph.Code_24111.B_3,
        Glyph.Code_24111.B_4,
        Glyph.Code_24111.B_5
    )

    private val STRIP_C_CHANNELS = intArrayOf(
        Glyph.Code_24111.C_1,
        Glyph.Code_24111.C_2,
        Glyph.Code_24111.C_3,
        Glyph.Code_24111.C_4,
        Glyph.Code_24111.C_5,
        Glyph.Code_24111.C_6,
        Glyph.Code_24111.C_7,
        Glyph.Code_24111.C_8,
        Glyph.Code_24111.C_9,
        Glyph.Code_24111.C_10,
        Glyph.Code_24111.C_11,
        Glyph.Code_24111.C_12,
        Glyph.Code_24111.C_13,
        Glyph.Code_24111.C_14,
        Glyph.Code_24111.C_15,
        Glyph.Code_24111.C_16,
        Glyph.Code_24111.C_17,
        Glyph.Code_24111.C_18,
        Glyph.Code_24111.C_19,
        Glyph.Code_24111.C_20
    )

    private val lock = Any()
    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var glyphManager: GlyphManager? = null

    @Volatile
    private var isInitialized = false

    @Volatile
    private var isServiceConnected = false

    @Volatile
    private var isSessionOpen = false

    @Volatile
    private var pendingStripModes: Map<GlyphStrip, GlyphMode>? = null

    @Volatile
    private var pulseJob: Job? = null

    private val callback = object : GlyphManager.Callback {
        override fun onServiceConnected(componentName: ComponentName?) {
            synchronized(lock) {
                isServiceConnected = true
                val gm = glyphManager ?: return
                try {
                    if (Common.is24111()) {
                        gm.register(Glyph.DEVICE_24111)
                    } else {
                        Log.w(TAG, "Device is not Phone (3a) [24111]; attempting DEVICE_24111 registration.")
                        gm.register(Glyph.DEVICE_24111)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to register GlyphManager for DEVICE_24111", e)
                }

                val pending = pendingStripModes
                if (pending != null) {
                    pendingStripModes = null
                    applyStripModesLocked(pending)
                }
            }
        }

        override fun onServiceDisconnected(componentName: ComponentName?) {
            pulseJob?.cancel()
            pulseJob = null
            synchronized(lock) {
                isServiceConnected = false
                if (isSessionOpen) {
                    try {
                        glyphManager?.closeSession()
                    } catch (e: Exception) {
                        Log.e(TAG, "Error closing session on disconnect", e)
                    }
                }
                isSessionOpen = false
            }
        }
    }

    fun init(context: Context) {
        synchronized(lock) {
            if (isInitialized && glyphManager != null) return
            try {
                val gm = GlyphManager.getInstance(context.applicationContext)
                glyphManager = gm
                gm.init(callback)
                isInitialized = true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize GlyphManager", e)
                isInitialized = false
            }
        }
    }

    fun isPhone3a(): Boolean = try {
        Common.is24111()
    } catch (e: Exception) {
        false
    }

    /**
     * Updates the Phone (3a) Glyph strips according to [stripModes].
     * - If empty, turns off all strips and closes the session.
     * - If all active strips are SOLID, illuminates them statically with zero background loop.
     * - If any active strip is PULSE, runs a cancellable coroutine loop that smoothly pulses
     *   PULSE strips on a sine wave while holding SOLID strips at constant brightness.
     */
    fun updateActiveStrips(
        context: Context,
        stripModes: Map<GlyphStrip, GlyphMode>
    ) {
        if (stripModes.isEmpty()) {
            turnOff()
            return
        }

        val snapshot = stripModes.toMap()
        synchronized(lock) {
            if (!isInitialized || glyphManager == null) {
                pendingStripModes = snapshot
                init(context)
                return
            }

            if (!isServiceConnected) {
                pendingStripModes = snapshot
                return
            }

            applyStripModesLocked(snapshot)
        }
    }

    private fun applyStripModesLocked(stripModes: Map<GlyphStrip, GlyphMode>) {
        pulseJob?.cancel()
        pulseJob = null

        val hasPulse = stripModes.values.any { it == GlyphMode.PULSE }
        if (!hasPulse) {
            renderFrameLocked(stripModes, pulseBrightness = MAX_BRIGHTNESS)
            return
        }

        pulseJob = controllerScope.launch {
            var phase = 0.0
            while (isActive) {
                val normalized = (sin(phase) + 1.0) / 2.0
                val pulseBrightness = (
                    MIN_PULSE_BRIGHTNESS +
                        normalized * (MAX_BRIGHTNESS - MIN_PULSE_BRIGHTNESS)
                    ).toInt().coerceIn(MIN_PULSE_BRIGHTNESS, MAX_BRIGHTNESS)

                synchronized(lock) {
                    if (!isServiceConnected) return@synchronized
                    renderFrameLocked(stripModes, pulseBrightness = pulseBrightness)
                }

                phase += PULSE_PHASE_STEP
                if (phase >= 2.0 * PI) {
                    phase -= 2.0 * PI
                }
                delay(PULSE_FRAME_INTERVAL_MS)
            }
        }
    }

    private fun renderFrameLocked(
        stripModes: Map<GlyphStrip, GlyphMode>,
        pulseBrightness: Int
    ) {
        val gm = glyphManager ?: return
        if (!isServiceConnected) return

        try {
            if (!isSessionOpen) {
                gm.openSession()
                isSessionOpen = true
            }

            val builder = gm.getGlyphFrameBuilder() ?: GlyphFrame.Builder(Glyph.DEVICE_24111)

            for ((strip, mode) in stripModes) {
                val brightness = if (mode == GlyphMode.PULSE) pulseBrightness else MAX_BRIGHTNESS
                val channels = channelsForStrip(strip)
                for (channel in channels) {
                    builder.buildChannel(channel, brightness)
                }
            }

            val frame = builder.build()
            gm.toggle(frame)
        } catch (e: Exception) {
            Log.e(TAG, "Error rendering Glyph frame", e)
        }
    }

    private fun channelsForStrip(strip: GlyphStrip): IntArray = when (strip) {
        GlyphStrip.STRIP_A -> STRIP_A_CHANNELS
        GlyphStrip.STRIP_B -> STRIP_B_CHANNELS
        GlyphStrip.STRIP_C -> STRIP_C_CHANNELS
    }

    fun turnOff() {
        pulseJob?.cancel()
        pulseJob = null
        synchronized(lock) {
            pendingStripModes = null
            val gm = glyphManager ?: return
            try {
                if (isServiceConnected && isSessionOpen) {
                    gm.turnOff()
                    gm.closeSession()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error turning off / closing Glyph session", e)
            } finally {
                isSessionOpen = false
            }
        }
    }

    fun turnOffAndClose() = turnOff()

    fun unInit() {
        turnOff()
        synchronized(lock) {
            try {
                if (isInitialized) {
                    glyphManager?.unInit()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error uninitializing GlyphManager", e)
            } finally {
                isInitialized = false
                isServiceConnected = false
                glyphManager = null
            }
        }
    }
}

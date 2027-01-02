package com.trulysuite.truly_pocket_guard

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import com.trulysuite.truly_overlay.OverlayWindows
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodChannel

/**
 * Truly Pocket Dial Protector's native side (the user asked, 2026-11-17):
 *
 *   trulysuite/pocket_guard  `status` -> {on, running, overlay, hasSensor,
 *                            near, guard (none | pocket | idle),
 *                            idleMinutes, idleDue, activeSince,
 *                            touchesSeen} (times wall-clock ms, 0 for none);
 *                            `setOn` {on} -> the protection started or
 *                            stopped, true when it is running as asked;
 *                            `setIdleMinutes` {minutes, 0 off} -> kept, the
 *                            idle time timed again;
 *                            `tryIdle` -> the protection screen shown now as
 *                            idle brings it (the service must be running).
 *
 * "Display over other apps" is truly_permissions'.
 */
class TrulyPocketGuardPlugin : FlutterPlugin {
    private var channel: MethodChannel? = null
    private var app: Context? = null

    override fun onAttachedToEngine(engine: FlutterPlugin.FlutterPluginBinding) {
        app = engine.applicationContext
        channel = MethodChannel(engine.binaryMessenger, "trulysuite/pocket_guard").apply {
            setMethodCallHandler { call, result ->
                val context = app
                if (context == null) {
                    result.success(null)
                    return@setMethodCallHandler
                }
                when (call.method) {
                    "status" -> result.success(status(context))
                    "setOn" -> {
                        val on = call.argument<Boolean>("on") == true
                        PocketSettings.setOn(context, on)
                        if (on) {
                            result.success(PocketService.start(context))
                        } else {
                            PocketService.stop(context)
                            result.success(true)
                        }
                    }
                    "setIdleMinutes" -> {
                        val minutes = call.argument<Number>("minutes")?.toFloat()
                            ?: PocketSettings.DEFAULT_IDLE_MINUTES
                        PocketSettings.setIdleMinutes(context, minutes)
                        PocketService.instance?.scheduleIdle()
                        result.success(PocketSettings.idleMinutesChosen(context).toDouble())
                    }
                    "setCoverDelayOn" -> {
                        PocketSettings.setCoverDelayOn(context, call.argument<Boolean>("on") == true)
                        result.success(PocketSettings.coverDelayOn(context))
                    }
                    "setUncoverDelayOn" -> {
                        PocketSettings.setUncoverDelayOn(context, call.argument<Boolean>("on") == true)
                        result.success(PocketSettings.uncoverDelayOn(context))
                    }
                    "setCoverDelayMs" -> {
                        PocketSettings.setCoverDelayMs(context, call.argument<Number>("ms")?.toInt()
                            ?: PocketSettings.DEFAULT_COVER_DELAY_MS)
                        result.success(PocketSettings.coverDelayChosen(context))
                    }
                    "setUncoverDelayMs" -> {
                        PocketSettings.setUncoverDelayMs(context, call.argument<Number>("ms")?.toInt()
                            ?: PocketSettings.DEFAULT_UNCOVER_DELAY_MS)
                        result.success(PocketSettings.uncoverDelayChosen(context))
                    }
                    // One end delay each (the user asked, 2026-11-22).
                    "setProximityEndDelayMs" -> {
                        val ms = call.argument<Number>("ms")?.toInt()
                            ?: PocketSettings.DEFAULT_END_DELAY_MS
                        PocketSettings.setProximityEndDelayMs(context, ms)
                        result.success(PocketSettings.proximityEndDelayMs(context))
                    }
                    "setIdleEndDelayMs" -> {
                        val ms = call.argument<Number>("ms")?.toInt()
                            ?: PocketSettings.DEFAULT_END_DELAY_MS
                        PocketSettings.setIdleEndDelayMs(context, ms)
                        result.success(PocketSettings.idleEndDelayMs(context))
                    }
                    "setProximityOn" -> {
                        PocketSettings.setProximityOn(context, call.argument<Boolean>("on") == true)
                        PocketService.instance?.proximityChanged()
                        result.success(PocketSettings.proximityOn(context))
                    }
                    "setIdleOn" -> {
                        PocketSettings.setIdleOn(context, call.argument<Boolean>("on") == true)
                        PocketService.instance?.scheduleIdle()
                        result.success(PocketSettings.idleOn(context))
                    }
                    "setWakeTaps" -> {
                        val taps = call.argument<Number>("taps")?.toInt()
                            ?: PocketSettings.DEFAULT_WAKE_TAPS
                        PocketSettings.setWakeTaps(context, taps)
                        result.success(PocketSettings.wakeTaps(context))
                    }
                    "tryIdle" -> result.success(PocketService.instance?.tryIdle() == true)
                    else -> result.notImplemented()
                }
            }
        }
    }

    override fun onDetachedFromEngine(engine: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
        app = null
    }

    private fun status(context: Context): Map<String, Any?> {
        val s = PocketService.instance
        val sensor = s?.hasSensor
            ?: ((context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)
                ?.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null)
        return mapOf(
            "on" to PocketSettings.on(context),
            "running" to (s != null),
            "overlay" to OverlayWindows.allowed(context),
            "hasSensor" to sensor,
            "near" to (s?.near == true),
            "guard" to PocketGuard.reason,
            "idleMinutes" to PocketSettings.idleMinutesChosen(context).toDouble(),
            "idleOn" to PocketSettings.idleOn(context),
            "proximityOn" to PocketSettings.proximityOn(context),
            "proximityEndDelayMs" to PocketSettings.proximityEndDelayMs(context),
            "idleEndDelayMs" to PocketSettings.idleEndDelayMs(context),
            "coverDelayMs" to PocketSettings.coverDelayChosen(context),
            "uncoverDelayMs" to PocketSettings.uncoverDelayChosen(context),
            "coverDelayOn" to PocketSettings.coverDelayOn(context),
            "uncoverDelayOn" to PocketSettings.uncoverDelayOn(context),
            "wakeTaps" to PocketSettings.wakeTaps(context),
            "idleDue" to (s?.idleDueWall ?: 0L),
            "activeSince" to (s?.activeSinceWall ?: 0L),
            "touchesSeen" to (s?.touchesSeen ?: 0L),
            "tapsWatched" to (s?.tapsWatched == true),
            "recording" to (s?.recording == true),
        )
    }
}

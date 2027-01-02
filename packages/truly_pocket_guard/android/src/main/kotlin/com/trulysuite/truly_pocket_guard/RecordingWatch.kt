package com.trulysuite.truly_pocket_guard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.trulysuite.truly_overlay.OverlayWindows
import java.util.function.Consumer

/**
 * Something is being recorded, so the protection screen holds off (the user
 * asked, 2026-11-18: "Can pocket app detect when a video or a screen capture
 * is being recorded ... Yes hold off protection screen"). The protection is
 * a full-screen page: over a camera app it would pause it and could stop the
 * recording.
 *
 * Three signs, none needing a permission the user is asked for:
 * - a camera in use by any app (Android's camera availability; not which
 *   app, nor photo or video), except during a call, which the user wants
 *   covered (2026-11-18), so a video call does not count;
 * - the screen being recorded with this app's windows in it (Android 15+,
 *   DETECT_SCREEN_RECORDING, a normal permission): the tap watcher's window
 *   is always on screen while idle protection is on, so any recording;
 * - Truly Suite Screen Capture saying it records ([ACTION], only between our
 *   release-signed apps, [PERMISSION]), for phones before Android 15.
 *
 * [onChange] is told on the main thread whenever [recording] changes.
 */
class RecordingWatch(
    private val context: Context,
    private val onChange: (Boolean) -> Unit,
) {
    companion object {
        /** Sent by truly_screen_record's ScreenRecordService, extra "on". */
        const val ACTION = "com.trulysuite.action.SCREEN_RECORDING"

        /** Signature permission: our release-signed apps only. */
        const val PERMISSION = "com.trulysuite.permission.RECORDING_STATE"
    }

    private val main = Handler(Looper.getMainLooper())
    private val camerasInUse = mutableSetOf<String>()
    private var screenRecorded = false
    private var ourCapture = false
    private var started = false

    var recording = false
        private set

    private val cameras = object : CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(cameraId: String) {
            camerasInUse.add(cameraId)
            update()
        }

        override fun onCameraAvailable(cameraId: String) {
            camerasInUse.remove(cameraId)
            update()
        }
    }

    private val screenCallback: Consumer<Int>? =
        if (Build.VERSION.SDK_INT >= 35) {
            Consumer { state ->
                main.post {
                    screenRecorded = state == WindowManager.SCREEN_RECORDING_STATE_VISIBLE
                    update()
                }
            }
        } else {
            null
        }

    private val capture = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            ourCapture = intent.getBooleanExtra("on", false)
            update()
        }
    }

    fun start() {
        if (started) return
        started = true
        try {
            (context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager)
                ?.registerAvailabilityCallback(cameras, main)
        } catch (e: Exception) {
            Log.w(PocketSettings.TAG, "camera watch: $e")
        }
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                val wm = context.getSystemService(WindowManager::class.java)
                val now = wm.addScreenRecordingCallback(context.mainExecutor, screenCallback!!)
                screenRecorded = now == WindowManager.SCREEN_RECORDING_STATE_VISIBLE
            } catch (e: Exception) {
                Log.w(PocketSettings.TAG, "screen recording watch: $e")
            }
        }
        ContextCompat.registerReceiver(
            context, capture, IntentFilter(ACTION), PERMISSION, main,
            ContextCompat.RECEIVER_EXPORTED,
        )
        update()
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            (context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager)
                ?.unregisterAvailabilityCallback(cameras)
        } catch (_: Exception) {
        }
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                context.getSystemService(WindowManager::class.java)
                    .removeScreenRecordingCallback(screenCallback!!)
            } catch (_: Exception) {
            }
        }
        try {
            context.unregisterReceiver(capture)
        } catch (_: Exception) {
        }
        camerasInUse.clear()
        screenRecorded = false
        ourCapture = false
        recording = false
    }

    /** Looked at again (a call may have started or ended). */
    fun update() {
        val now = (camerasInUse.isNotEmpty() && !OverlayWindows.callGoingOn(context)) ||
            screenRecorded || ourCapture
        if (now != recording) {
            recording = now
            Log.i(PocketSettings.TAG, "recording: $now")
            onChange(now)
        }
    }
}

package com.trulysuite.truly_pocket_guard

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.trulysuite.truly_overlay.FullScreenWatch
import com.trulysuite.truly_overlay.TapWatch

/**
 * The protection (the user asked, 2026-11-17: "make it go into that mode
 * immediately when proximity is detected, and immediately remove it when
 * proximity is removed ... The other way the protection screen appears is
 * if our truly awake idle detection detects idle time of 2 minutes by
 * default"): a foreground service, so Android does not stop it.
 *
 * While the screen is on it listens to the proximity sensor: covered, the
 * protection screen ([PocketGuard.POCKET]) comes up at once; uncovered, it
 * goes at once, and the app opens if its checkbox was ticked. While the
 * phone is unlocked it also watches the taps (truly_overlay's TapWatch,
 * shared with Truly Awake): the idle time with no burst of taps brings the
 * protection screen up too ([PocketGuard.IDLE]), until the quick taps (3 to begin with).
 * The screen going off takes it away and stops both.
 *
 * While something is full screen (a game, a video; truly_overlay's
 * FullScreenWatch) the idle protection holds off and the sensor must stay
 * covered [FULL_SCREEN_COVER_MS] (the user, 2026-12-28: both protections
 * interrupted games).
 */
class PocketService : Service() {

    companion object {
        /** The running service, for the plugin (same process, main thread). */
        @Volatile
        var instance: PocketService? = null
            private set

        private const val CHANNEL = "truly_pocket_guard"
        private const val NOTE = 7401

        /** How often a protection that is up is checked to be on screen. */
        private const val GUARD_CHECK_MS = 5_000L

        /**
         * How long the sensor must stay covered while something is full
         * screen, at least: a hand holding the phone sideways to play passes
         * over it, a pocket stays.
         */
        private const val FULL_SCREEN_COVER_MS = 3_000L

        /** Starts (or refreshes) the protection; false when Android refused. */
        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, PocketService::class.java))
            true
        } catch (e: Exception) {
            Log.w(PocketSettings.TAG, "start: $e")
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PocketService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var sensors: SensorManager? = null
    private var proximity: Sensor? = null
    private var listening = false

    /** The sensor says covered now. */
    var near = false
        private set

    /** The phone is unlocked and in use (the idle clock runs). */
    private var unlocked = false

    /** When the user last counted as active, elapsedRealtime; 0: none. */
    private var activeAt = 0L

    /** When the idle time runs out, wall clock ms; 0 when it is not timed. */
    var idleDueWall = 0L
        private set

    /** When the user last counted as active, wall clock ms. */
    var activeSinceWall = 0L
        private set

    private var taps: TapWatch? = null

    /**
     * A video or the screen being recorded: no protection screen meanwhile
     * (the user asked, 2026-11-18: "hold off protection screen"); one up
     * goes at once, and once it ends the protection is looked at again.
     */
    private val recordings = RecordingWatch(this) { on -> recordingChanged(on) }

    /** Held off now: something is being recorded. */
    val recording: Boolean get() = recordings.recording

    private fun recordingChanged(on: Boolean) {
        if (on) {
            if (PocketGuard.reason != PocketGuard.NONE) {
                main.removeCallbacks(guardWatch)
                PocketGuard.hide(this, immediate = true)
            }
        } else {
            // Still in a pocket: covered again; in use: the idle time from now.
            if (near && listening) covered()
            if (unlocked) active()
        }
    }

    /**
     * Something full screen (2026-12-28). The protection page is full screen
     * itself, so this only counts while no protection is up
     * ([fullScreenApp]). When it ends the idle time starts from then.
     */
    private val fullScreens = FullScreenWatch(this) { on ->
        if (!on && unlocked) active()
    }

    /** Another app is full screen now: a game or a video. */
    private fun fullScreenApp(): Boolean =
        PocketGuard.reason == PocketGuard.NONE && fullScreens.fullScreen

    /** Looked at afresh (a call may have started since): held off? */
    private fun heldOff(): Boolean {
        recordings.update()
        return recordings.recording
    }

    /** Touches noticed while the taps were watched (does it work?). */
    val touchesSeen: Long get() = taps?.seen ?: 0L

    /** The tap watcher is up (its window over other apps added). */
    val tapsWatched: Boolean get() = taps?.running == true

    val hasSensor: Boolean get() = proximity != null

    private val idleUp = Runnable { idleReached() }

    /**
     * Every 5 seconds while a protection is up: still on screen? Swiped
     * away before the phone was uncovered or the quick taps done, it comes
     * back (the user asked, 2026-11-18: "check every 5 seconds to see if
     * the guard is visible and if ... did not receive a valid tapping
     * combination then re-activate the guard"). Stops itself once none is
     * up.
     */
    private val guardWatch = object : Runnable {
        override fun run() {
            if (PocketGuard.reason == PocketGuard.NONE) return
            if (heldOff()) return
            PocketGuard.ensureShown(this@PocketService)
            main.postDelayed(this, GUARD_CHECK_MS)
        }
    }

    private fun startGuardWatch() {
        main.removeCallbacks(guardWatch)
        main.postDelayed(guardWatch, GUARD_CHECK_MS)
    }

    // No stepping aside for calls since 2026-11-18 (the user, asked whether
    // the idle protection should cover the screen during calls too: "Yes if
    // possible"): neither protection steps aside; the idle one's quick taps
    // take it away, the pocket one goes when the sensor is uncovered.

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> screenOff()
                Intent.ACTION_SCREEN_ON -> {
                    listen(true)
                    if (!keyguardLocked()) inUse()
                }
                Intent.ACTION_USER_PRESENT -> inUse()
            }
        }
    }

    private val proximityListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val p = proximity ?: return
            val value = event.values.firstOrNull() ?: return
            // Near: below the sensor's range (most report only near / far),
            // and within 5 cm for the ones that measure.
            val covered = value < p.maximumRange && value < 5f
            if (covered != near) {
                near = covered
                // After the user's delays (2026-11-18): covered must stay
                // covered, uncovered stay uncovered; a change back before
                // then cancels it.
                main.removeCallbacks(coverLater)
                main.removeCallbacks(uncoverLater)
                if (covered) {
                    val delay = PocketSettings.coverDelayMs(this@PocketService).toLong()
                    main.postDelayed(
                        coverLater,
                        // A game or video: a few seconds, so a hand passing
                        // over the sensor does not interrupt it.
                        if (fullScreenApp()) maxOf(delay, FULL_SCREEN_COVER_MS) else delay,
                    )
                } else {
                    main.postDelayed(uncoverLater, PocketSettings.uncoverDelayMs(this@PocketService).toLong())
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    // The sensor's change acted on once its delay has passed, still so.
    private val coverLater = Runnable { if (near) covered() }
    private val uncoverLater = Runnable { if (!near) uncovered() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        sensors = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        proximity = sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        channel()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // Protected system broadcasts: no app can send them.
        ContextCompat.registerReceiver(this, screen, filter, ContextCompat.RECEIVER_EXPORTED)
        recordings.start()
        fullScreens.start()
        if (screenOn()) {
            listen(true)
            if (!keyguardLocked()) inUse()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foreground() || !PocketSettings.on(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(screen)
        } catch (_: Exception) {
        }
        recordings.stop()
        screenOff()
        fullScreens.stop()
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ pocket

    private fun listen(wanted: Boolean) {
        val s = sensors ?: return
        val p = proximity ?: return
        // Only while the proximity protection is on (its own switch,
        // 2026-11-18).
        val on = wanted && PocketSettings.proximityOn(this)
        if (on && !listening) {
            listening = s.registerListener(proximityListener, p, SensorManager.SENSOR_DELAY_NORMAL)
        } else if (!on && listening) {
            s.unregisterListener(proximityListener)
            listening = false
            near = false
            main.removeCallbacks(coverLater)
            main.removeCallbacks(uncoverLater)
        }
    }

    /** The proximity switch changed: the sensor watched, or not, from now. */
    fun proximityChanged() {
        if (!PocketSettings.proximityOn(this)) {
            if (PocketGuard.reason == PocketGuard.POCKET) PocketGuard.hide(this)
            listen(false)
        } else if (screenOn()) {
            listen(true)
        }
    }

    private fun covered() {
        // Recording (2026-11-18): not now; looked at again when it ends.
        if (heldOff()) return
        if (PocketGuard.show(this, PocketGuard.POCKET) { woke() }) startGuardWatch()
    }

    private fun uncovered() {
        if (PocketGuard.reason != PocketGuard.POCKET) return
        val open = PocketGuard.openWhenUncovered
        // Gone after its end countdown (2026-11-18); the checkbox (the user,
        // 2026-11-17: "to open the app settings when proximity is removed
        // ... for rare situations when people need to use their phone in
        // proximity") opens the app once it has gone.
        PocketGuard.hide(this) { if (open) openApp() }
        // Out of the pocket: in use again, the idle time from now.
        if (unlocked) active()
    }

    private fun openApp() {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            // Allowed from the background: the app may draw over others.
            startActivity(launch)
        } catch (e: Exception) {
            Log.w(PocketSettings.TAG, "open app: $e")
        }
    }

    // -------------------------------------------------------------- idle

    private fun inUse() {
        // Again here: "Display over other apps" may have come on since.
        fullScreens.start()
        if (unlocked) return
        unlocked = true
        active()
    }

    /** Active now (unlocked, uncovered, a burst of taps, woken). */
    private fun active() {
        activeAt = SystemClock.elapsedRealtime()
        activeSinceWall = System.currentTimeMillis()
        scheduleIdle()
    }

    /** The idle time timed again (it may have changed). */
    fun scheduleIdle() {
        main.removeCallbacks(idleUp)
        val idle = PocketSettings.idleMinutes(this)
        if (!unlocked || idle <= 0f) {
            idleDueWall = 0L
            watchTaps(false)
            return
        }
        watchTaps(true)
        val wait = ((idle * 60_000f).toLong() - (SystemClock.elapsedRealtime() - activeAt))
            .coerceAtLeast(0L)
        idleDueWall = System.currentTimeMillis() + wait
        main.postDelayed(idleUp, wait)
    }

    private fun idleReached() {
        idleDueWall = 0L
        // Already up (in a pocket): later. A call no longer holds it off
        // (2026-11-18).
        // Recording (2026-11-18): the idle time starts again instead. So it
        // does while a game or video is full screen (2026-12-28): a thumb
        // held on the screen or a cutscene is not idle.
        if (PocketGuard.reason != PocketGuard.NONE || heldOff() || fullScreenApp()) {
            active()
            return
        }
        if (PocketGuard.show(this, PocketGuard.IDLE) { woke() }) startGuardWatch()
    }

    /** The idle protection's way back was used: gone, active from now. */
    private fun woke() {
        // Its checkbox (the user asked, 2026-11-17: "Add open settings
        // checkbox"): the app opened once the taps are done.
        val open = PocketGuard.openAfterWake
        PocketGuard.hide(this) { if (open) openApp() }
        active()
    }

    private fun watchTaps(on: Boolean) {
        if (on) {
            if (taps == null) {
                // The shared rules (2026-11-18): 2 touches in 4 s, or 5 in 5 s.
                taps = TapWatch(this) {
                    active()
                }
            }
            taps?.start()
        } else {
            taps?.stop()
            taps = null
        }
    }

    // ------------------------------------------------------------ screen

    private fun screenOff() {
        listen(false)
        main.removeCallbacks(idleUp)
        main.removeCallbacks(guardWatch)
        watchTaps(false)
        // The screen off: gone at once, no countdown.
        PocketGuard.hide(this, immediate = true)
        unlocked = false
        idleDueWall = 0L
        activeSinceWall = 0L
    }

    private fun screenOn(): Boolean =
        (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == true

    private fun keyguardLocked(): Boolean =
        (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true

    /** The protection screen as a test, as idle brings it (Try it). */
    fun tryIdle(): Boolean {
        if (PocketGuard.reason != PocketGuard.NONE) return true
        val shown = PocketGuard.show(this, PocketGuard.IDLE) { woke() }
        if (shown) startGuardWatch()
        return shown
    }

    // ------------------------------------------------------- notification

    private fun channel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Protection", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while Pocket Dial Protector by Truly is on."
                setShowBadge(false)
            }
        )
    }

    private fun foreground(): Boolean {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val note = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.truly_pocket_note)
            .setContentTitle("Pocket dial protection is on")
            .setContentText("The screen is covered while the phone is in a pocket or bag.")
            .setContentIntent(
                launch?.let {
                    PendingIntent.getActivity(
                        this, 0, it,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                }
            )
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTE, note)
            }
            true
        } catch (e: Exception) {
            Log.w(PocketSettings.TAG, "startForeground: $e")
            false
        }
    }
}

package com.trulysuite.truly_pocket_guard

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * The protection screen as a full-screen, see-through page (the user,
 * 2026-11-17: "Can still accidentally swipe from top"; Android lets no
 * window over other apps hide the status bar, so the user chose a page of
 * its own). Immersive: the status and navigation bars hidden, so a swipe
 * from an edge only shows them for a moment and a second, deliberate swipe
 * is needed to pull the shade down. Back does nothing. Home, or anything
 * that comes over it, brings it straight back while it is still wanted
 * (a call's screen too, since 2026-11-18). No animation in or
 * out ("Make the transition instant"); it shows over the lock screen too.
 *
 * PocketGuard starts and closes it; it draws PocketGuard.GuardView.
 */
class PocketGuardActivity : Activity() {
    internal var guard: PocketGuard.GuardView? = null
        private set

    private val main = Handler(Looper.getMainLooper())

    /** Finishing (no countdown left). */
    internal var closing = false
        private set

    /** On screen now (between onStart and onStop). */
    internal var shown = false
        private set

    override fun onStart() {
        super.onStart()
        shown = true
    }

    // The end countdown's close, and what runs once it has gone.
    private var pendingClose: Runnable? = null
    private var afterClose: (() -> Unit)? = null
    private var backCallback: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Started for a protection already taken away: gone at once.
        if (!PocketGuard.wanted) {
            close()
            return
        }
        PocketGuard.activity = this
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val g = PocketGuard.GuardView(this) { PocketGuard.onWake() }
        g.setMode(PocketGuard.reason)
        guard = g
        setContentView(g)
        hideBars()
        // Back does nothing (Android 13 and later ask through this).
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = OnBackInvokedCallback { }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb,
            )
            backCallback = cb
        }
    }

    private fun hideBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onResume() {
        super.onResume()
        // Not wanted, and not counting down to going: gone now.
        if (!PocketGuard.wanted && pendingClose == null) close() else hideBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    @Deprecated("Back does nothing here.")
    override fun onBackPressed() {
        // Nothing: only the sensor uncovered, or the quick taps, take it away.
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
        if (keyCode == KeyEvent.KEYCODE_BACK) true else super.onKeyDown(keyCode, event)

    override fun onStop() {
        super.onStop()
        shown = false
        // Home, the recent apps, or another app over it (a call's screen
        // too, since 2026-11-18), while it is still wanted: back again in a
        // moment.
        if (closing || isFinishing || isChangingConfigurations) return
        main.postDelayed({
            if (PocketGuard.activity === this && PocketGuard.wanted && !closing) {
                PocketGuard.launch(this)
            }
        }, 100L)
    }

    /**
     * The Home gesture or button (the user asked, 2026-11-18: "Unless you
     * can set an event for when the guard is removed?"): back at once while
     * still wanted.
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!closing && PocketGuard.wanted) PocketGuard.launch(this)
    }

    /**
     * Closed after [ms], the screen counting down meanwhile (the user,
     * 2026-11-18); [then] once it has gone.
     */
    internal fun closeAfter(ms: Long, then: (() -> Unit)?) {
        cancelClose()
        afterClose = then
        if (ms <= 0L) {
            close()
            return
        }
        guard?.countdown(ms)
        val r = Runnable { close() }
        pendingClose = r
        main.postDelayed(r, ms)
    }

    /** Wanted again during the countdown: it stays, nothing run after. */
    internal fun cancelClose() {
        pendingClose?.let { main.removeCallbacks(it) }
        pendingClose = null
        afterClose = null
    }

    /** Closed by PocketGuard (or itself), with no animation. */
    internal fun close() {
        if (closing) return
        closing = true
        pendingClose = null
        // Made fully see-through first, so whatever Android animates as the
        // app underneath comes back shows nothing (the user, 2026-11-18:
        // "There is an animation when both guards ends. Remove").
        window.setWindowAnimations(0)
        window.attributes = window.attributes.apply { alpha = 0f }
        finish()
        val then = afterClose
        afterClose = null
        then?.invoke()
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        val removed = !closing && PocketGuard.activity === this
        if (PocketGuard.activity === this) PocketGuard.activity = null
        super.onDestroy()
        // Removed without being ended (swiped away, or closed by Android)
        // while still wanted: a new one at once (2026-11-18).
        if (removed && PocketGuard.wanted) PocketGuard.launch(applicationContext)
    }
}

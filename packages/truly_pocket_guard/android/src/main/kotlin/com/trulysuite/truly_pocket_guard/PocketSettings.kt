package com.trulysuite.truly_pocket_guard

import android.content.Context
import android.content.SharedPreferences

/**
 * What the user set in Truly Pocket Dial Protector (the user asked,
 * 2026-11-17), kept in the package's own preferences so the service reads
 * it with no Dart running (after a restart, say).
 */
object PocketSettings {
    const val TAG = "TrulyPocketGuard"

    private const val PREFS = "truly_pocket_guard"
    private const val ON = "on"
    private const val IDLE_MINUTES = "idle_minutes"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The proximity protection, its own switch (the user, 2026-11-18:
     * "There are 2 separate types of protections"); on to begin with. The
     * service runs while it or the idle protection is on ([on], kept so by
     * the page).
     */
    private const val PROXIMITY_ON = "proximity_on"

    fun proximityOn(context: Context): Boolean = prefs(context).getBoolean(PROXIMITY_ON, true)

    fun setProximityOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(PROXIMITY_ON, on).apply()
    }

    /**
     * How long the sensor must stay covered before the protection screen
     * comes up, and uncovered before it goes (the user asked, 2026-11-18:
     * "Add both delays in settings ... Default the lock to 0.5 seconds. And
     * the unlock to the phones default"): 500 ms and 0 (as the sensor
     * reports it) to begin with; 0 to 3000.
     */
    private const val COVER_DELAY_MS = "cover_delay_ms"
    private const val UNCOVER_DELAY_MS = "uncover_delay_ms"
    const val DEFAULT_COVER_DELAY_MS = 500
    const val DEFAULT_UNCOVER_DELAY_MS = 0
    const val MAX_SENSOR_DELAY_MS = 3000

    // Each its own on/off (the user asked, 2026-11-18: "These advanced
    // proximity settings should have on/off sliders"): off is no delay, the
    // time kept for when it is on again. Covered on (0.5 s) and uncovered
    // off (the phone's own) to begin with.
    private const val COVER_DELAY_ON = "cover_delay_on"
    private const val UNCOVER_DELAY_ON = "uncover_delay_on"

    /** The time chosen for covering, on or off. */
    fun coverDelayChosen(context: Context): Int =
        prefs(context).getInt(COVER_DELAY_MS, DEFAULT_COVER_DELAY_MS).coerceIn(0, MAX_SENSOR_DELAY_MS)

    fun coverDelayOn(context: Context): Boolean = prefs(context).getBoolean(COVER_DELAY_ON, true)

    /** The delay in use: the time chosen while on, else none. */
    fun coverDelayMs(context: Context): Int = if (coverDelayOn(context)) coverDelayChosen(context) else 0

    fun setCoverDelayMs(context: Context, ms: Int) {
        prefs(context).edit().putInt(COVER_DELAY_MS, ms.coerceIn(0, MAX_SENSOR_DELAY_MS)).apply()
    }

    fun setCoverDelayOn(context: Context, on: Boolean) {
        val e = prefs(context).edit().putBoolean(COVER_DELAY_ON, on)
        if (on && coverDelayChosen(context) == 0) e.putInt(COVER_DELAY_MS, DEFAULT_COVER_DELAY_MS)
        e.apply()
    }

    /** The time chosen for uncovering, on or off (0.5 s when first turned on). */
    fun uncoverDelayChosen(context: Context): Int =
        prefs(context).getInt(UNCOVER_DELAY_MS, DEFAULT_COVER_DELAY_MS).coerceIn(0, MAX_SENSOR_DELAY_MS)

    fun uncoverDelayOn(context: Context): Boolean = prefs(context).getBoolean(UNCOVER_DELAY_ON, false)

    fun uncoverDelayMs(context: Context): Int = if (uncoverDelayOn(context)) uncoverDelayChosen(context) else 0

    fun setUncoverDelayMs(context: Context, ms: Int) {
        prefs(context).edit().putInt(UNCOVER_DELAY_MS, ms.coerceIn(0, MAX_SENSOR_DELAY_MS)).apply()
    }

    fun setUncoverDelayOn(context: Context, on: Boolean) {
        val e = prefs(context).edit().putBoolean(UNCOVER_DELAY_ON, on)
        if (on && uncoverDelayChosen(context) == 0) e.putInt(UNCOVER_DELAY_MS, DEFAULT_COVER_DELAY_MS)
        e.apply()
    }

    /** The protection is on (kept, and back on after a restart). */
    fun on(context: Context): Boolean = prefs(context).getBoolean(ON, false)

    fun setOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(ON, on).apply()
    }

    /**
     * Idle time before the protection screen, minutes (the user asked,
     * 2026-11-17: "idle time of 2 minutes by default and include a user
     * adjustable slider for it"): 2 to begin with; 0 is off; 0.5 to 60.
     */
    const val DEFAULT_IDLE_MINUTES = 2f
    const val MIN_MINUTES = 0.5f
    const val MAX_MINUTES = 60f

    /** The idle time in use: [idleMinutesChosen], or 0 when [idleOn] is off. */
    fun idleMinutes(context: Context): Float =
        if (idleOn(context)) idleMinutesChosen(context) else 0f

    /** The idle time chosen on the slider, kept while the switch is off. */
    fun idleMinutesChosen(context: Context): Float {
        val saved = prefs(context).all[IDLE_MINUTES] as? Number ?: return DEFAULT_IDLE_MINUTES
        val m = saved.toFloat()
        // 0 was "Off" on the slider before the switch (2026-11-17).
        return if (m <= 0f) DEFAULT_IDLE_MINUTES else m.coerceIn(MIN_MINUTES, MAX_MINUTES)
    }

    fun setIdleMinutes(context: Context, minutes: Float) {
        prefs(context).edit()
            .putFloat(IDLE_MINUTES, minutes.coerceIn(MIN_MINUTES, MAX_MINUTES)).apply()
    }

    /**
     * The idle protection on or off, its own switch (the user asked,
     * 2026-11-17: "add an on off for idle time"); on to begin with (off
     * when the slider was at Off before the switch).
     */
    private const val IDLE_ON = "idle_on"

    fun idleOn(context: Context): Boolean {
        val p = prefs(context)
        if (p.contains(IDLE_ON)) return p.getBoolean(IDLE_ON, true)
        val old = p.all[IDLE_MINUTES] as? Number
        return old == null || old.toFloat() > 0f
    }

    fun setIdleOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(IDLE_ON, on).apply()
    }

    /**
     * Quick taps that take the idle protection screen away (the user,
     * 2026-11-17: "tap 4 times quickly", then "Default to 3 taps"): 3 to
     * begin with, 2 to 10. Swiping never does.
     */
    private const val WAKE_TAPS = "wake_taps"
    const val DEFAULT_WAKE_TAPS = 3
    const val MIN_WAKE_TAPS = 2
    const val MAX_WAKE_TAPS = 10

    fun wakeTaps(context: Context): Int =
        prefs(context).getInt(WAKE_TAPS, DEFAULT_WAKE_TAPS).coerceIn(MIN_WAKE_TAPS, MAX_WAKE_TAPS)

    fun setWakeTaps(context: Context, taps: Int) {
        prefs(context).edit()
            .putInt(WAKE_TAPS, taps.coerceIn(MIN_WAKE_TAPS, MAX_WAKE_TAPS)).apply()
    }

    /**
     * How long the protection screen stays up after it ends (uncovered, or
     * the quick taps done), counting down in milliseconds (the user asked,
     * 2026-11-18: "keep it on screen for 1 second and count down in
     * milliseconds. Add setting for this 1 second delay"): 1000 to begin
     * with, 0 to 5000.
     *
     * Two of them since 2026-11-22 (the user asked: "This setting needs 2
     * separate settings, one for proximity and one for idle"): the
     * proximity one after the sensor is uncovered (its key the old
     * "end_delay_ms"), the idle one after the quick taps.
     */
    private const val PROXIMITY_END_DELAY_MS = "end_delay_ms"
    private const val IDLE_END_DELAY_MS = "idle_end_delay_ms"
    const val DEFAULT_END_DELAY_MS = 1000
    const val MAX_END_DELAY_MS = 5000

    fun proximityEndDelayMs(context: Context): Int =
        prefs(context).getInt(PROXIMITY_END_DELAY_MS, DEFAULT_END_DELAY_MS)
            .coerceIn(0, MAX_END_DELAY_MS)

    fun setProximityEndDelayMs(context: Context, ms: Int) {
        prefs(context).edit()
            .putInt(PROXIMITY_END_DELAY_MS, ms.coerceIn(0, MAX_END_DELAY_MS)).apply()
    }

    fun idleEndDelayMs(context: Context): Int =
        prefs(context).getInt(IDLE_END_DELAY_MS, DEFAULT_END_DELAY_MS)
            .coerceIn(0, MAX_END_DELAY_MS)

    fun setIdleEndDelayMs(context: Context, ms: Int) {
        prefs(context).edit()
            .putInt(IDLE_END_DELAY_MS, ms.coerceIn(0, MAX_END_DELAY_MS)).apply()
    }

    // What "active" is lives in truly_overlay's TapWatch.DEFAULT_RULES,
    // shared with Truly Awake (2026-11-18).
}

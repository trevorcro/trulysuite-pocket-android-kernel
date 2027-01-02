package com.trulysuite.truly_pocket_guard

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.Log
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.trulysuite.truly_overlay.OverlayWindows
import com.trulysuite.truly_overlay.WakeGesture
import kotlin.math.abs

/**
 * The protection screen (the user asked, 2026-11-17: Truly Awake's black
 * screen is right for Truly Awake, "but for truly pocket dial protector
 * instead make the protection screen 50 percent transparent"): a window
 * over every app, half see-through black, taking every touch, so nothing
 * underneath is pressed.
 *
 * Two ways it comes up:
 * - [POCKET]: the proximity sensor covered; it goes the moment it is
 *   uncovered (PocketService). It has a checkbox, "Open Truly Pocket Dial
 *   Protector when uncovered", unticked every time it comes up, for the
 *   rare times a phone must be used with the sensor covered.
 * - [IDLE]: no tapping for the idle time; quick taps, 3 to begin with
 *   (PocketSettings.wakeTaps; truly_overlay's
 *   WakeGesture, shared with Truly Awake; no swipe, the user, 2026-11-17)
 *   take it away.
 *
 * A full-screen, see-through page of its own ([PocketGuardActivity]), not a
 * window over other apps, since 2026-11-17: Android lets no window over
 * other apps hide the status bar, and a swipe from the top still opened the
 * quick settings ("Can still accidentally swipe from top"; the user chose
 * the full-screen page). The page hides the bars (immersive): a first swipe
 * from an edge only shows them for a moment. No animation either way ("Make
 * the transition instant"). It can show over the lock screen too.
 *
 * Main thread only.
 */
object PocketGuard {
    const val NONE = "none"
    const val POCKET = "pocket"
    const val IDLE = "idle"

    /** The page while it is up; it sets and clears this itself. */
    internal var activity: PocketGuardActivity? = null

    /** The idle one's way back was used (PocketService's). */
    internal var onWake: () -> Unit = {}

    /** Why it is up: [POCKET], [IDLE] or [NONE]. */
    var reason: String = NONE
        private set

    /** The page is wanted on screen now (calls included, 2026-11-18). */
    internal val wanted: Boolean get() = reason != NONE

    /** The checkbox: open the app when the sensor is uncovered. */
    val openWhenUncovered: Boolean
        get() = reason == POCKET && activity?.guard?.boxTicked == true

    /** The idle one's checkbox: open the app once the taps are done. */
    val openAfterWake: Boolean
        get() = reason == IDLE && activity?.guard?.boxTicked == true

    /**
     * Up for [why], or switched to it if already up (an idle one put in a
     * pocket becomes a pocket one, the checkbox unticked). [wake]: the
     * idle one's way back was used. False when it could not show.
     */
    fun show(context: Context, why: String, wake: () -> Unit): Boolean {
        onWake = wake
        val a = activity
        if (reason == why && a != null) return true
        // A page may start from the background only while "Display over
        // other apps" is allowed.
        if (!OverlayWindows.allowed(context)) return false
        reason = why
        if (a != null && !a.isFinishing && !a.closing) {
            // Back up during its end countdown: the countdown stops.
            a.cancelClose()
            a.guard?.setMode(why)
            return true
        }
        return launch(context)
    }

    /**
     * Taken away: after the end delay, counting down in milliseconds (the
     * user asked, 2026-11-18: "keep it on screen for 1 second and count down
     * in milliseconds"), still taking every touch; at once when [immediate]
     * (the screen going off). The delay is the one for why it was up (the
     * user asked, 2026-11-22: "2 separate settings, one for proximity and
     * one for idle"): [POCKET] ended by the sensor uncovered,
     * PocketSettings.proximityEndDelayMs; [IDLE] ended by the quick taps,
     * PocketSettings.idleEndDelayMs. [then] runs once it has gone (the app
     * opened by a checkbox, say). Shown again meanwhile (covered again), the
     * countdown stops and [then] is dropped.
     */
    fun hide(context: Context, immediate: Boolean = false, then: (() -> Unit)? = null) {
        if (reason == NONE) {
            then?.invoke()
            return
        }
        val was = reason
        reason = NONE
        val a = activity
        if (a == null) {
            then?.invoke()
            return
        }
        val delay = when {
            immediate -> 0
            was == IDLE -> PocketSettings.idleEndDelayMs(context)
            else -> PocketSettings.proximityEndDelayMs(context)
        }
        a.closeAfter(delay.toLong(), then)
    }

    /**
     * Still wanted but not on screen (swiped away, the user found,
     * 2026-11-18: "Protect guards can be removed by swiping"): brought
     * back. PocketService asks every 5 seconds while one is up. True when
     * it had to be.
     */
    fun ensureShown(context: Context): Boolean {
        if (!wanted) return false
        val a = activity
        if (a != null && a.shown && !a.isFinishing) return false
        Log.i(PocketSettings.TAG, "guard not on screen: shown again")
        if (a != null && !a.isFinishing) a.guard?.setMode(reason)
        return launch(context)
    }

    /** The page started (or brought back), with no animation. */
    internal fun launch(context: Context): Boolean = try {
        context.startActivity(
            Intent(context.applicationContext, PocketGuardActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                    Intent.FLAG_ACTIVITY_NO_USER_ACTION,
            )
        )
        true
    } catch (e: Exception) {
        Log.w(PocketSettings.TAG, "show guard: $e")
        reason = NONE
        false
    }

    /** The screen drawn by hand: the shade, the words, the checkbox. */
    @SuppressLint("ViewConstructor")
    internal class GuardView(context: Context, onWake: () -> Unit) : View(context) {
        private val dp = context.resources.displayMetrics.density

        private fun sp(v: Float) = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, v, context.resources.displayMetrics
        )

        private var mode = POCKET
        var boxTicked = false
            private set

        // Quick taps, and no swipe (the user, 2026-11-17: "swiping does
        // nothing and you must tap 4 times quickly to gain access", then
        // "Default to 3 taps"): the user's number, read each time it shows.
        private val wake = WakeGesture(
            dp, taps = PocketSettings.DEFAULT_WAKE_TAPS, swipeUp = false,
        ) {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onWake()
        }

        // The end countdown (2026-11-18): when it reaches 0, in
        // SystemClock.uptimeMillis; 0 while not counting.
        private var endAt = 0L

        /** Counting down [ms] to going; every touch still taken meanwhile. */
        fun countdown(ms: Long) {
            endAt = android.os.SystemClock.uptimeMillis() + ms
            invalidate()
        }

        fun setMode(why: String) {
            endAt = 0L
            mode = why
            // Unticked every time it comes up for a pocket (the user,
            // 2026-11-17).
            boxTicked = false
            wake.taps = PocketSettings.wakeTaps(context)
            wake.reset()
            contentDescription = if (why == POCKET) {
                "Proximity detected. Uncover the sensor, near the top right corner."
            } else {
                "Pocket Dial Protector by Truly. Tap the screen ${wake.taps} times quickly."
            }
            invalidate()
        }

        // Half see-through (50%): what is underneath still shows.
        private val shade = Paint().apply { color = 0x80000000.toInt() }

        /**
         * The idle one's wash, so it is told from the pocket one at a glance
         * (the user asked, 2026-11-18: "distinguish between proximity and
         * idle timeout with the color of the entire transparent overlay ...
         * Use the same yellow from the pause button for idle"): the Camera's
         * Pause yellow, TrulyColours.yellow #FFC400, half see-through as the
         * black is.
         */
        private val idleShade = Paint().apply { color = 0x80FFC400.toInt() }

        // Truly's colours (truly_ui's TrulyColors and the Truly t of the
        // icons, the user asked, 2026-11-18: "give the text an outline and
        // use truly colors. Add truly t to the shield"): magenta to gold, a
        // deep plum outline round every word.
        private val trulyMagenta = 0xFFF03CF0.toInt()
        private val trulyPink = 0xFFFF6CFF.toInt()
        private val trulyGold = 0xFFFFC060.toInt()
        // Black, so the words stand out over anything (the user, 2026-11-18:
        // "Use black outline to make text more visible").
        private val plum = 0xFF000000.toInt()

        private fun text(size: Float, bold: Boolean = false, colour: Int = 0xFFFFFFFF.toInt()) =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colour
                textSize = sp(size)
                textAlign = Paint.Align.CENTER
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }

        // Bigger and bold (the user, 2026-11-18: "Make text bigger and
        // bolder"), the title in Truly's green ("Change magenta text to
        // truly green": truly_ui's TrulyColors.green).
        // White (the user, 2026-11-18: "Use white text instead of green").
        private val title = text(30f, bold = true)

        // Each part on its own rounded panel, 90% opaque, well apart (the
        // user, 2026-11-18: "Separate the 3 different sections a lot more.
        // Give solid rectangle of 90 percent opaque background with curved
        // edges around each section of text").
        private val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6141414.toInt() }

        /**
         * The idle screen's panels in orange, over its yellow wash (the user
         * asked, 2026-11-18: "Change the black background to an orange"):
         * Truly's orange (#FF9A3D, the "+" gradient's end), 90% opaque as
         * the black is. The pocket screen keeps its black panels.
         */
        private val idlePanel =
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FF9A3D.toInt() }
        private val panelPad: Float get() = 20f * dp

        /** A panel [w] wide (content), from [top] to [bottom], centred. */
        private fun drawPanel(canvas: Canvas, w: Float, top: Float, bottom: Float) {
            val half = (w + panelPad * 2) / 2f
            val cx = width / 2f
            canvas.drawRoundRect(cx - half, top, cx + half, bottom, 18f * dp, 18f * dp,
                if (mode == IDLE) idlePanel else panel)
        }

        /** How wide [s] draws in [p], after any shrinking to fit. */
        private fun widthOf(s: String, p: Paint): Float = minOf(p.measureText(s), textRoom)

        // The most a line may take: the screen less the panel's padding and
        // a margin.
        private val textRoom: Float get() = width - 2 * panelPad - 24f * dp
        private val line = text(21f, bold = true)

        // The pocket screen's "(near top right corner)" under its line.
        private val small = text(15f)
        private val shield = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        private val shieldEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = plum
            style = Paint.Style.STROKE
            strokeWidth = 3f * dp
            strokeJoin = Paint.Join.ROUND
        }

        /** [s] in [fill], with a plum outline round it, readable over anything. */
        private fun drawOutlined(canvas: Canvas, s: String, x: Float, y: Float, given: Paint) {
            // Made smaller only when it would not fit the screen's width.
            val room = when (given.textAlign) {
                Paint.Align.CENTER -> textRoom
                else -> width - x - panelPad - 12f * dp
            }
            val wide = given.measureText(s)
            val fill = if (wide <= room || wide <= 0f) given else Paint(given).apply {
                textSize = given.textSize * room / wide
            }
            val edge = Paint(fill).apply {
                style = Paint.Style.STROKE
                strokeWidth = fill.textSize * 0.16f
                strokeJoin = Paint.Join.ROUND
                color = plum
                shader = null
            }
            canvas.drawText(s, x, y, edge)
            canvas.drawText(s, x, y, fill)
        }

        // At the golden ratio's height (the user asked, 2026-11-18: "Move
        // closer to the top, golden ratio height"): the block's middle 38.2%
        // of the way down.
        private val anchor: Float get() = height * 0.382f + 40f * dp

        // The "Open Settings" row, its own panel under the words (a
        // checkbox, 2026-11-17; a switch since 2026-11-18).
        // Three quarters of the way down, well below the line (the user,
        // 2026-11-18, arrows: "Move here").
        private val boxRowY: Float get() = height * 0.75f

        // The line's panel's middle: about half way down, where Open Settings
        // was (the user, 2026-11-18: "Move to here").
        private val lineY: Float get() = height * 0.52f
        private val boxRowHalf: Float get() = 30f * dp
        private val boxLabel = text(20f, bold = true).apply { textAlign = Paint.Align.LEFT }

        // "Open Settings" with an on/off switch, both screens (the user,
        // 2026-11-18: "Change text to: Open Settings. Use an on off
        // slider"); on: the app opens once the protection has gone.
        private val boxWords = "Open Settings"
        private val boxLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3f * dp
        }
        private val boxFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trulyMagenta }
        private val boxEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = plum
            style = Paint.Style.STROKE
            strokeWidth = 6f * dp
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(),
                if (mode == IDLE) idleShade else shade)
            val cx = width / 2f
            val a = anchor
            // Ending: the milliseconds left, counting down each frame.
            val ending = endAt > 0L
            val left = if (ending) {
                (endAt - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0L)
            } else 0L
            val head = when {
                ending -> "Going in"
                // The user, 2026-11-19: "Proximity Detected".
                mode == POCKET -> "Proximity Detected"
                else -> "Pocket Dial Protector by Truly"
            }
            // One line under it (the user, 2026-11-18: "Remove to use your
            // phone text").
            val sub = when {
                // Tenths of a second (the user, 2026-11-18: "Count down in
                // tenths of seconds"): "0.7 s", rounded up so it reaches 0.0
                // as it goes.
                ending -> "%.1f s".format(java.util.Locale.ROOT, Math.ceil(left / 100.0) / 10.0)
                // The user, 2026-11-19: "Uncover the sensor", with "(near
                // top right corner)" under it in a smaller font.
                mode == POCKET -> "Uncover the sensor"
                else -> "Tap the screen ${wake.taps} times quickly"
            }
            val hint = if (!ending && mode == POCKET) "(near top right corner)" else null
            // 1: the shield and the title.
            val shieldR = 38f * dp
            val headW = maxOf(widthOf(head, title), shieldR * 2)
            drawPanel(canvas, headW, a - 206f * dp, a - 46f * dp)
            // Proximity: the app's own icon, the phone in a pocket (the user,
            // 2026-11-21: "Change icon when proximity detected to this icon
            // as well"); idle keeps the shield.
            if (mode != POCKET || !drawAppIcon(canvas, cx, a - 150f * dp, shieldR)) {
                drawShield(canvas, cx, a - 150f * dp, shieldR)
            }
            drawOutlined(canvas, head, cx, a - 62f * dp, title)
            // 2: the line.
            val ly = lineY
            if (hint == null) {
                drawPanel(canvas, widthOf(sub, line), ly - 25f * dp, ly + 25f * dp)
                drawOutlined(canvas, sub, cx, ly - (line.descent() + line.ascent()) / 2f, line)
            } else {
                // Two lines on one panel: the line, then the hint smaller.
                drawPanel(canvas, maxOf(widthOf(sub, line), widthOf(hint, small)),
                    ly - 25f * dp, ly + 49f * dp)
                drawOutlined(canvas, sub, cx, ly - (line.descent() + line.ascent()) / 2f, line)
                drawOutlined(canvas, hint, cx,
                    ly + 30f * dp - (small.descent() + small.ascent()) / 2f, small)
            }
            if (ending) {
                if (left > 0L) postInvalidateOnAnimation()
                return
            }
            // 3: Open Settings and its switch.
            val rowW = boxLabel.measureText(boxWords) + 16f * dp + 56f * dp
            drawPanel(canvas, rowW, boxRowY - 30f * dp, boxRowY + 30f * dp)
            drawBox(canvas)
        }

        /**
         * The app's launcher icon (Truly Pocket Dial Protector's: the phone
         * in a jeans pocket), read from the app itself so it follows the
         * icon, [r] across from the middle, in the phone's icon shape. False
         * when it cannot be read.
         */
        private val appIcon: android.graphics.drawable.Drawable? by lazy {
            try {
                context.packageManager.getApplicationIcon(context.packageName)
            } catch (e: Exception) {
                null
            }
        }

        private fun drawAppIcon(canvas: Canvas, cx: Float, cy: Float, r: Float): Boolean {
            val icon = appIcon ?: return false
            icon.setBounds((cx - r).toInt(), (cy - r).toInt(), (cx + r).toInt(), (cy + r).toInt())
            icon.draw(canvas)
            return true
        }

        /** The white shield with its plum edge and the Truly t on it. */
        private fun drawShield(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            val path = Path().apply {
                moveTo(cx, cy - r)
                lineTo(cx + r * 0.8f, cy - r * 0.62f)
                lineTo(cx + r * 0.8f, cy + r * 0.05f)
                quadTo(cx + r * 0.7f, cy + r * 0.8f, cx, cy + r)
                quadTo(cx - r * 0.7f, cy + r * 0.8f, cx - r * 0.8f, cy + r * 0.05f)
                lineTo(cx - r * 0.8f, cy - r * 0.62f)
                close()
            }
            canvas.drawPath(path, shield)
            canvas.drawPath(path, shieldEdge)
            drawTrulyT(canvas, cx, cy + r * 0.05f, r * 0.62f)
        }

        /**
         * The Truly t (as the icons have it): a stem curling right at its
         * foot and a crossbar, magenta to gold, with its gold ball on top.
         */
        private fun drawTrulyT(canvas: Canvas, cx: Float, cy: Float, s: Float) {
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = s * 0.3f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                shader = android.graphics.LinearGradient(
                    cx, cy - s, cx + s * 0.6f, cy + s,
                    intArrayOf(trulyPink, trulyMagenta, trulyGold), null,
                    android.graphics.Shader.TileMode.CLAMP,
                )
            }
            val stem = Path().apply {
                moveTo(cx - s * 0.1f, cy - s * 0.55f)
                lineTo(cx - s * 0.1f, cy + s * 0.45f)
                quadTo(cx - s * 0.1f, cy + s * 0.85f, cx + s * 0.45f, cy + s * 0.7f)
            }
            canvas.drawPath(stem, stroke)
            canvas.drawLine(cx - s * 0.5f, cy - s * 0.15f, cx + s * 0.35f, cy - s * 0.15f, stroke)
            val ballR = s * 0.22f
            val ballY = cy - s * 0.9f
            val ball = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = android.graphics.RadialGradient(
                    cx - s * 0.15f, ballY - ballR * 0.3f, ballR * 1.4f,
                    intArrayOf(0xFFFFF6C2.toInt(), 0xFFFFC24A.toInt(), 0xFFFF7A00.toInt()),
                    floatArrayOf(0f, 0.55f, 1f),
                    android.graphics.Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx - s * 0.1f, ballY, ballR, ball)
        }

        /** "Open Settings" and its on/off switch, centred on [boxRowY]. */
        private fun drawBox(canvas: Canvas) {
            val gap = 16f * dp
            val trackW = 56f * dp
            val trackH = 32f * dp
            val textWidth = boxLabel.measureText(boxWords)
            val left = (width - (textWidth + gap + trackW)) / 2f
            val base = boxRowY - (boxLabel.descent() + boxLabel.ascent()) / 2f
            drawOutlined(canvas, boxWords, left, base, boxLabel)
            // The switch: a rounded track, magenta when on, and its thumb.
            val tl = left + textWidth + gap
            val tt = boxRowY - trackH / 2f
            val r = trackH / 2f
            canvas.drawRoundRect(tl, tt, tl + trackW, tt + trackH, r, r, boxEdge)
            canvas.drawRoundRect(tl, tt, tl + trackW, tt + trackH, r, r,
                if (boxTicked) boxFill else trackOff)
            canvas.drawRoundRect(tl, tt, tl + trackW, tt + trackH, r, r, boxLine)
            val thumbR = r - 5f * dp
            val thumbX = if (boxTicked) tl + trackW - r else tl + r
            canvas.drawCircle(thumbX, boxRowY, thumbR, thumb)
        }

        private val trackOff = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF555555.toInt() }
        private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            // Ending: every touch taken, nothing switched.
            if (endAt > 0L) return true
            // Idle: the checkbox row switches the box (never a tap counted
            // toward the way back); anywhere else, the quick taps.
            if (mode == IDLE && abs(event.y - boxRowY) > boxRowHalf) {
                return wake.onTouch(event, height)
            }
            // The checkbox row's tap; every other touch swallowed.
            if (event.actionMasked == MotionEvent.ACTION_UP &&
                abs(event.y - boxRowY) <= boxRowHalf &&
                event.eventTime - event.downTime < 500L
            ) {
                boxTicked = !boxTicked
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                invalidate()
            }
            return true
        }
    }
}

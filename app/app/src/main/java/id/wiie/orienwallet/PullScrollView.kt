package id.wiie.orienwallet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.ScrollView

/**
 * A ScrollView with pull-to-refresh, judged by the pure
 * [PullTracker] (§20, reworked §21).
 *
 * Why v0.4.2's version still failed half the time — Wiie, on
 * v0.4.2: "Refresh juga masih bug, kadang bisa kadang gabisa"
 * (the refresh is still buggy, sometimes it works, sometimes it
 * doesn't). The tracker was fed ONLY from onInterceptTouchEvent,
 * and the framework stops calling that method mid-gesture in
 * exactly the common cases:
 *
 *  1. No touch target. When the finger lands on a view that does
 *     not consume ACTION_DOWN — most of Home and Activity is
 *     plain text and non-clickable cards — ViewGroup never
 *     consults onInterceptTouchEvent for the MOVEs at all; they
 *     are delivered straight to the ScrollView's onTouchEvent,
 *     which only looked at the tracker once it was ALREADY
 *     intercepted. The pull could never arm: pulls starting on
 *     empty areas silently did nothing.
 *  2. ScrollView takes the gesture first. A drag that starts
 *     even slightly scrolled (or turns into a scroll) is taken
 *     over by ScrollView's own interception; from then on
 *     onInterceptTouchEvent is not called again for that
 *     gesture, so the tracker never learned the finger had
 *     reached the top — scroll-to-the-top-then-pull in one
 *     motion never fired either.
 *
 * The fix: the tracker is fed from BOTH places. While a child
 * holds the gesture, onInterceptTouchEvent judges it (and can
 * still steal it before ScrollView does). Once the ScrollView
 * owns the gesture — either case above — onTouchEvent feeds
 * every MOVE to the same tracker before delegating to super:
 * the anchor follows the finger while the content is scrolled,
 * and the moment a downward drag at the very top passes the
 * touch slop the gesture is taken over for pulling (the event
 * is consumed, the content stops scrolling) and releasing past
 * ~72dp fires [onRefresh] exactly once. Taps and ordinary
 * scrolling are never stolen: takeover needs a proven downward
 * drag at the top, in both paths.
 *
 * The tracker only engages when [onRefresh] is set (Home and
 * Activity); on every other screen this is a plain ScrollView,
 * exactly as before.
 *
 * Callers still dedupe: [onRefresh] may fire while a refresh is
 * already running, and the screens' refresh functions drop the
 * extra call.
 */
class PullScrollView(context: Context) : ScrollView(context) {

    var onRefresh: (() -> Unit)? = null

    // §24: the pull pill's colours come from the ACTIVE THEME —
    // MainActivity calls [applyTheme] when it builds a screen
    // (this view used to mirror the palette as literals, having
    // no access to it). The defaults are the Ungu Orien values,
    // so the view is never unpaintable before that call.
    private var pillFill = 0xE6141C28.toInt()
    private var accent = 0xFFB8C7FF.toInt()
    private var accentInk = 0xFF2B2C31.toInt()
    private var secondary = 0xFF9DB2C3.toInt()

    private val density = resources.displayMetrics.density
    private val tracker = PullTracker(
        slopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        thresholdPx = THRESHOLD_DP * density
    )
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = pillFill
    }
    private val pillArmedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = secondary
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 15f, resources.displayMetrics
        )
    }
    private val labelArmedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentInk
        textAlign = Paint.Align.CENTER
        textSize = labelPaint.textSize
    }

    // §25: the pill's per-frame drawing state. The two label
    // widths are measured ONCE (the labels and the text size
    // never change — applyTheme touches only colours), and the
    // pill rect is a single reused RectF: before, every frame
    // of a drag re-measured the label text and allocated a
    // fresh rect.
    private val pillRect = RectF()
    private var pullLabelWidth = -1f
    private var armedLabelWidth = -1f

    private fun labelWidths() {
        if (pullLabelWidth >= 0f) return
        pullLabelWidth = labelPaint.measureText(LABEL_PULL)
        armedLabelWidth = labelPaint.measureText(LABEL_ARMED)
    }

    /** Invalidate only the pill's band (§25): while a pull is
     * being tracked, the pill is the only thing that changes
     * between frames, and it sits in a FIXED rect at the top of
     * the view — a full invalidate() per MOVE made the whole
     * scroll content redraw for the sake of one small pill.
     * The rect covers the wider of the two labels plus a small
     * margin for the antialiased edge. Release/cancel still
     * invalidate fully, so the pill's disappearance can never
     * leave residue behind. */
    private fun invalidatePill() {
        labelWidths()
        val halfWidth = maxOf(pullLabelWidth, armedLabelWidth) / 2f + 16f * density + 2f
        val left = (width / 2f - halfWidth).toInt()
        val top = (10f * density - 2f).toInt()
        val right = (width / 2f + halfWidth).toInt() + 1
        val bottom = (44f * density + 2f).toInt() + 1
        invalidate(left, top, right, bottom)
    }

    /** Repaint the pill in a theme's colours (§24). */
    fun applyTheme(theme: AppTheme) {
        pillFill = theme.pillFill
        accent = theme.accent
        accentInk = theme.accentInk
        secondary = theme.secondary
        pillPaint.color = pillFill
        pillArmedPaint.color = accent
        labelPaint.color = secondary
        labelArmedPaint.color = accentInk
    }

    init {
        setWillNotDraw(false)
    }

    private fun engaged(): Boolean = onRefresh != null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!engaged()) return super.onInterceptTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                tracker.onDown(ev.y)
            }
            MotionEvent.ACTION_MOVE -> {
                // Only while a child still holds the gesture —
                // the framework stops calling this once anyone
                // intercepts, which is what onTouchEvent is for.
                if (!tracker.intercepted) {
                    val idx = pointerIndex(ev)
                    if (idx >= 0 && tracker.onMove(ev.getY(idx), scrollY == 0)) {
                        invalidatePill()
                        return true
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> switchPointer(ev)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // An UP that reaches interception was never taken
                // over (a taken-over gesture's UP lands in
                // onTouchEvent instead); just reset.
                if (!tracker.intercepted) {
                    tracker.reset()
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                }
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!engaged()) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The no-touch-target case lands here directly;
                // feeding the DOWN again is harmless (same y).
                activePointerId = ev.getPointerId(0)
                tracker.onDown(ev.y)
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = pointerIndex(ev)
                if (idx >= 0) {
                    if (tracker.intercepted) {
                        tracker.onPull(ev.getY(idx))
                        invalidatePill()
                        return true
                    }
                    // The ScrollView owns this gesture (no child
                    // target, or it intercepted for scrolling):
                    // the tracker still judges every move, so a
                    // drag that reaches the top and keeps pulling
                    // down takes over HERE (§21). Until takeover,
                    // super scrolls as usual.
                    if (tracker.onMove(ev.getY(idx), scrollY == 0)) {
                        invalidatePill()
                        return true
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> switchPointer(ev)
            MotionEvent.ACTION_UP -> {
                if (tracker.intercepted) {
                    val fire = tracker.armed()
                    tracker.reset()
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    invalidate()
                    if (fire) onRefresh?.invoke()
                    return true
                }
                tracker.reset()
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
            MotionEvent.ACTION_CANCEL -> {
                if (tracker.intercepted) {
                    tracker.reset()
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    invalidate()
                    return true
                }
                tracker.reset()
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
        return super.onTouchEvent(ev)
    }

    /** The active pointer lifted while another remains: follow
     * the remaining one, re-anchored at its current position so
     * the pull distance cannot jump. */
    private fun switchPointer(ev: MotionEvent) {
        if (ev.getPointerId(ev.actionIndex) != activePointerId) return
        if (ev.pointerCount < 2) return
        val other = if (ev.actionIndex == 0) 1 else 0
        activePointerId = ev.getPointerId(other)
        tracker.onDown(ev.getY(other))
    }

    private fun pointerIndex(ev: MotionEvent): Int =
        if (activePointerId == MotionEvent.INVALID_POINTER_ID) -1
        else ev.findPointerIndex(activePointerId)

    /** The indicator pill, drawn over the content: it fades in
     * with the pull and flips to the accent fill once the release
     * would fire. While a refresh runs, the screens' own progress
     * bars take over and this stays hidden (the distance is 0). */
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val distance = tracker.pullDistance
        val phase = pullPhase(distance, THRESHOLD_DP * density)
        if (phase == PullPhase.HIDDEN) return
        val armed = phase == PullPhase.ARMED
        val label = if (armed) LABEL_ARMED else LABEL_PULL
        val alpha = (255f * minOf(1f, distance / (THRESHOLD_DP * density))).toInt()
        labelWidths()
        val textWidth = if (armed) armedLabelWidth else pullLabelWidth
        val halfWidth = textWidth / 2f + 16f * density
        val top = 10f * density
        val bottom = top + 34f * density
        pillRect.set(width / 2f - halfWidth, top, width / 2f + halfWidth, bottom)
        val bg = if (armed) pillArmedPaint else pillPaint
        bg.alpha = alpha
        canvas.drawRoundRect(pillRect, 17f * density, 17f * density, bg)
        val fg = if (armed) labelArmedPaint else labelPaint
        fg.alpha = alpha
        val baseline = (top + bottom) / 2f -
            (fg.fontMetrics.ascent + fg.fontMetrics.descent) / 2f
        canvas.drawText(label, width / 2f, baseline, fg)
    }

    private companion object {
        /** Release distance that fires a refresh (~72dp: past a
         * casual scroll-to-top settle, short of a stretch). */
        const val THRESHOLD_DP = 72f

        /** The pill's two labels (§25: constants so their widths
         * can be measured once and cached). */
        const val LABEL_PULL = "Pull to refresh"
        const val LABEL_ARMED = "Release to refresh"
    }
}

package id.wiie.orienwallet

/**
 * The decision logic behind pull-to-refresh — pure Kotlin, no
 * android.* imports, so the standalone JVM check in app/ui-check/
 * can pin it off-device.
 *
 * Why this exists (§20): the v0.3.1 hand-rolled gesture listened on
 * the ScrollView with a never-consuming OnTouchListener, so it only
 * ever saw the touches no child wanted. A drag that started on a
 * button, a card or any other touch-consuming child never reached
 * it — Wiie's field report on v0.4.1: "Refresh tarok kebawah masih
 * susah. Kadang bisa kadang gabisa" (sometimes it works, sometimes
 * it doesn't). The fix is interception at the ScrollView level
 * (PullScrollView), and this tracker is the whole of its judgement:
 *
 * v0.5.0 (§21): the tracker itself did not change, but WHERE it is
 * fed from did. v0.4.2 fed it only from onInterceptTouchEvent,
 * which the framework stops calling mid-gesture whenever there is
 * no touch target (a drag starting on plain text or a
 * non-clickable card) or once ScrollView takes the gesture for
 * scrolling — so pulls in exactly those cases could never arm,
 * Wiie's "kadang bisa kadang gabisa" on v0.4.2. PullScrollView
 * now feeds the tracker from onTouchEvent as well, so every MOVE
 * of every gesture is judged by the same rules below, whichever
 * path delivered it.
 *
 *  - a pull is only measured while the content is at its very top;
 *  - while it is NOT at the top, the anchor follows the finger, so
 *    the distance is always measured from where the content
 *    reached the top — a long scroll that happens to end in a
 *    downward drag can never fire a refresh by accident;
 *  - the gesture is taken over only once the finger has moved
 *    downward past the touch slop, so taps and ordinary scrolling
 *    are never stolen;
 *  - releasing with the pull distance at or past the threshold
 *    fires exactly one refresh.
 */
class PullTracker(private val slopPx: Float, private val thresholdPx: Float) {

    private var anchorY = Float.NaN

    /** True once this gesture has been taken over for pulling. */
    var intercepted = false
        private set

    /** How far the finger has pulled past the slop, in px. */
    var pullDistance = 0f
        private set

    fun onDown(y: Float) {
        anchorY = y
        intercepted = false
        pullDistance = 0f
    }

    /**
     * Feed a MOVE event before interception. [atTop] is whether the
     * scroll content sits at its very top for this event. Returns
     * true when the gesture should be taken over for
     * pull-to-refresh.
     */
    fun onMove(y: Float, atTop: Boolean): Boolean {
        if (anchorY.isNaN()) {
            anchorY = y
            return false
        }
        if (!atTop) {
            // The content is scrolling (or scrolled): the pull can
            // only ever start from the top, so re-anchor here.
            anchorY = y
            return false
        }
        if (intercepted) return true
        if (y - anchorY > slopPx) {
            intercepted = true
            pullDistance = y - anchorY - slopPx
            return true
        }
        return false
    }

    /** Feed a MOVE event after interception; returns the distance. */
    fun onPull(y: Float): Float {
        if (anchorY.isNaN()) return 0f
        pullDistance = maxOf(0f, y - anchorY - slopPx)
        return pullDistance
    }

    /** True when releasing now should fire the refresh. */
    fun armed(): Boolean = intercepted && pullDistance >= thresholdPx

    fun reset() {
        anchorY = Float.NaN
        intercepted = false
        pullDistance = 0f
    }
}

/** What the pull indicator should say for a given pull distance. */
enum class PullPhase { HIDDEN, PULLING, ARMED }

fun pullPhase(distancePx: Float, thresholdPx: Float): PullPhase = when {
    distancePx <= 0f -> PullPhase.HIDDEN
    distancePx >= thresholdPx -> PullPhase.ARMED
    else -> PullPhase.PULLING
}

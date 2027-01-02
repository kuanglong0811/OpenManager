/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import androidx.annotation.ColorInt
import androidx.appcompat.app.AppCompatActivity
import me.zhanghai.android.files.BuildConfig
import kotlin.math.abs

/**
 * Lowers [view], the whole screen, with the finger, and calls [onClosed] when it was let go far
 * enough or fast enough; if not, it goes back up. [canStart] says if it can begin at that point of
 * the window, and [background] is the color under the view. A swipe to the side and a tap are left
 * to what is under the finger, and a swipe up does nothing: on the cover it would end as a tap.
 */
internal class SwipeDown(
    private val activity: AppCompatActivity,
    private val view: View,
    @ColorInt private val background: Int,
    private val canStart: (x: Float, y: Float) -> Boolean,
    private val onClosed: () -> Unit
) {
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private val minVelocity = MIN_VELOCITY_DP * activity.resources.displayMetrics.density
    /** When and where the finger was, for its speed at the end. */
    private val points = ArrayDeque<Pair<Long, Float>>()
    private var isWaiting = false
    private var isMoving = false
    private var isIgnored = false
    private var isClosing = false
    private var downX = 0f
    private var downY = 0f

    /** Whether the event was for this. If not, [pass] has to take it to the views. */
    fun onTouch(event: MotionEvent, pass: (MotionEvent) -> Unit): Boolean {
        if (isClosing) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isMoving = false
                isIgnored = false
                isWaiting = canStart(event.x, event.y)
                downX = event.x
                downY = event.y
                points.clear()
            }
            // Two fingers are for something else.
            MotionEvent.ACTION_POINTER_DOWN -> if (isMoving) settle() else isWaiting = false
            MotionEvent.ACTION_MOVE -> if (isWaiting && !isMoving) {
                val x = abs(event.x - downX)
                val y = event.y - downY
                if (y > slop && y > x * 1.5f) {
                    start(event, pass)
                } else if (-y > slop && -y > x * 1.5f) {
                    isWaiting = false
                    isIgnored = true
                    cancelTouch(event, pass)
                } else if (x > slop || -y > slop) {
                    isWaiting = false
                }
            }
        }
        if (isIgnored) return true
        if (!isWaiting) return false
        points.addLast(event.eventTime to event.y)
        while (points.size > 2 && event.eventTime - points[1].first >= SPEED_MS) points.removeFirst()
        if (!isMoving) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> view.translationY = (event.y - downY).coerceAtLeast(0f)
            MotionEvent.ACTION_UP -> {
                val speed = speed()
                val isFar = view.translationY > view.height * MIN_SHARE
                if (BuildConfig.DEBUG) {
                    Log.d("OMSwipe", "speed=$speed min=$minVelocity y=${view.translationY} of ${view.height} ms=${event.eventTime - event.downTime}")
                }
                // Thrown down; or left far, and not on its way up.
                if (speed > minVelocity || isFar && speed > -minVelocity) close() else settle()
            }
            MotionEvent.ACTION_CANCEL -> settle()
        }
        return true
    }

    /**
     * In pixels per second, over the last [SPEED_MS]. VelocityTracker gave anything from half to
     * hundreds of times the speed of the finger when two points came almost at once.
     */
    private fun speed(): Float {
        val (firstTime, firstY) = points.first()
        val (lastTime, lastY) = points.last()
        return (lastY - firstY) * 1000 / (lastTime - firstTime).coerceAtLeast(1)
    }

    private fun start(event: MotionEvent, pass: (MotionEvent) -> Unit) {
        isMoving = true
        // From here, without a jump.
        downY = event.y
        cancelTouch(event, pass)
        view.animate().cancel()
        showBelow(true)
    }

    /** What was pressed is no longer. */
    private fun cancelTouch(event: MotionEvent, pass: (MotionEvent) -> Unit) {
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        pass(cancel)
        cancel.recycle()
    }

    /** The screen below is seen while this one goes down. Before Android 11, only at the end. */
    private fun showBelow(isShown: Boolean) {
        val canShow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        activity.window.setBackgroundDrawable(ColorDrawable(if (isShown && canShow) Color.TRANSPARENT else background))
        if (canShow) activity.setTranslucent(isShown)
    }

    private fun settle() {
        isWaiting = false
        isMoving = false
        view.animate().translationY(0f).setDuration(DURATION_MS).setInterpolator(DecelerateInterpolator())
            .withEndAction { if (!isMoving) showBelow(false) }.start()
    }

    private fun close() {
        isClosing = true
        view.animate().translationY(view.height.toFloat()).setDuration(DURATION_MS)
            .setInterpolator(DecelerateInterpolator()).withEndAction(onClosed).start()
    }

    companion object {
        private const val MIN_SHARE = 0.2f
        /** That of the drawer of Android. */
        private const val MIN_VELOCITY_DP = 400
        private const val DURATION_MS = 200L
        private const val SPEED_MS = 100L
    }
}

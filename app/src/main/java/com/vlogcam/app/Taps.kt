package com.vlogcam.app

import android.annotation.SuppressLint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View

/** One tap and double tap on the camera picture. A single tap waits a moment to be sure no second one follows. */
@SuppressLint("ClickableViewAccessibility")
fun View.onTaps(single: (Float, Float) -> Unit, double: () -> Unit) {
    val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { single(e.x, e.y); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { double(); return true }
    })
    setOnTouchListener { _, e -> detector.onTouchEvent(e); true }
}

package com.maru.play

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.OrientationEventListener

/**
 * The app always follows the device's orientation (manifest: fullSensor). The rotate button
 * forces the other orientation and hands control back to the sensor as soon as the device
 * itself is held that way (or turned somewhere else), so the two never fight.
 */
class OrientationController(private val activity: Activity) {
    private var forcedLandscape: Boolean? = null
    private var heldLandscape: Boolean? = null // how the device was held at the first reading

    private val sensor = object : OrientationEventListener(activity) {
        override fun onOrientationChanged(degrees: Int) {
            val target = forcedLandscape ?: return
            val held = when (degrees) {
                in 60..120, in 240..300 -> true
                in 0..30, in 330..359, in 150..210 -> false
                else -> return // flat or in between
            }
            val start = heldLandscape
            if (start == null) heldLandscape = held else if (held == target || held != start) stop()
        }
    }

    fun rotate() {
        val toLandscape =
            activity.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        forcedLandscape = toLandscape
        heldLandscape = null
        activity.requestedOrientation =
            if (toLandscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (sensor.canDetectOrientation()) sensor.enable() else stop()
    }

    /** Back to following the sensor. */
    fun stop() {
        if (forcedLandscape == null) return
        sensor.disable()
        forcedLandscape = null
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
    }
}

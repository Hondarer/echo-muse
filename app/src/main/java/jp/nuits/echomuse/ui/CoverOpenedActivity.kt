package jp.nuits.echomuse.ui

import android.app.Activity
import android.os.Bundle

/**
 * Takes the place of the camera app that Android opens when the slider leaves the lens, and does nothing.
 * Without any app for it, the window manager fails before it notes that the lens is free, so CameraCover would stay at closed.
 */
class CoverOpenedActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
    }
}

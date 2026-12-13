package com.georgebuilds.tvhome.fixture

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.window.OnBackInvokedDispatcher
import android.widget.TextView

class FixtureScreen : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            setText(R.string.fixture_screen)
            textSize = 32f
            gravity = Gravity.CENTER
        })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                ::finish
            )
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() = finish()
}

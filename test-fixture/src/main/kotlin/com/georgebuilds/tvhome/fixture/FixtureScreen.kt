package com.georgebuilds.tvhome.fixture

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

class FixtureScreen : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            setText(R.string.fixture_screen)
            textSize = 32f
            gravity = Gravity.CENTER
        })
    }
}

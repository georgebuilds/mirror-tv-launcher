package com.georgebuilds.tvhome.fixture

import android.app.Activity
import android.media.tv.TvInputInfo
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import android.window.OnBackInvokedDispatcher

class TvInputFixtureScreen : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data?.toString().orEmpty()
        val extraInputId = intent.getStringExtra(TvInputInfo.EXTRA_INPUT_ID).orEmpty()
        setContentView(TextView(this).apply {
            text = "TV Input Fixture open\n$uri\n$extraInputId"
            textSize = 24f
            gravity = Gravity.CENTER
        })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                ::finish,
            )
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() = finish()
}

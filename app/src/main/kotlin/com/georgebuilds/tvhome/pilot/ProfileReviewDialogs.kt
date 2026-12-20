package com.georgebuilds.tvhome.pilot

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Owns review paging and the focus handoff between the menu, review and Home preview. */
internal class ProfileReviewDialogs(
    private val context: Context,
    private val setPreviewOpen: (Boolean) -> Unit,
    private val restoreMenuFocus: () -> Unit,
) {
    var reviewDialog: AlertDialog? = null
        private set
    var homeDialog: Dialog? = null
        private set
    private var inlineSeeOnHomeButton: Button? = null

    fun showReview(
        builder: AlertDialog.Builder,
        pageCount: Int,
        description: (Int) -> String,
        fromPhone: Boolean,
        inlineHomePreview: Boolean,
        onDismiss: () -> Unit = {},
        seeOnHome: () -> Unit,
    ) {
        builder.setView(reviewBody(pageCount, description, fromPhone, inlineHomePreview, seeOnHome))
        if (!inlineHomePreview) builder.setNeutralButton(SEE_ON_HOME, null)
        val dialog = builder.create()
        reviewDialog = dialog
        setPreviewOpen(true)
        dialog.setOnDismissListener {
            if (reviewDialog === dialog) {
                reviewDialog = null
                inlineSeeOnHomeButton = null
                setPreviewOpen(false)
                restoreMenuFocus()
            }
            onDismiss()
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
        if (!inlineHomePreview) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { seeOnHome() }
        }
    }

    fun dismissReview() {
        reviewDialog?.dismiss()
        inlineSeeOnHomeButton = null
    }

    fun showHome(dialog: Dialog) {
        dialog.setOnDismissListener {
            homeDialog = null
            val returnTarget = inlineSeeOnHomeButton ?: reviewDialog?.getButton(AlertDialog.BUTTON_NEUTRAL)
            returnTarget?.requestFocus()
        }
        homeDialog = dialog
        dialog.show()
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()

    private fun reviewBody(
        pageCount: Int,
        description: (Int) -> String,
        fromPhone: Boolean,
        inlineHomePreview: Boolean,
        seeOnHome: () -> Unit,
    ): LinearLayout {
        val message = TextView(context).apply {
            textSize = 16f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val scroll = ScrollView(context).apply { addView(message) }
        val padding = dp(24)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, 0, padding, 0)
        }
        if (fromPhone) {
            body.addView(TextView(context).apply {
                setText(R.string.profile_review_from_phone)
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(8))
            })
        }
        inlineSeeOnHomeButton = null
        if (inlineHomePreview) {
            val previewButton = Button(context).apply {
                text = SEE_ON_HOME
                setOnClickListener { seeOnHome() }
            }
            inlineSeeOnHomeButton = previewButton
            body.addView(
                previewButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) },
            )
        }
        if (pageCount == 1) {
            message.text = description(0)
            body.addView(scroll)
            return body
        }

        val paging = LinearLayout(context)
        val previous = Button(context).apply { text = "Previous page" }
        val next = Button(context).apply { text = "Next page" }
        var page = 0
        fun showPage() {
            message.text = context.getString(R.string.home_pages, page + 1, pageCount) +
                "\n" + description(page)
            scroll.scrollTo(0, 0)
            previous.isEnabled = page > 0
            next.isEnabled = page < pageCount - 1
            if (page == 0 && previous.hasFocus()) next.requestFocus()
            if (page == pageCount - 1 && next.hasFocus()) previous.requestFocus()
        }
        previous.setOnClickListener { page--; showPage() }
        next.setOnClickListener { page++; showPage() }
        paging.addView(previous)
        paging.addView(next)
        body.addView(paging)
        body.addView(scroll)
        showPage()
        return body
    }

    private companion object {
        const val SEE_ON_HOME = "See on Home"
    }
}

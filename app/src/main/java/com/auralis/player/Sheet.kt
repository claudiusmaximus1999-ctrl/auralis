package com.auralis.player

import android.content.Context
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView

/** A panel that slides up from the bottom (replaces pop-up dialogs). */
class Sheet(
    private val host: View,
    private val scrim: View,
    private val panel: View,
    private val titleView: TextView,
    private val scroll: MaxHeightScrollView,
    private val body: LinearLayout
) {
    var isOpen = false
        private set

    init {
        scrim.setOnClickListener { hide() }
        scroll.maxHeightPx = (host.resources.displayMetrics.heightPixels * 0.6f).toInt()
    }

    fun show(title: String, fill: (LinearLayout) -> Unit) {
        titleView.text = title
        titleView.visibility = if (title.isEmpty()) View.GONE else View.VISIBLE
        body.removeAllViews()
        fill(body)
        host.visibility = View.VISIBLE
        isOpen = true
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(200).start()
        panel.translationY = 3000f
        panel.animate().translationY(0f).setDuration(280)
            .setInterpolator(DecelerateInterpolator(1.6f)).start()
    }

    /** Rebuild the content without animating (used for toggles). */
    fun refill(fill: (LinearLayout) -> Unit) {
        body.removeAllViews()
        fill(body)
    }

    fun hide(after: (() -> Unit)? = null) {
        if (!isOpen) {
            after?.invoke()
            return
        }
        isOpen = false
        val imm = host.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(host.windowToken, 0)
        scrim.animate().alpha(0f).setDuration(200).start()
        panel.animate().translationY(panel.height.toFloat() + 40f).setDuration(240)
            .setInterpolator(AccelerateInterpolator(1.4f))
            .withEndAction {
                host.visibility = View.GONE
                after?.invoke()
            }.start()
    }
}

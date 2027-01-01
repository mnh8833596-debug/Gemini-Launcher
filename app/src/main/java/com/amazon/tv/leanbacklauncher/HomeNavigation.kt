package com.amazon.tv.leanbacklauncher

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.leanback.widget.VerticalGridView
import androidx.recyclerview.widget.RecyclerView

internal class HomeNavigation(
    private val activity: MainActivity,
    private val home: VerticalGridView,
) {
    private val header: View = activity.findViewById(R.id.home_navigation_bar)
    private val homeButton: View = header.findViewById(R.id.home_start_button)
    private val appsButton: View = header.findViewById(R.id.home_apps_button)
    private val appsGrid: VerticalGridView = activity.findViewById(R.id.home_all_apps)
    private val emptyMessage: TextView = activity.findViewById(R.id.home_apps_empty)
    private var homeFocus: View? = null
    private var pendingContentFocus = false
    var showingApps = false
        private set

    init {
        header.visibility = View.VISIBLE
        homeButton.visibility = View.GONE
        appsButton.visibility = View.GONE
        appsGrid.visibility = View.GONE
        emptyMessage.visibility = View.GONE

        header.viewTreeObserver.addOnGlobalFocusChangeListener { _, focused ->
            if (focused != null) {
                val card = focused as? com.amazon.tv.leanbacklauncher.notifications.RecView
                if (card?.wallpaperUri.isNullOrBlank()) activity.restoreDefaultBackground()
            }
            if (home.hasFocus() && isContentCard(focused)) {
                homeFocus = focused
                pendingContentFocus = false
            }
        }

        home.adapter?.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = onHomeContentChanged()
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = onHomeContentChanged()
        })

        focusHomeTab()
    }

    private fun isContentCard(view: View?): Boolean =
        view is com.amazon.tv.leanbacklauncher.notifications.RecView ||
            view is com.amazon.tv.leanbacklauncher.apps.BannerView

    fun onHomeContentChanged() {
        if (pendingContentFocus && !home.hasFocus()) {
            header.post {
                if (pendingContentFocus && !home.hasFocus()) focusContent()
            }
        }
    }

    fun refreshApps() {
        // Disabled to save RAM since the secondary Apps tab is removed
    }

    fun showHome(restoreFocus: Boolean): Boolean {
        if (restoreFocus) focusContent()
        return false
    }

    fun focusHomeTab() {
        focusContent()
    }

    private fun focusContent() {
        pendingContentFocus = true
        home.visibility = View.VISIBLE
        home.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        (home as? HomeRowsGridView)?.beginFocusTransition()
        val previous = homeFocus?.takeIf { isContentCard(it) && it.isAttachedToWindow && it.isShown }
        if (previous?.requestFocus() != true || !home.hasFocus()) {
            homeFocus = null
            activity.homeAdapter?.focusFirstContent(home)
        }
    }
}

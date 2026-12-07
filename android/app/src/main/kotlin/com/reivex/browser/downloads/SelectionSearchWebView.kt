package com.reivex.browser.downloads

import android.content.Context
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView

/** Adds one command to Chromium's floating selection toolbar without replacing its own actions. */
internal class SelectionSearchWebView(context: Context, private val customSelection: Boolean = true) : WebView(context) {
    var requestSelectedTextSearch: ((ActionMode) -> Unit)? = null
    private val searchItemId = View.generateViewId()
    var onUserTouchStart: (() -> Unit)? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onUserTouchStart?.invoke()
        return super.dispatchTouchEvent(event)
    }

    fun maxViewScrollY(): Int =
        (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(scrollY.coerceAtLeast(0))

    /** WebView reports range and extent in the same native scroll units. */
    fun pageCaptureHeight(): Int? =
        computeVerticalScrollRange().takeIf { it > 0 && computeVerticalScrollExtent() == height }

    override fun startActionMode(callback: ActionMode.Callback, type: Int): ActionMode? {
        if (!customSelection || type != ActionMode.TYPE_FLOATING || requestSelectedTextSearch == null) {
            return super.startActionMode(callback, type)
        }
        return super.startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                val accepted = callback.onCreateActionMode(mode, menu)
                if (accepted) ensureAction(menu)
                return accepted
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                val changed = callback.onPrepareActionMode(mode, menu)
                return ensureAction(menu) || changed
            }

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                if (item.itemId != searchItemId) return callback.onActionItemClicked(mode, item)
                val action = requestSelectedTextSearch ?: return true
                action(mode)
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) = callback.onDestroyActionMode(mode)

            override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                val delegate = callback as? ActionMode.Callback2
                if (delegate == null) super.onGetContentRect(mode, view, outRect)
                else delegate.onGetContentRect(mode, view, outRect)
            }

            private fun ensureAction(menu: Menu): Boolean {
                if (requestSelectedTextSearch == null || menu.findItem(searchItemId) != null) return false
                menu.add(Menu.NONE, searchItemId, Menu.NONE, "Pesquisar em outra guia")
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                return true
            }
        }, type)
    }
}

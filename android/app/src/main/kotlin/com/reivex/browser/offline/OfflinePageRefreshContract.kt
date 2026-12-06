package com.reivex.browser.offline

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract

/**
 * Only the browser's explicit activity-for-result flow accepts a refresh request.
 * A returned ID is not authorization to use an arbitrary URL; the browser must
 * resolve it against its current normal-profile store before opening a tab.
 */
internal class OfflinePageRefreshContract :
    ActivityResultContract<OfflinePageRefreshContract.Open, OfflinePageRefreshContract.Selection?>() {
    data class Open(val workspace: String, val focusPageId: String? = null)
    data class Selection(val workspace: String, val pageId: String)

    override fun createIntent(context: Context, input: Open): Intent =
        OfflinePagesActivity.intent(context, input.workspace, input.focusPageId)
            .putExtra(ENABLE_REFRESH_RESULT, true)

    override fun parseResult(resultCode: Int, intent: Intent?): Selection? {
        if (resultCode != Activity.RESULT_OK || intent == null) return null
        val workspace = intent.getStringExtra(RESULT_WORKSPACE)?.takeIf { it.length in 1..128 } ?: return null
        val id = intent.getStringExtra(RESULT_PAGE_ID)?.takeIf(PAGE_ID_PATTERN::matches) ?: return null
        return Selection(workspace, id)
    }

    companion object {
        private const val ENABLE_REFRESH_RESULT = "reivex.offline.enable_refresh_result"
        private const val RESULT_WORKSPACE = "reivex.offline.result_workspace"
        private const val RESULT_PAGE_ID = "reivex.offline.result_page_id"
        private val PAGE_ID_PATTERN = Regex("[0-9a-f]{32}")

        fun isRefreshResultEnabled(intent: Intent): Boolean =
            intent.getBooleanExtra(ENABLE_REFRESH_RESULT, false)

        fun selectionResult(workspace: String, pageId: String): Intent =
            Intent().putExtra(RESULT_WORKSPACE, workspace).putExtra(RESULT_PAGE_ID, pageId)
    }
}

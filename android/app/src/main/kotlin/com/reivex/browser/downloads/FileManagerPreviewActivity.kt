package com.reivex.browser.downloads

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import com.reivex.browser.medialibrary.video.WithVideoPip

/** Full-screen reader launched only from the SAF manager after its repository validates the item. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class FileManagerPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data?.takeIf {
            intent.action == ACTION_PREVIEW && it.scheme == "content" &&
                !it.authority.isNullOrBlank() && it.fragment == null
        }
        val category = intent.getStringExtra(EXTRA_CATEGORY)?.let { value ->
            FileLibraryCategory.entries.firstOrNull { it.name == value }
        }?.takeIf { it in internalCategories }
        if (uri == null || category == null) {
            finish()
            return
        }

        setContent {
            ReiVexComposeTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    WithVideoPip(this@FileManagerPreviewActivity) {
                        LocalFileLibraryViewer(category, uri, listOf(uri), onBack = { finish() })
                    }
                }
            }
        }
    }

    companion object {
        private const val ACTION_PREVIEW = "com.reivex.browser.action.PREVIEW_SAF_FILE"
        private const val EXTRA_CATEGORY = "com.reivex.browser.extra.SAF_FILE_CATEGORY"
        private val internalCategories = setOf(
            FileLibraryCategory.VIDEOS,
            FileLibraryCategory.MUSIC,
            FileLibraryCategory.IMAGES,
            FileLibraryCategory.DOCUMENTS,
        )

        internal fun createIntent(context: Context, uri: Uri, category: FileLibraryCategory): Intent =
            Intent(context, FileManagerPreviewActivity::class.java).apply {
                action = ACTION_PREVIEW
                data = uri
                putExtra(EXTRA_CATEGORY, category.name)
            }
    }
}

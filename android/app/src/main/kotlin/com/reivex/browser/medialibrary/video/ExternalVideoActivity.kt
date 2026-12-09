package com.reivex.browser.medialibrary.video

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import com.reivex.browser.ui.theme.ReiVexOriginalPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android's Open with entry point. Accept only readable local content URIs, not network URLs. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ExternalVideoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent
        val uri = incoming.data?.takeIf {
            incoming.action == Intent.ACTION_VIEW && LocalVideoCatalog.isLocalReadableUri(it)
        }
        setContent {
            ReiVexComposeTheme {
                ReiVexOriginalPlayerTheme {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        WithVideoPip(this@ExternalVideoActivity) {
                            val result by produceState<Pair<Boolean, LocalVideo?>>(false to null, uri) {
                                val video = withContext(Dispatchers.IO) {
                                    uri?.let { candidate ->
                                        runCatching {
                                            // Android grants access to the exact document through ACTION_VIEW.
                                            // Check readability before constructing the existing player request.
                                            contentResolver.openAssetFileDescriptor(candidate, "r")?.use { true }
                                                ?: return@runCatching null
                                            LocalVideoCatalog.from(contentResolver, listOf(candidate)).firstOrNull()
                                                ?: LocalVideoCatalog.parse(
                                                    candidate.lastPathSegment?.substringAfterLast('/') ?: "Vídeo",
                                                    contentResolver.getType(candidate) ?: incoming.type,
                                                    candidate,
                                                    null,
                                                )
                                        }.getOrNull()
                                    }
                                }
                                value = true to video
                            }
                            val video = result.second
                            if (video != null) {
                                val request = remember(video) {
                                    createPlayerContentRequest(video, listOf(video), emptyMap())
                                }
                                ReiVexPlayerContent(request, onExit = { finish() })
                            } else {
                                Column(
                                    Modifier.fillMaxSize(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    if (!result.first) CircularProgressIndicator()
                                    else {
                                        Text("Vídeo indisponível ou sem permissão.")
                                        TextButton(onClick = { finish() }) { Text("Voltar") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

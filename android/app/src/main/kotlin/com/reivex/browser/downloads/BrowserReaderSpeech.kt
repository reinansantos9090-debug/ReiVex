package com.reivex.browser.downloads

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale

internal data class BrowserReaderSpeechState(
    val ready: Boolean = false,
    val speaking: Boolean = false,
    val message: String = "Preparando voz local…",
)

internal object BrowserReaderSpeechPolicy {
    fun chooseLocalVoice(voices: Iterable<Voice>, locale: Locale): Voice? =
        voices.asSequence()
            .filterNot { it.isNetworkConnectionRequired }
            .sortedWith(
                compareBy<Voice> { it.locale.language != locale.language }
                    .thenBy { it.locale.country != locale.country }
                    .thenBy { it.name },
            )
            .firstOrNull()

    /** Split without losing text, preferring whitespace while respecting Android's input cap. */
    fun chunks(text: String, maxLength: Int): List<String> {
        require(maxLength > 0)
        if (text.isEmpty()) return emptyList()
        val result = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            val hardEnd = minOf(start + maxLength, text.length)
            var end = hardEnd
            if (hardEnd < text.length) {
                val whitespace = text.lastIndexOfAny(charArrayOf(' ', '\n', '\r', '\t'), hardEnd - 1)
                if (whitespace >= start) end = whitespace + 1
            }
            if (end <= start) end = hardEnd
            if (end < text.length && end > start + 1 && Character.isHighSurrogate(text[end - 1]) &&
                Character.isLowSurrogate(text[end])) end--
            result += text.substring(start, end)
            start = end
        }
        return result
    }
}

internal class BrowserReaderSpeechController(
    context: Context,
    private val onState: (BrowserReaderSpeechState) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var closed = false
    private var selectedVoice: Voice? = null
    private var currentChunks: List<String> = emptyList()
    private var nextChunk = 0
    private var activeUtteranceId: String? = null
    private var state = BrowserReaderSpeechState()
    private val engine = TextToSpeech(context.applicationContext) { status ->
        mainHandler.post { onInitialized(status) }
    }

    init {
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit

            override fun onDone(utteranceId: String) {
                mainHandler.post {
                    if (closed || utteranceId != activeUtteranceId) return@post
                    activeUtteranceId = null
                    nextChunk++
                    speakNext()
                }
            }

            override fun onError(utteranceId: String) {
                mainHandler.post { failIfCurrent(utteranceId) }
            }

            override fun onError(utteranceId: String, errorCode: Int) {
                mainHandler.post { failIfCurrent(utteranceId) }
            }
        })
    }

    private fun onInitialized(status: Int) {
        if (closed) return
        if (status != TextToSpeech.SUCCESS) {
            update(BrowserReaderSpeechState(message = "Não foi possível iniciar a voz do Android."))
            return
        }
        val voice = runCatching {
            BrowserReaderSpeechPolicy.chooseLocalVoice(engine.voices.orEmpty(), Locale.getDefault())
        }.getOrNull()
        if (voice == null) {
            update(BrowserReaderSpeechState(
                message = "Nenhuma voz local compatível está instalada. Instale uma voz nas configurações de texto para voz do Android.",
            ))
            return
        }
        val configured = runCatching {
            engine.setVoice(voice) == TextToSpeech.SUCCESS &&
                engine.voice?.let { it.name == voice.name && !it.isNetworkConnectionRequired } == true
        }.getOrDefault(false)
        if (!configured) {
            update(BrowserReaderSpeechState(message = "Não foi possível selecionar uma voz local do Android."))
            return
        }
        selectedVoice = voice
        update(BrowserReaderSpeechState(
            ready = true,
            message = "Voz local pronta: ${voice.locale.displayName}.",
        ))
    }

    fun speak(document: BrowserReaderDocument) {
        if (closed || selectedVoice == null || !state.ready) return
        val text = document.blocks.joinToString("\n\n") { it.text }
        currentChunks = BrowserReaderSpeechPolicy.chunks(
            text,
            TextToSpeech.getMaxSpeechInputLength(),
        )
        nextChunk = 0
        activeUtteranceId = null
        if (currentChunks.isEmpty()) {
            update(state.copy(message = "Não há texto para ler em voz alta."))
            return
        }
        speakNext()
    }

    private fun speakNext() {
        if (closed) return
        if (nextChunk >= currentChunks.size) {
            currentChunks = emptyList()
            activeUtteranceId = null
            update(BrowserReaderSpeechState(ready = true, message = "Leitura concluída."))
            return
        }
        val id = "reivex-reader-${System.nanoTime()}-$nextChunk"
        activeUtteranceId = id
        update(BrowserReaderSpeechState(ready = true, speaking = true, message = "Lendo com a voz local do Android…"))
        val result = runCatching {
            val installed = engine.voice
            if (installed == null || installed.isNetworkConnectionRequired || installed.name != selectedVoice?.name)
                TextToSpeech.ERROR
            else engine.speak(currentChunks[nextChunk], TextToSpeech.QUEUE_FLUSH, null, id)
        }.getOrDefault(TextToSpeech.ERROR)
        if (result == TextToSpeech.ERROR) failIfCurrent(id)
    }

    private fun failIfCurrent(utteranceId: String) {
        if (closed || utteranceId != activeUtteranceId) return
        stopEngine()
        update(BrowserReaderSpeechState(
            ready = selectedVoice != null,
            message = "A voz do Android não conseguiu ler este trecho. Tente novamente ou confira a voz instalada.",
        ))
    }

    fun stop() {
        if (closed) return
        stopEngine()
        update(BrowserReaderSpeechState(
            ready = selectedVoice != null,
            message = if (selectedVoice == null) state.message else "Leitura interrompida.",
        ))
    }

    private fun stopEngine() {
        runCatching { engine.stop() }
        currentChunks = emptyList()
        nextChunk = 0
        activeUtteranceId = null
    }

    fun shutdown() {
        if (closed) return
        stopEngine()
        closed = true
        runCatching { engine.shutdown() }
    }

    private fun update(next: BrowserReaderSpeechState) {
        state = next
        onState(next)
    }
}

@Composable
internal fun BrowserReaderSpeechControls(document: BrowserReaderDocument) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var speechState by remember(document) { mutableStateOf(BrowserReaderSpeechState()) }
    val controller = remember(document, context.applicationContext) {
        BrowserReaderSpeechController(context.applicationContext) { speechState = it }
    }

    DisposableEffect(controller, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) controller.stop()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.shutdown()
        }
    }

    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        TextButton(
            enabled = speechState.ready && !speechState.speaking,
            onClick = { controller.speak(document) },
        ) { Text("Ler em voz alta") }
        if (speechState.speaking) {
            TextButton(onClick = controller::stop) { Text("Parar") }
        }
    }
    Text(
        speechState.message,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

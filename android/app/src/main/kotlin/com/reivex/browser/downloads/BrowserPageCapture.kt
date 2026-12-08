package com.reivex.browser.downloads

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.webkit.WebView
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FilterOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Window-copy implementation for the attached, unobstructed normal WebView. */
internal class BrowserPageCapture(
    private val view: SelectionSearchWebView,
    private val window: Window,
    private val sameDocument: () -> Boolean,
    private val canCapture: () -> Boolean,
) {
    private data class Geometry(val rect: Rect, val documentHeight: Int)
    private val handler = Handler(Looper.getMainLooper())
    private var originalScroll: Pair<Int, Int>? = null
    private var verticalScrollbar: Boolean? = null

    fun originalScrollForTab(url: String): Pair<Int, Int>? =
        originalScroll?.takeIf { view.url == url }

    /** Forget UI restoration data: a dead renderer cannot be scrolled or reconfigured. */
    fun discardRenderer() {
        originalScroll = null
        verticalScrollbar = null
    }

    /** Also called synchronously before the Activity saves a retained tab. */
    fun restore() {
        val position = originalScroll
        originalScroll = null
        verticalScrollbar?.let { view.isVerticalScrollBarEnabled = it }
        if (position != null && sameDocument()) view.scrollTo(position.first, position.second)
        verticalScrollbar = null
    }

    @RequiresApi(26)
    suspend fun capture(): Bitmap {
        val geometry = geometry()
            ?: throw BrowserPageCaptureAbort("A página precisa estar totalmente visível e sem sobreposições.")
        val rect = geometry.rect
        val budget = Runtime.getRuntime().maxMemory() / 32L // ARGB_8888 working images: at most one eighth of the heap.
        val plan = BrowserPageCapturePlan.slices(rect.width(), rect.height(), geometry.documentHeight, budget)
            ?: throw BrowserPageCaptureAbort("A página é grande demais para capturar inteira neste aparelho.")
        val result = Bitmap.createBitmap(rect.width(), geometry.documentHeight, Bitmap.Config.ARGB_8888)
        result.density = Bitmap.DENSITY_NONE
        var complete = false
        try {
            originalScroll = view.scrollX to view.scrollY
            verticalScrollbar = view.isVerticalScrollBarEnabled
            view.isVerticalScrollBarEnabled = false
            val canvas = Canvas(result)
            val finished = withTimeoutOrNull(9_000L) {
                capturePageSlices(plan, geometry, ::geometry, { view.scrollY },
                    scrollTo = { view.scrollTo(0, it) },
                    awaitFrame = { awaitVisualFrame() },
                    copy = { slice, validate ->
                        val bitmap = pixelCopy(rect)
                        try {
                            validate()
                            verifyOverlap(result, bitmap, slice)
                            val from = Rect(0, slice.sourceTop, rect.width(), slice.sourceTop + slice.newRows)
                            val to = Rect(0, slice.outputTop, rect.width(), slice.outputBottom)
                            canvas.drawBitmap(bitmap, from, to, null)
                        } finally {
                            bitmap.recycle()
                        }
                    },
                    atEnd = { !view.canScrollVertically(1) },
                    stabilize = { delay(180); awaitVisualFrame() },
                )
                true
            } == true
            if (!finished) throw BrowserPageCaptureAbort("O WebView demorou demais para desenhar a página.")
            complete = true
            return result
        } finally {
            restore()
            if (!complete) result.recycle()
        }
    }

    private fun geometry(): Geometry? {
        val decor = window.peekDecorView() ?: return null
        val insets = ViewCompat.getRootWindowInsets(view)
        if (!sameDocument() || !canCapture() || !view.isAttachedToWindow || !view.isShown ||
            !view.hasWindowFocus() || !view.isHardwareAccelerated ||
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0 ||
            insets == null || insets.isVisible(WindowInsetsCompat.Type.ime()) ||
            view.scrollX != 0 || view.canScrollHorizontally(1) || view.canScrollHorizontally(-1) ||
            view.paddingLeft != 0 || view.paddingRight != 0 || view.paddingTop != 0 || view.paddingBottom != 0
        ) return null
        var ancestor: View? = view
        while (ancestor != null) {
            if (!ancestor.matrix.isIdentity || ancestor.alpha != 1f) return null
            ancestor = ancestor.parent as? View
        }
        val visible = Rect()
        if (!view.getGlobalVisibleRect(visible) || visible.width() != view.width || visible.height() != view.height)
            return null
        val location = IntArray(2).also(view::getLocationInWindow)
        val origin = IntArray(2).also(decor::getLocationInWindow)
        val rect = Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
        val bounds = Rect(origin[0], origin[1], origin[0] + decor.width, origin[1] + decor.height)
        if (!bounds.contains(rect)) return null
        val height = view.pageCaptureHeight() ?: return null
        return Geometry(rect, height)
    }

    private suspend fun awaitVisualFrame() {
        suspendCancellableCoroutine { continuation ->
            view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            })
        }
        val observer = view.viewTreeObserver
        if (!observer.isAlive) throw BrowserPageCaptureAbort("A página saiu da tela.")
        if (Build.VERSION.SDK_INT >= 29) {
            suspendCancellableCoroutine { continuation ->
                val callback = Runnable { if (continuation.isActive) continuation.resume(Unit) }
                observer.registerFrameCommitCallback(callback)
                continuation.invokeOnCancellation {
                    handler.post { if (observer.isAlive) observer.unregisterFrameCommitCallback(callback) }
                }
                view.invalidate()
            }
        } else {
            // No frame-commit callback on 26–28. Wait for a draw and another
            // display frame. Overlap verification rejects detected stale frames.
            suspendCancellableCoroutine { continuation ->
                var drawn = false
                lateinit var listener: ViewTreeObserver.OnDrawListener
                val afterDraw = Runnable {
                    if (observer.isAlive) observer.removeOnDrawListener(listener)
                    if (continuation.isActive) continuation.resume(Unit)
                }
                listener = ViewTreeObserver.OnDrawListener {
                    if (!drawn) {
                        drawn = true
                        view.postOnAnimation(afterDraw)
                    }
                }
                observer.addOnDrawListener(listener)
                continuation.invokeOnCancellation {
                    handler.post {
                        if (observer.isAlive) observer.removeOnDrawListener(listener)
                        view.removeCallbacks(afterDraw)
                    }
                }
                view.invalidate()
            }
        }
    }

    @OptIn(InternalCoroutinesApi::class)
    @RequiresApi(26)
    private suspend fun pixelCopy(rect: Rect): Bitmap = suspendCancellableCoroutine { continuation ->
        val bitmap = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(window, Rect(rect), bitmap, { result ->
                if (result == PixelCopy.SUCCESS) {
                    // PixelCopy may finish after cancellation. Its bitmap stays
                    // valid until that callback, then either transfers or is recycled.
                    val token = continuation.tryResume(bitmap, null) { _, image, _ -> image.recycle() }
                    if (token != null) continuation.completeResume(token) else bitmap.recycle()
                } else {
                    bitmap.recycle()
                    val error = BrowserPageCaptureAbort("O dispositivo não conseguiu copiar a imagem da página.")
                    continuation.tryResumeWithException(error)?.let(continuation::completeResume)
                }
            }, handler)
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            continuation.resumeWithException(BrowserPageCaptureAbort("A janela ainda não pôde ser capturada."))
        }
    }

    private fun verifyOverlap(result: Bitmap, bitmap: Bitmap, slice: BrowserPageCapturePlan.Slice) {
        val rows = slice.verifyRows
        if (rows == 0) return
        val width = result.width
        val old = IntArray(width)
        val new = IntArray(width)
        for (row in 0 until rows) {
            result.getPixels(old, 0, width, 0, slice.outputTop - rows + row, width, 1)
            bitmap.getPixels(new, 0, width, 0, slice.sourceTop - rows + row, width, 1)
            if (!old.contentEquals(new)) throw BrowserPageCaptureAbort(
                "A página mudou entre as fatias. Conteúdo em movimento ou sobreposto pode impedir a captura.",
            )
        }
    }
}

/** Only fresh SAF documents are accepted. The destination is never used as a temporary file. */
internal class BrowserPagePngDestination(private val context: Context, private val uri: Uri) {
    private var owned = false
    private var writing = false

    suspend fun verifyNew(): Boolean = withContext(Dispatchers.IO) {
        if (uri.scheme != "content" || !DocumentsContract.isDocumentUri(context, uri)) return@withContext false
        owned = isEmpty()
        owned
    }

    suspend fun save(bitmap: Bitmap): Boolean {
        val job = currentCoroutineContext()[Job]
        return withContext(Dispatchers.IO) {
            if (!owned) return@withContext false
            job?.ensureActive()
            // rw opens without truncation. Refuse providers that cannot prove
            // the selected document is still empty when the descriptor opens.
            val descriptor = context.contentResolver.openFileDescriptor(uri, "rw") ?: return@withContext false
            if (descriptor.statSize != 0L) {
                owned = false
                descriptor.close()
                return@withContext false
            }
            val output = ParcelFileDescriptor.AutoCloseOutputStream(descriptor)
            val success = output.use { raw ->
                job?.ensureActive()
                writing = true
                val guarded = object : FilterOutputStream(raw) {
                    override fun write(value: Int) {
                        job?.ensureActive()
                        out.write(value)
                    }
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        job?.ensureActive()
                        out.write(bytes, offset, length)
                    }
                }
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, guarded)) false
                else {
                    guarded.flush()
                    descriptor.statSize > 0L
                }
            }
            job?.ensureActive()
            success
        }
    }

    fun acceptSaved() { owned = false }

    /** Report an incomplete write that the document provider refused to remove. */
    suspend fun discard(): Boolean = withContext(Dispatchers.IO) {
        val incomplete = owned && writing
        val deleted = owned && runCatching {
            (writing || isEmpty()) && DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)
        owned = false
        !incomplete || deleted
    }

    private fun isEmpty(): Boolean =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            it.moveToFirst() && !it.isNull(0) && it.getLong(0) == 0L
        } == true
}

package com.reivex.browser.filehub.webdav

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavDirectCopyTest {
    @Test
    fun rejectedResponsesNeverOpenOrTruncateTheDestination() {
        val cases = listOf(
            Triple(302, Body(""), WebDavTransferFailure.REDIRECT_REFUSED),
            Triple(307, Body(""), WebDavTransferFailure.REDIRECT_REFUSED),
            Triple(401, Body(""), WebDavTransferFailure.SERVER_REJECTED),
            Triple(403, Body(""), WebDavTransferFailure.SERVER_REJECTED),
            Triple(206, Body("abc"), WebDavTransferFailure.SERVER_REJECTED),
            Triple(200, null, WebDavTransferFailure.INVALID_RESPONSE),
            Triple(200, Body("abcd"), WebDavTransferFailure.SIZE_CHANGED)
        )
        for ((code, body, reason) in cases) {
            val destination = Destination()
            session { response(it, code, body) }.use { session ->
                assertEquals(WebDavTransferResult.Failure(reason),
                    session.downloadTo(review(session), destination::open))
            }
            assertEquals(0, destination.opens)
            assertEquals("existing bytes", destination.bytes())
            if (body != null) assertTrue(body.closed)
        }
    }

    @Test
    fun reviewedCopyOpensOnceClosesBeforeSuccessAndCannotBeReused() {
        val body = Body("abc")
        val destination = Destination()
        var requests = 0
        session { request ->
            requests++
            assertEquals("GET", request.method)
            assertEquals("${ROOT}report", request.url.toString())
            assertEquals("identity", request.header("Accept-Encoding"))
            assertEquals("Basic Zml4dHVyZTp1bml0", request.header("Authorization"))
            assertEquals(0, destination.opens)
            response(request, 200, body)
        }.use { session ->
            val handoff = review(session)
            assertEquals(WebDavTransferResult.Success(3), session.downloadTo(handoff, destination::open))
            assertEquals(WebDavTransferResult.Failure(WebDavTransferFailure.INVALID_OR_USED_REVIEW),
                session.downloadTo(handoff, destination::open))
        }
        assertEquals(1, requests)
        assertEquals(1, destination.opens)
        assertEquals(1, destination.closes)
        assertEquals("abc", destination.bytes())
        assertTrue(body.closed)
    }

    @Test
    fun streamedSizeChangesAfterOpeningCloseTheDestinationAndReportItsState() {
        for (payload in listOf("ab", "abcd")) {
            val body = Body(payload, length = -1)
            val destination = Destination()
            session { response(it, 200, body) }.use { session ->
                assertEquals(WebDavTransferResult.Failure(WebDavTransferFailure.SIZE_CHANGED, true),
                    session.downloadTo(review(session), destination::open))
            }
            assertEquals(1, destination.opens)
            assertEquals(1, destination.closes)
            assertEquals(if (payload == "ab") "ab" else "", destination.bytes())
            assertTrue(body.closed)
        }
    }

    @Test
    fun readWriteFlushAndCloseErrorsAfterOpeningReportPossibleChanges() {
        for (stage in listOf("read", "write", "flush", "close")) {
            val body = Body("abc", failRead = stage == "read")
            val destination = Destination(stage)
            session { response(it, 200, body) }.use { session ->
                assertEquals(WebDavTransferResult.Failure(WebDavTransferFailure.CONNECTION_FAILED, true),
                    session.downloadTo(review(session), destination::open))
            }
            assertEquals(1, destination.opens)
            assertEquals(1, destination.closes)
            assertTrue(body.closed)
        }
    }

    @Test
    fun failedOpenAttemptMayTruncateEvenWithoutReturningAStream() {
        val openFailures = listOf(null, IOException("fixture I/O detail"), SecurityException("fixture permission detail"))
        for (openFailure in openFailures) {
            val body = Body("abc")
            val destination = Destination()
            session { response(it, 200, body) }.use { session ->
                assertEquals(WebDavTransferResult.Failure(WebDavTransferFailure.DESTINATION_UNAVAILABLE, true),
                    session.downloadTo(review(session), openOutput = {
                        destination.truncateForOpenAttempt()
                        if (openFailure != null) throw openFailure
                        null
                    }))
            }
            assertEquals(1, destination.opens)
            assertEquals(0, destination.closes)
            assertEquals("", destination.bytes())
            assertTrue(body.closed)
        }
    }

    @Test
    fun cancelledDestinationOpenPropagatesCancellationAndClosesResponse() {
        val body = Body("abc")
        val destination = Destination()
        session { response(it, 200, body) }.use { session ->
            val failure = assertThrows(CancellationException::class.java) {
                session.downloadTo(review(session), openOutput = {
                    destination.truncateForOpenAttempt()
                    throw CancellationException("fixture cancelled during open")
                })
            }
            assertEquals("fixture cancelled during open", failure.message)
        }
        assertEquals(1, destination.opens)
        assertEquals(0, destination.closes)
        assertTrue(body.closed)
    }

    @Test
    fun cancelledJobDoesNotWriteAChunkReturnedByTheReader() {
        val job = Job()
        val body = Body("abc", afterRead = { job.cancel() })
        val destination = Destination()
        session { response(it, 200, body) }.use { session ->
            assertThrows(CancellationException::class.java) {
                session.downloadTo(review(session), destination::open, checkCancellation = { job.ensureActive() })
            }
        }
        assertEquals(1, destination.opens)
        assertEquals(1, destination.closes)
        assertEquals("", destination.bytes())
        assertTrue(body.closed)
    }

    @Test
    fun closingSessionDuringReadStopsTheWriteAndReportsPossibleChanges() {
        lateinit var body: Body
        val destination = Destination()
        session { response(it, 200, body) }.use { session ->
            body = Body("abc", afterRead = session::close)
            assertEquals(WebDavTransferResult.Failure(WebDavTransferFailure.CONNECTION_FAILED, true),
                session.downloadTo(review(session), destination::open))
        }
        assertEquals(1, destination.opens)
        assertEquals(1, destination.closes)
        assertEquals("", destination.bytes())
        assertTrue(body.closed)
    }

    @Test
    fun connectionFailureBeforeHeadersLeavesDestinationUntouched() {
        val destination = Destination()
        session { throw IOException("fixture exception detail") }.use { session ->
            assertEquals(WebDavTransferResult.Failure(WebDavTransferFailure.CONNECTION_FAILED),
                session.downloadTo(review(session), destination::open))
        }
        assertEquals(0, destination.opens)
        assertEquals("existing bytes", destination.bytes())
    }

    @Test
    fun cancellationBeforeHeadersLeavesDestinationUntouchedEvenIfAResponseArrives() {
        val waitingForHeaders = CountDownLatch(1)
        val releaseHeaders = CountDownLatch(1)
        val body = Body("abc")
        val destination = Destination()
        val executor = Executors.newSingleThreadExecutor()
        session { request ->
            waitingForHeaders.countDown()
            assertTrue(releaseHeaders.await(5, TimeUnit.SECONDS))
            response(request, 200, body)
        }.use { session ->
            try {
                val handoff = review(session)
                val result = executor.submit<WebDavTransferResult> {
                    session.downloadTo(handoff, destination::open)
                }
                assertTrue(waitingForHeaders.await(5, TimeUnit.SECONDS))
                assertEquals(0, destination.opens)
                session.close()
                releaseHeaders.countDown()
                val failure = result.get(5, TimeUnit.SECONDS) as WebDavTransferResult.Failure
                assertEquals(WebDavTransferFailure.CONNECTION_FAILED, failure.reason)
                assertFalse(failure.destinationMayHaveChanged)
                assertEquals(0, destination.opens)
                assertEquals("existing bytes", destination.bytes())
                assertTrue(body.closed)
            } finally {
                releaseHeaders.countDown()
                executor.shutdownNow()
            }
        }
    }

    private fun session(reply: (Request) -> Response) = WebDavBrowserSession(
        ROOT,
        WebDavCredentials("fixture", "unit"),
        Call.Factory { request -> FixtureCall(request, reply) }
    )

    private fun review(session: WebDavBrowserSession, size: Long = 3L): WebDavDownloadHandoff =
        requireNotNull(session.reviewForDownload(WebDavEntry(
            session.root.sessionToken, "${ROOT}report".toHttpUrl(), "report", false, size, null
        )))

    private fun response(request: Request, code: Int, body: ResponseBody?): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("fixture").header("Location", "https://elsewhere.example/")
            .body(body).build()

    private class FixtureCall(
        private val request: Request,
        private val reply: (Request) -> Response
    ) : Call {
        @Volatile private var cancelled = false
        private var executed = false
        override fun request() = request
        override fun execute(): Response {
            executed = true
            return reply(request)
        }
        override fun enqueue(responseCallback: Callback) = error("Unexpected asynchronous request")
        override fun cancel() { cancelled = true }
        override fun isCanceled() = cancelled
        override fun isExecuted() = executed
        override fun timeout() = Timeout.NONE
        override fun clone() = FixtureCall(request, reply)
    }

    private class Body(
        text: String,
        private val length: Long = text.toByteArray().size.toLong(),
        failRead: Boolean = false,
        afterRead: () -> Unit = {}
    ) : ResponseBody() {
        var closed = false
            private set
        private val source = object : ForwardingSource(Buffer().writeUtf8(text)) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (failRead) throw IOException("fixture read detail")
                val count = super.read(sink, byteCount)
                afterRead()
                return count
            }

            override fun close() {
                closed = true
                super.close()
            }
        }.buffer()

        override fun source() = source
        override fun contentLength() = length
        override fun contentType() = null
    }

    private class Destination(private val failStage: String? = null) {
        var opens = 0
            private set
        var closes = 0
            private set
        private val output = object : ByteArrayOutputStream() {
            init {
                val existing = "existing bytes".toByteArray()
                super.write(existing, 0, existing.size)
            }

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                failAt("write")
                super.write(bytes, offset, length)
            }

            override fun flush() = failAt("flush")

            override fun close() {
                closes++
                failAt("close")
            }

            private fun failAt(stage: String) {
                if (failStage == stage) throw IOException("fixture destination detail")
            }
        }

        fun open(): ByteArrayOutputStream {
            truncateForOpenAttempt()
            return output
        }

        fun truncateForOpenAttempt() {
            opens++
            output.reset()
        }

        fun bytes() = output.toString(Charsets.UTF_8.name())
    }

    companion object {
        private const val ROOT = "https://dav.example/folder/"
    }
}

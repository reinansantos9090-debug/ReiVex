package com.reivex.browser.torrent

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import java.time.Duration
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TorrentHandoffActivityTest {
    private val hash = "17".repeat(20)
    private val firstMagnet = "magnet:?xt=urn:btih:$hash"
    private val secondMagnet = "magnet:?xt=urn:btih:${"28".repeat(20)}"

    @Test fun editorShowsReadOnlyMagnetIdentityAndExactIndexWithoutTrackerCredentials() {
        val source = "$firstMagnet&tr=https%3A%2F%2Ftracker.example.com%2Fannounce%3Fpasskey%3Dsynthetic"
        val parsed = requireNotNull(torrentMagnetInput(source))

        assertEquals("$firstMagnet&so=16", torrentHandoffEditorLink(parsed, 16))
        assertEquals(firstMagnet, torrentHandoffEditorLink(parsed, null))
        assertEquals(source, parsed.source)
    }

    @Test fun editorPreservesV2MultihashPrefix() {
        val v2 = "magnet:?xt=urn:btmh:1220${"ab".repeat(32)}"
        assertEquals("$v2&so=0", torrentHandoffEditorLink(requireNotNull(torrentMagnetInput(v2)), 0))
    }

    @Test fun editorDisplaysSelectedAndTotalSizeOnlyAfterMetadataIsAvailable() {
        val first = TorrentMember("one.bin", 2L, index = 0)
        val selected = TorrentMember("two.bin", 3L, index = 16)
        val files = listOf(first, selected)

        assertNull(torrentHandoffEditorSize(emptyList(), null) { error("Size is not known yet") })
        assertEquals("3 B / 5 B", torrentHandoffEditorSize(files, selected) { "$it B" })
    }

    @Test fun briefFocusLossKeepsOnlyTheAlreadyStartedLookup() {
        val controller = Robolectric.buildActivity(TorrentHandoffActivity::class.java, indexedIntent(0))
            .create().start().resume()
        val activity = controller.get()
        val current = activity.delivery
        val lookup = Job()
        val another = Job()
        activity.onWindowFocusChanged(false)

        assertFalse(activity.claimMetadataLookup(current, lookup))
        activity.onWindowFocusChanged(true)
        assertTrue(activity.claimMetadataLookup(current, lookup))
        activity.onWindowFocusChanged(false)
        assertFalse(activity.claimMetadataLookup(current, another))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertTrue(lookup.isActive)

        activity.onWindowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(TORRENT_HANDOFF_FOCUS_GRACE_MILLIS))
        assertTrue(lookup.isActive)
        assertFalse(activity.claimMetadataLookup(current, another))
        controller.pause()
        assertTrue(lookup.isCancelled)
        another.cancel()
    }

    @Test fun expiredFocusGraceCancelsLookupAndRequiresFreshFocus() {
        val controller = Robolectric.buildActivity(TorrentHandoffActivity::class.java, indexedIntent(0))
            .create().start().resume()
        val activity = controller.get()
        val current = activity.delivery
        val lookup = Job()
        activity.onWindowFocusChanged(true)
        assertTrue(activity.claimMetadataLookup(current, lookup))

        activity.onWindowFocusChanged(false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(TORRENT_HANDOFF_FOCUS_GRACE_MILLIS))
        assertTrue(lookup.isCancelled)
        val retry = Job()
        assertFalse(activity.claimMetadataLookup(current, retry))

        activity.onWindowFocusChanged(true)
        assertTrue(activity.claimMetadataLookup(current, retry))
        // A late finally block must not release a replacement lease.
        activity.releaseMetadataLookup(lookup)
        activity.closeHandoff(current)
        assertTrue(retry.isCancelled)
        assertTrue(activity.isFinishing)
    }

    @Test fun onlyDistinctIntentEndsCurrentLookupAndRejectsItsOldLease() {
        val controller = Robolectric.buildActivity(TorrentHandoffActivity::class.java, indexedIntent(0))
            .create().start().resume()
        val activity = controller.get()
        val current = activity.delivery
        val original = Job()
        activity.onWindowFocusChanged(true)
        assertTrue(activity.claimMetadataLookup(current, original))

        controller.newIntent(indexedIntent(0))
        assertSame(current, activity.delivery)
        assertTrue(original.isActive)
        controller.newIntent(indexedIntent(2))
        assertTrue(original.isCancelled)
        assertEquals(2, activity.delivery.request?.memberIndex)
        val replacement = Job()
        assertFalse(activity.claimMetadataLookup(current, replacement))
        assertTrue(activity.claimMetadataLookup(activity.delivery, replacement))
        controller.pause()
        assertTrue(replacement.isCancelled)
    }

    private fun indexedIntent(index: Int) =
        Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("torrent://$hash?index=$index"), "video/*")

    @Test fun lateCompletionCannotCloseNewIndexedHandoffBeforeRecomposition() {
        val first = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("torrent://$hash?index=0"), "video/*")
        val second = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("torrent://$hash?index=2"), "video/*")
        val controller = Robolectric.buildActivity(TorrentHandoffActivity::class.java, first).create()
        val activity = controller.get()
        val old = activity.delivery
        val lateCompletion = { activity.closeHandoff(old) }

        // Leave the Activity unfocused so no metadata lookup is started.
        controller.newIntent(second)
        val current = activity.delivery
        assertNotSame(old, current)
        assertEquals(0, requireNotNull(old.request).memberIndex)
        assertEquals(2, requireNotNull(current.request).memberIndex)

        lateCompletion()
        assertFalse(activity.isFinishing)
        activity.closeHandoff(current)
        assertTrue(activity.isFinishing)
    }

    @Test fun indexedHandoffCannotOpenUnrestrictedFilePicker() {
        val controller = Robolectric.buildActivity(TorrentHandoffActivity::class.java,
            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("torrent://$hash?index=0"), "video/*")).create()
        val activity = controller.get()
        val current = activity.delivery
        assertEquals(0, requireNotNull(current.request).memberIndex)
        activity.chooseHandoffFiles(current)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(activity.isFinishing)
    }

    @Test fun staleFilePickerCannotNavigateOrCloseCurrentPlainMagnet() {
        val controller = Robolectric.buildActivity(TorrentHandoffActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse(firstMagnet))).create()
        val activity = controller.get()
        val old = activity.delivery

        controller.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse(secondMagnet)))
        val current = activity.delivery
        assertNull(requireNotNull(current.request).memberIndex)
        activity.chooseHandoffFiles(old)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(activity.isFinishing)

        activity.chooseHandoffFiles(current)
        val picker = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(TorrentActivity::class.java.name, picker.component?.className)
        assertEquals(Intent.ACTION_VIEW, picker.action)
        assertEquals(secondMagnet, picker.dataString)
        assertTrue(activity.isFinishing)
    }
}

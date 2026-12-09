package com.reivex.browser.downloads

import android.app.Application
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class BrowserCustomUserAgentTest {
    @Test fun validationAcceptsPrintableBoundedCharactersWithoutHeaderInjection() {
        assertEquals("ExampleBrowser/1.0 (test)", BrowserCustomUserAgent.validate(" ExampleBrowser/1.0 (test) "))
        assertEquals("x".repeat(512), BrowserCustomUserAgent.validate("x".repeat(512)))
        listOf(null, "", " ", "\tSomething", "browser\nsecond", "browser\r\nsecond", "x\u007f", "é",
            "x".repeat(513)).forEach { assertNull(BrowserCustomUserAgent.validate(it)) }
    }

    @Test fun namedProfilesNeverFallBackAndInvalidEditsRetainExistingValue() {
        val context: Context = RuntimeEnvironment.getApplication()
        val primary = checkNotNull(BrowserCustomUserAgent.sessionPreferences(context, "default"))
        val work = checkNotNull(BrowserCustomUserAgent.sessionPreferences(context, "0bc75a51-4229-45ac-98b2-6ff250d9e986"))
        val rest = checkNotNull(BrowserCustomUserAgent.sessionPreferences(context, "a9a3880a-4276-4c51-95a6-96ac92ad6769"))
        assertNull(BrowserCustomUserAgent.sessionPreferences(context, "invalid"))
        assertTrue(BrowserCustomUserAgent.save(primary, "Primary"))
        assertTrue(BrowserCustomUserAgent.save(work, " Work/1 "))
        assertNull(BrowserCustomUserAgent.read(rest))
        assertFalse(BrowserCustomUserAgent.save(work, "invalid\nvalue"))
        assertEquals("Work/1", BrowserCustomUserAgent.read(work))
        assertTrue(BrowserCustomUserAgent.save(work, null))
        assertNull(BrowserCustomUserAgent.read(work))
        assertEquals("Primary", BrowserCustomUserAgent.read(primary))
    }

    @Test fun browserOverrideNeverReusedForTransfersAndLateCaptureRemainsFiltered() {
        var marked = 0
        val browser = BrowserUserAgentBoundary { marked += 1 }
        val other = BrowserUserAgentBoundary()
        val desktop = "BuiltIn Desktop"
        val mobile = "BuiltIn Mobile"

        assertEquals(desktop, browser.forNavigation(desktop, null))
        assertTrue(browser.acceptsObservedHeader("user-agent"))
        assertEquals("Original", browser.forTransfer("Original", desktop))
        assertEquals("Example Custom", browser.forNavigation(desktop, "Example Custom"))
        assertEquals(desktop, browser.forTransfer("Example Custom", desktop))
        assertFalse(browser.acceptsObservedHeader("USER-AGENT"))
        assertTrue(browser.acceptsObservedHeader("Authorization"))
        assertEquals("External", other.forTransfer("External", desktop))
        assertEquals(mobile, browser.forNavigation(mobile, null))
        assertEquals("Another", browser.forNavigation(desktop, "Another"))
        assertFalse(browser.acceptsObservedHeader("User-Agent"))
        assertEquals(1, marked)
    }
}

package com.reivex.browser.ui.components

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EnumSaveableTest {
    private enum class Sample { FIRST, SECOND }

    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any) = true
    }

    @Test
    fun savesConstantNameNotObject() {
        val saver = enumNameSaver(Sample.FIRST)
        assertEquals("SECOND", with(saver) { scope.save(Sample.SECOND) })
        assertEquals(Sample.SECOND, saver.restore("SECOND"))
    }

    @Test
    fun unknownOrLegacySavedValueRestoresDefault() {
        val saver = enumNameSaver(Sample.FIRST)
        assertEquals(Sample.FIRST, saver.restore("REMOVED_CONSTANT"))
        assertEquals(Sample.FIRST, saver.restore(Sample.SECOND))
        assertEquals(Sample.FIRST, saver.restore(""))
    }

    @Test
    fun nullableSaverRoundTripsAndToleratesLegacyValues() {
        val saver = nullableEnumNameSaver<Sample>()
        assertEquals("", with(saver) { scope.save(null) })
        assertNull(saver.restore(""))
        assertNull(saver.restore("REMOVED_CONSTANT"))
        assertEquals(Sample.FIRST, saver.restore("FIRST"))
    }
}

package com.reivex.browser.settings.credentials

import java.security.SecureRandom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class PasswordGeneratorTest {
    @Test fun generatedLengthStaysWithinTheRequestedBounds() {
        val classes = setOf(PasswordCharacterClass.LOWERCASE)
        assertEquals(PasswordGenerator.MIN_LENGTH, PasswordGenerator.generate(
            PasswordGenerator.MIN_LENGTH, classes, FirstValueSecureRandom(),
        ).length)
        assertEquals(PasswordGenerator.MAX_LENGTH, PasswordGenerator.generate(
            PasswordGenerator.MAX_LENGTH, classes, FirstValueSecureRandom(),
        ).length)
    }

    @Test fun guaranteesEverySelectedCharacterClassWithoutProbabilisticAssertions() {
        val classes = PasswordCharacterClass.entries.toSet()
        val password = PasswordGenerator.generate(PasswordGenerator.MIN_LENGTH, classes, FirstValueSecureRandom())

        assertEquals(PasswordGenerator.MIN_LENGTH, password.length)
        classes.forEach { characterClass ->
            assertTrue(
                "Missing ${characterClass.name}",
                password.any { it in characterClass.characters },
            )
        }
    }

    @Test fun rejectsOutOfBoundsLengthsAndAnEmptyClassSelection() {
        val classes = setOf(PasswordCharacterClass.NUMBERS)
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGenerator.generate(PasswordGenerator.MIN_LENGTH - 1, classes, FirstValueSecureRandom())
        }
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGenerator.generate(PasswordGenerator.MAX_LENGTH + 1, classes, FirstValueSecureRandom())
        }
        assertThrows(IllegalArgumentException::class.java) {
            PasswordGenerator.generate(PasswordGenerator.MIN_LENGTH, emptySet(), FirstValueSecureRandom())
        }
    }

    @Test fun supportsOnlyTheExplicitlySelectedClasses() {
        val password = PasswordGenerator.generate(
            PasswordGenerator.MIN_LENGTH,
            setOf(PasswordCharacterClass.NUMBERS),
            FirstValueSecureRandom(),
        )

        assertTrue(password.all(Char::isDigit))
        assertFalse(password.any(Char::isLetter))
    }

    private class FirstValueSecureRandom : SecureRandom() {
        override fun nextInt(bound: Int): Int = 0
    }
}

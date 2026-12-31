package com.reivex.browser.ui.components

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver

/**
 * Saves enums by constant name instead of as a Serializable object.
 *
 * A Serializable enum in the saved-state Bundle records the (R8-obfuscated)
 * class and field names of the build that wrote it. After an update that
 * removes or renames constants, restoring that Bundle can crash the screen
 * that first reads it. A plain name string survives obfuscation, and an
 * unknown name restores to the default instead of crashing.
 */
internal inline fun <reified T : Enum<T>> enumNameSaver(default: T): Saver<MutableState<T>, Any> = Saver(
    save = { it.value.name },
    restore = { saved ->
        mutableStateOf(
            (saved as? String)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default,
        )
    },
)

internal inline fun <reified T : Enum<T>> nullableEnumNameSaver(): Saver<MutableState<T?>, Any> = Saver(
    save = { it.value?.name ?: "" },
    restore = { saved ->
        mutableStateOf(
            (saved as? String)?.let { name -> enumValues<T>().firstOrNull { it.name == name } },
        )
    },
)

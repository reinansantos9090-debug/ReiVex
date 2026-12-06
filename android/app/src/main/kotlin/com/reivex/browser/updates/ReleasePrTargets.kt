package com.reivex.browser.updates

internal const val RELEASE_PR_COMMIT_LIMIT = 5

/** Compare can report more commits than its first page; invalid or repeated IDs never cause calls. */
internal fun releasePrTargets(shas: List<String?>): List<String> = shas.asSequence()
    .filterNotNull().filter { it.length == 40 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
    .distinct().take(RELEASE_PR_COMMIT_LIMIT).toList()

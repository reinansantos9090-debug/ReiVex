package com.reivex.browser.github

private val publicClientIdForm = Regex("[A-Za-z0-9_]+(?:[.][A-Za-z0-9_]+)?")
private val obviousCredentialForm = Regex("(?i)(?:gh[pousr]_|github_pat_).*|[0-9a-f]{40}")

/** Public identifier only. Legacy GitHub Apps can have a dotted Iv1-prefixed ID. */
internal fun isGithubPublicClientId(value: String): Boolean =
    value.length in 4..128 && publicClientIdForm.matches(value) && !obviousCredentialForm.matches(value)

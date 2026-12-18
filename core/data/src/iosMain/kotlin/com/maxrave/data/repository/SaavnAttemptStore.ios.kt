package com.maxrave.data.repository

/** iOS has no Media3 resolver (the only upgrade caller), so attempts are session-scoped. */
internal actual fun createSaavnAttemptStore(): SaavnAttemptStore = InMemorySaavnAttemptStore()

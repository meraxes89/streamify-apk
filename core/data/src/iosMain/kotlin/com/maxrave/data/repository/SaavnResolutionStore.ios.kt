package com.maxrave.data.repository

/** iOS resolutions are process-scoped, like its attempt store. */
internal actual fun createSaavnResolutionStore(): SaavnResolutionStore = InMemorySaavnResolutionStore()

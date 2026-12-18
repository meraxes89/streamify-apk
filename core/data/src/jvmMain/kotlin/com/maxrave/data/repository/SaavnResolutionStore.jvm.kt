package com.maxrave.data.repository

/** Desktop resolutions are process-scoped, like its attempt store. */
internal actual fun createSaavnResolutionStore(): SaavnResolutionStore = InMemorySaavnResolutionStore()

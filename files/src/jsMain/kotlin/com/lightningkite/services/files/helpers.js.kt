package com.lightningkite.services.files

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal actual val Dispatchers.Io: CoroutineDispatcher get() = Dispatchers.Unconfined

internal actual fun createHardLink(link: kotlinx.io.files.Path, existing: kotlinx.io.files.Path): Boolean =
    throw UnsupportedOperationException("Hard links are not available in the browser.")

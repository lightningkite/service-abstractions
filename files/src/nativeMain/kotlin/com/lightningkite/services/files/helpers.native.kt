package com.lightningkite.services.files

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.io.IOException
import platform.posix.EEXIST
import platform.posix.errno
import platform.posix.strerror
import kotlinx.cinterop.toKString

internal actual val Dispatchers.Io: CoroutineDispatcher get() = Dispatchers.IO

@OptIn(ExperimentalForeignApi::class)
internal actual fun createHardLink(link: kotlinx.io.files.Path, existing: kotlinx.io.files.Path): Boolean {
    if (platform.posix.link(existing.toString(), link.toString()) == 0) return true
    val error = errno
    if (error == EEXIST) return false
    throw IOException("Could not link $link to $existing: ${strerror(error)?.toKString()}")
}

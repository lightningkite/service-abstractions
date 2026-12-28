package com.lightningkite.services.files

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal actual val Dispatchers.Io: CoroutineDispatcher get() = Dispatchers.IO

// Os.link rather than java.nio.file.Files.createLink, which needs API 26.
internal actual fun createHardLink(link: kotlinx.io.files.Path, existing: kotlinx.io.files.Path): Boolean = try {
    Os.link(existing.toString(), link.toString())
    true
} catch (e: ErrnoException) {
    if (e.errno == OsConstants.EEXIST) false else throw e
}

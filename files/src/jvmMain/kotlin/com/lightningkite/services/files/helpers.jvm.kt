package com.lightningkite.services.files

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Paths

internal actual val Dispatchers.Io: CoroutineDispatcher get() = Dispatchers.IO

internal actual fun createHardLink(link: kotlinx.io.files.Path, existing: kotlinx.io.files.Path): Boolean = try {
    Files.createLink(Paths.get(link.toString()), Paths.get(existing.toString()))
    true
} catch (e: FileAlreadyExistsException) {
    false
}

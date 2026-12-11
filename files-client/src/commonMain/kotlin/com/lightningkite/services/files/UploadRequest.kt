package com.lightningkite.services.files

import kotlinx.serialization.Serializable

/**
 * How a client uploads one file: send [method] to [url] with exactly [headers], and the file as the body.
 *
 * Issued server-side by `ExternalFileSystem.uploadRequest`. The headers may be signed into the request, so a client
 * that drops or changes one is refused.
 *
 * @param method The HTTP method name, e.g. `PUT`.
 */
@Serializable
public data class UploadRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
)

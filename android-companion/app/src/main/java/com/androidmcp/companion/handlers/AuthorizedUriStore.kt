package com.androidmcp.companion.handlers

import com.androidmcp.companion.models.DocumentInfoDto
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks Storage Access Framework URIs explicitly authorized by the user via pick_document.
 */
object AuthorizedUriStore {
    private val authorized = ConcurrentHashMap<String, DocumentInfoDto>()

    fun register(doc: DocumentInfoDto) {
        authorized[doc.uri] = doc
    }

    fun isAuthorized(uri: String): Boolean = authorized.containsKey(uri)

    fun get(uri: String): DocumentInfoDto? = authorized[uri]
}

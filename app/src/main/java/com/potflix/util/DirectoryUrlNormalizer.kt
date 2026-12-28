package com.potflix.util

import java.net.URI

/** Stable directory identity; request URLs themselves are never rewritten. */
object DirectoryUrlNormalizer {
    fun key(rawUrl: String): String {
        val url = rawUrl.trim()
        val fallback = normalizeFallback(url)
        return runCatching {
            val uri = URI(url).normalize()
            val scheme = uri.scheme?.lowercase() ?: return@runCatching fallback
            val host = uri.host?.lowercase()?.removePrefix("www.") ?: return@runCatching fallback
            val port = when {
                uri.port == -1 -> ""
                scheme == "http" && uri.port == 80 -> ""
                scheme == "https" && uri.port == 443 -> ""
                else -> ":${uri.port}"
            }
            var path = uri.rawPath.orEmpty().replace(Regex("/{2,}"), "/")
            if (path.isBlank()) path = "/"
            if (path.length > 1) path = path.trimEnd('/')
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            "$scheme://$host$port$path$query"
        }.getOrDefault(fallback)
    }

    // String-based normalizer used when URI parsing fails (e.g. unencoded spaces):
    // collapses whitespace to %20 and lowercases host so encoded/unencoded forms share a key.
    private fun normalizeFallback(url: String): String {
        val compacted = url.replace(Regex("\\s+"), " ")
        val sep = compacted.indexOf("://")
        val scheme = if (sep > 0) compacted.substring(0, sep).lowercase() else ""
        val after = if (sep > 0) compacted.substring(sep + 3) else compacted
        val hostEnd = after.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val hostRaw = if (hostEnd != -1) after.substring(0, hostEnd) else after
        val tail = if (hostEnd != -1) after.substring(hostEnd) else ""
        val portSep = hostRaw.lastIndexOf(':')
        val host = if (portSep > 0) hostRaw.substring(0, portSep) else hostRaw
        val port = if (portSep > 0) hostRaw.substring(portSep + 1) else ""
        val portNorm = when {
            port.isEmpty() -> ""
            (scheme == "http" && port == "80") || (scheme == "https" && port == "443") -> ""
            else -> ":$port"
        }
        val hostNorm = host.lowercase().removePrefix("www.")
        val tailNorm = tail.replace(Regex("\\s+"), "%20").replace(Regex("/{2,}"), "/")
        val qIdx = tailNorm.indexOf('?')
        val hIdx = tailNorm.indexOf('#')
        val splitIdx = when {
            qIdx != -1 && hIdx != -1 -> minOf(qIdx, hIdx)
            qIdx != -1 -> qIdx
            hIdx != -1 -> hIdx
            else -> -1
        }
        val pathPart = (if (splitIdx != -1) tailNorm.substring(0, splitIdx) else tailNorm).trimEnd('/')
        val pathNorm = if (pathPart.isEmpty()) "/" else pathPart
        val queryPart = if (qIdx != -1) {
            if (hIdx != -1 && hIdx > qIdx) tailNorm.substring(qIdx + 1, hIdx)
            else if (hIdx == -1) tailNorm.substring(qIdx + 1)
            else ""
        } else ""
        val queryNorm = if (queryPart.isNotEmpty()) "?$queryPart" else ""
        return "$scheme://$hostNorm$portNorm$pathNorm$queryNorm"
    }
}

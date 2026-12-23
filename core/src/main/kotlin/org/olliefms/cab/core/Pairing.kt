package org.olliefms.cab.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URLDecoder

/** What the office's pairing code says: which server to ask, and the one-time code to give it. */
data class PairingLink(val server: String, val code: String) {
    companion object {
        /** Reads a scanned `olliefms-cab://pair?server=…&code=…`. Null for any other code. */
        fun parse(text: String): PairingLink? {
            val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
            if (!uri.scheme.equals("olliefms-cab", ignoreCase = true) || uri.host != "pair") return null
            val query = uri.rawQuery.orEmpty().split("&").mapNotNull { part ->
                val at = part.indexOf('=')
                if (at < 1) return@mapNotNull null
                val value = runCatching { URLDecoder.decode(part.substring(at + 1), "UTF-8") }.getOrNull()
                value?.let { part.substring(0, at) to it }
            }.toMap()
            return typed(query["server"] ?: return null, query["code"] ?: return null)
        }

        /**
         * The same, typed by hand: the address may leave out https, and be just the company's name on olliefms.com.
         * The code's case, spaces and hyphens don't matter.
         */
        fun typed(server: String, code: String): PairingLink? {
            val address = server.trim().let { if ("://" in it) it else if (COMPANY.matches(it)) "https://$it.olliefms.com" else "https://$it" }
            val url = address.toHttpUrlOrNull() ?: return null
            // The secret comes back over this address, so it is never sent in the clear.
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            if (url.query != null || url.fragment != null) return null
            val letters = code.filterNot { it == '-' || it.isWhitespace() }.uppercase()
            if (!CODE.matches(letters)) return null
            return PairingLink(url.toString().trimEnd('/'), letters)
        }

        private val COMPANY = Regex("[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
        private val CODE = Regex("[0-9A-HJKMNP-TV-Z]{10}")
    }
}

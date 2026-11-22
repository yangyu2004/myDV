package com.github.mytv.dv.auth

/** A credential container whose diagnostic representation never exposes its contents. */
class SessionCookie private constructor(private val values: Map<String, String>, val webId: String? = null) {
    /** Browser bootstrap metadata is not a Cookie and must never enter its header. */
    fun withWebId(webId: String): SessionCookie {
        require(webId.matches(Regex("[0-9]{1,64}"))) { "Invalid browser identifier" }
        return SessionCookie(values, webId)
    }
    fun withoutValue(name: String): SessionCookie = SessionCookie(values - name, webId)
    fun retainOnly(allowedNamesLowercase: Set<String>): SessionCookie =
        SessionCookie(values.filterKeys { it.lowercase() in allowedNamesLowercase }, webId)

    val isEmpty: Boolean get() = values.isEmpty()
    fun getValue(name: String): String? = values[name]
    fun toRequestHeader(): String = values.entries.joinToString("; ") { "${it.key}=${it.value}" }
    fun withValue(name: String, value: String): SessionCookie {
        require(name.matches(COOKIE_NAME)) { "Invalid Cookie name" }
        require(';' !in value) { "Invalid Cookie value" }
        val parsed = parse((values + (name to value)).entries.joinToString("; ") { "${it.key}=${it.value}" })
        return SessionCookie(parsed.values, webId)
    }
    override fun toString(): String = "SessionCookie([REDACTED])"

    companion object {
        val EMPTY: SessionCookie = SessionCookie(emptyMap())
        private val COOKIE_NAME = Regex("[A-Za-z0-9_!#$%&'*+.^`|~-]+")
        private const val COOKIE_HEADER_PREFIX = "cookie:"

        fun parse(header: String): SessionCookie {
            require(header.length <= 65536) { "Cookie is too large" }
            val trimmed = header.trimBoundaryWhitespace()
            val normalized = if (trimmed.startsWith(COOKIE_HEADER_PREFIX, ignoreCase = true)) {
                trimmed.substring(COOKIE_HEADER_PREFIX.length).trimBoundaryWhitespace()
            } else {
                trimmed
            }
            val unwrapped = normalized.unwrapMatchingQuotesIfCookie()
            require(unwrapped.none { it.code < 32 || it.code >= 127 }) { "Invalid Cookie characters" }
            val entries = unwrapped.split(';').map(String::trim).filter(String::isNotEmpty)
            val values = linkedMapOf<String, String>()
            entries.forEach { entry ->
                val separator = entry.indexOf('=')
                if (separator <= 0) return@forEach
                val name = entry.substring(0, separator).trim()
                if (name.isEmpty()) return@forEach
                require(name.matches(COOKIE_NAME)) { "Invalid Cookie name" }
                values[name] = entry.substring(separator + 1).trim()
            }
            if (entries.isNotEmpty()) {
                require(values.isNotEmpty()) { "Malformed Cookie entry" }
            }
            return SessionCookie(values.toMap())
        }

        private fun String.unwrapMatchingQuotesIfCookie(): String {
            if (length >= 2 && ((first() == '"' && last() == '"') || (first() == '\'' && last() == '\''))) {
                val candidate = substring(1, length - 1).trimBoundaryWhitespace()
                if ('=' in candidate) return candidate
            }
            return this
        }

        private fun String.trimBoundaryWhitespace(): String =
            trim { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
    }
}

package com.homestock.data.remote

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A validated NAS address (host + port), normalised from whatever the user
 * typed in Setup / Settings.
 *
 * Accepted inputs: `192.168.1.3`, `192.168.1.3:8080`, `http://192.168.1.3:8080/`,
 * `nas.local`, `[fe80::1]:8080`… Surrounding spaces, the scheme and any path,
 * query or fragment are stripped. A port written in the host field wins over
 * the separate port field.
 */
data class NasAddress(val host: String, val port: Int) {

    /** `http://host:port` (no trailing slash), as used for photo URLs. */
    val httpBase: String get() = "http://$host:$port"

    override fun toString(): String = "$host:$port"

    companion object {
        const val DEFAULT_HOST = "192.168.1.3"
        const val DEFAULT_PORT = 8080
        val DEFAULT = NasAddress(DEFAULT_HOST, DEFAULT_PORT)

        const val INVALID_MESSAGE =
            "Adresse du NAS invalide. Exemple : 192.168.1.3 et port 8080 (1 à 65535)."

        /**
         * Parses [input] (host, optionally with scheme/port/path). [defaultPort]
         * (typically the separate "Port" field) is used when the input carries
         * no port; `null` then means "no port" → invalid. Returns `null` when
         * the host or the port is invalid. Usage: `NasAddress.parse(host, port)`.
         */
        fun parse(input: String?, defaultPort: Int? = DEFAULT_PORT): NasAddress? {
            var s = input?.trim().orEmpty()
            if (s.isEmpty()) return null

            // Strip scheme (http://, https://, ws://…).
            val schemeEnd = s.indexOf("://")
            if (schemeEnd >= 0) s = s.substring(schemeEnd + 3)
            // Strip path / query / fragment.
            val cut = s.indexOfFirst { it == '/' || it == '?' || it == '#' }
            if (cut >= 0) s = s.substring(0, cut)
            // Strip user-info if someone pasted user@host.
            s = s.substringAfterLast('@').trim()
            if (s.isEmpty()) return null

            val hostPart: String
            val portPart: String?
            when {
                s.startsWith("[") -> {
                    // Bracketed IPv6, optionally followed by :port.
                    val close = s.indexOf(']')
                    if (close < 0) return null
                    hostPart = s.substring(0, close + 1)
                    val rest = s.substring(close + 1)
                    portPart = when {
                        rest.isEmpty() -> null
                        rest.startsWith(":") -> rest.substring(1)
                        else -> return null
                    }
                }
                s.count { it == ':' } == 1 -> {
                    hostPart = s.substringBefore(':')
                    portPart = s.substringAfter(':')
                }
                s.count { it == ':' } > 1 -> {
                    // Bare IPv6 without brackets: no port possible.
                    hostPart = "[$s]"
                    portPart = null
                }
                else -> {
                    hostPart = s
                    portPart = null
                }
            }

            val host = hostPart.trim()
            if (host.isEmpty() || host == "[]" || host.any { it.isWhitespace() }) return null
            // Something that looks like an IPv4 (digits and dots only) must be
            // a real one: catches typos such as 192.168.1.300 or 192.168.13
            // that OkHttp would otherwise accept as a DNS name.
            if (host.all { it.isDigit() || it == '.' } && !isValidIpv4(host)) return null

            val port = if (portPart != null) {
                portPart.trim().toIntOrNull() ?: return null
            } else {
                defaultPort ?: return null
            }
            if (port !in 1..65535) return null

            // Final say: OkHttp must accept it, otherwise every request (and
            // the interceptor) would throw IllegalArgumentException later.
            if ("http://$host:$port/".toHttpUrlOrNull() == null) return null
            return NasAddress(host, port)
        }

        private fun isValidIpv4(s: String): Boolean {
            val parts = s.split('.')
            return parts.size == 4 && parts.all { p ->
                p.isNotEmpty() && p.length <= 3 && (p.toIntOrNull() ?: -1) in 0..255
            }
        }
    }
}

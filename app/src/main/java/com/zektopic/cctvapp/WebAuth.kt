package com.zektopic.cctvapp

/**
 * HTTP Basic authentication and request-origin checks for the on-device web server.
 *
 * Kept free of Android APIs so it can be exercised by plain JVM unit tests --
 * this is security-critical code and needs to be cheap to test.
 */
object WebAuth {

    /** Characters used for generated credentials. Excludes look-alikes (0/O, 1/l/I). */
    private const val PASSWORD_ALPHABET =
        "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

    /**
     * Decodes an `Authorization: Basic <base64>` header into a username/password pair.
     * Returns null for anything malformed rather than throwing -- callers treat null as
     * "not authenticated".
     */
    fun parseBasicHeader(header: String?): Pair<String, String>? {
        if (header == null) return null
        val trimmed = header.trim()
        if (!trimmed.regionMatches(0, "Basic ", 0, 6, ignoreCase = true)) return null

        val encoded = trimmed.substring(6).trim()
        if (encoded.isEmpty()) return null

        val decoded = decodeBase64(encoded)?.toString(Charsets.UTF_8) ?: return null

        // Only the FIRST colon separates the fields; passwords may contain colons.
        val separator = decoded.indexOf(':')
        if (separator < 0) return null
        return Pair(decoded.substring(0, separator), decoded.substring(separator + 1))
    }

    /**
     * Decodes standard Base64, returning null for anything invalid.
     *
     * Hand-rolled rather than using `java.util.Base64` (API 26, above this app's minSdk
     * of 24 -- it would crash on Android 7) or `android.util.Base64` (a non-functional
     * stub under JVM unit tests, and this is security code that must stay testable).
     */
    fun decodeBase64(input: String): ByteArray? {
        val cleaned = input.filterNot { it == '\n' || it == '\r' }
        if (cleaned.isEmpty() || cleaned.length % 4 != 0) return null

        val output = java.io.ByteArrayOutputStream(cleaned.length / 4 * 3)
        var buffer = 0
        var bitsCollected = 0

        for ((index, character) in cleaned.withIndex()) {
            if (character == '=') {
                // Padding is only legal in the final quantum.
                if (index < cleaned.length - 2) return null
                continue
            }

            val value = BASE64_ALPHABET.indexOf(character)
            if (value < 0) return null

            buffer = (buffer shl 6) or value
            bitsCollected += 6
            if (bitsCollected >= 8) {
                bitsCollected -= 8
                output.write((buffer shr bitsCollected) and 0xFF)
            }
        }

        return output.toByteArray()
    }

    private const val BASE64_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /**
     * Compares two strings in time independent of how many leading characters match,
     * so a caller cannot recover a credential byte-by-byte by timing responses.
     *
     * Length still leaks, which is unavoidable and not sensitive here.
     */
    fun constantTimeEquals(a: String, b: String): Boolean {
        val aBytes = a.toByteArray(Charsets.UTF_8)
        val bBytes = b.toByteArray(Charsets.UTF_8)
        if (aBytes.size != bBytes.size) return false
        var diff = 0
        for (i in aBytes.indices) {
            diff = diff or (aBytes[i].toInt() xor bBytes[i].toInt())
        }
        return diff == 0
    }

    /**
     * Whether a request presenting [header] may proceed.
     *
     * When [authEnabled] is false the server is open by design (the user opted out).
     * When it is true but no credentials are configured, the server stays open too --
     * refusing every request would lock the user out of their own camera with no way
     * back in. [CctvServerService] avoids that state by seeding a generated password.
     */
    fun isAuthorized(
        authEnabled: Boolean,
        expectedUsername: String,
        expectedPassword: String,
        header: String?
    ): Boolean {
        if (!authEnabled) return true
        if (expectedUsername.isEmpty() || expectedPassword.isEmpty()) return true

        val credentials = parseBasicHeader(header) ?: return false
        // Both comparisons always run -- no short-circuit, so timing does not reveal
        // whether it was the username or the password that was wrong.
        val userOk = constantTimeEquals(credentials.first, expectedUsername)
        val passOk = constantTimeEquals(credentials.second, expectedPassword)
        return userOk and passOk
    }

    /**
     * Rejects cross-site requests. A browser attaches `Origin` on any cross-origin
     * request, so a page on the public internet cannot drive this server even while
     * the victim's browser holds valid credentials (classic CSRF against a LAN device).
     *
     * A missing Origin means a non-browser client (curl, an NVR, a script) -- allowed.
     */
    fun isOriginAllowed(originHeader: String?, hostHeader: String?): Boolean {
        if (originHeader.isNullOrEmpty() || originHeader == "null") return true
        val originHost = hostFromOrigin(originHeader) ?: return false
        val requestHost = hostHeader?.substringBefore(':')?.lowercase() ?: return false
        return originHost == requestHost
    }

    /**
     * Full cross-site request check combining `Origin` and `Sec-Fetch-Site`.
     *
     * For state-changing requests (action endpoints, server endpoints, `POST`, `PUT`), this also:
     * - rejects `Origin: null` (sent by sandboxed iframes and `data:`/`file:` pages), and
     * - rejects any present `Sec-Fetch-Site` value other than `same-origin` or `none`
     *   (closing cross-site `GET` attacks via `<img>` or top-level navigation in browsers
     *   while still allowing non-browser clients like curl and NVRs, which omit it).
     */
    fun isRequestAllowed(
        originHeader: String?,
        hostHeader: String?,
        secFetchSiteHeader: String?,
        isStateChanging: Boolean
    ): Boolean {
        if (!isOriginAllowed(originHeader, hostHeader)) return false
        if (isStateChanging) {
            if (originHeader?.trim()?.equals("null", ignoreCase = true) == true) return false
            val fetchSite = secFetchSiteHeader?.trim()?.lowercase()
            if (!fetchSite.isNullOrEmpty() && fetchSite != "same-origin" && fetchSite != "none") {
                return false
            }
        }
        return true
    }

    /**
     * Checks whether a `Host` header refers to a local/IP address rather than an external
     * domain name.
     *
     * Used when dashboard authentication is disabled to block DNS-rebinding attacks, where
     * an attacker-controlled domain resolves to the phone's LAN IP so a victim's browser
     * sends same-origin requests with `Host: attacker.example:8080`.
     *
     * Allows IPv4 literals, bracketed IPv6 literals, `localhost`, and `*.local` mDNS names
     * (each with an optional valid `:port`).
     */
    fun isSafeUnauthenticatedHost(hostHeader: String?): Boolean {
        val raw = hostHeader?.trim()?.lowercase() ?: return false
        if (raw.isEmpty()) return false

        val host = extractHostWithoutPort(raw) ?: return false
        if (host == "localhost") return true
        if (isMdnsLocalHost(host)) return true
        if (isIpv4Literal(host)) return true
        if (isBracketedIpv6Literal(host)) return true
        return false
    }

    private fun extractHostWithoutPort(rawHost: String): String? {
        if (rawHost.startsWith("[")) {
            val closeBracket = rawHost.indexOf(']')
            if (closeBracket <= 1) return null
            val hostPart = rawHost.substring(0, closeBracket + 1)
            val rest = rawHost.substring(closeBracket + 1)
            if (rest.isEmpty()) return hostPart
            if (!rest.startsWith(":")) return null
            return if (isValidPort(rest.substring(1))) hostPart else null
        }
        val colon = rawHost.indexOf(':')
        if (colon < 0) return rawHost
        // Multiple colons without brackets is not a valid HTTP Host header.
        if (rawHost.indexOf(':', colon + 1) >= 0) return null
        val port = rawHost.substring(colon + 1)
        return if (isValidPort(port)) rawHost.substring(0, colon) else null
    }

    private fun isValidPort(port: String): Boolean {
        if (port.isEmpty() || port.length > 5) return false
        if (!port.all { it in '0'..'9' }) return false
        val value = port.toIntOrNull() ?: return false
        return value in 1..65535
    }

    private fun isMdnsLocalHost(host: String): Boolean {
        if (!host.endsWith(".local")) return false
        val prefix = host.removeSuffix(".local")
        if (prefix.isEmpty()) return false
        val labels = prefix.split('.')
        return labels.all { label ->
            label.isNotEmpty() &&
                label.length <= 63 &&
                !label.startsWith('-') &&
                !label.endsWith('-') &&
                label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
        }
    }

    private fun isIpv4Literal(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            if (part.isEmpty() || part.length > 3) return false
            if (!part.all { it in '0'..'9' }) return false
            if (part.length > 1 && part.startsWith('0')) return false
            val value = part.toIntOrNull() ?: return false
            value in 0..255
        }
    }

    private fun isBracketedIpv6Literal(host: String): Boolean {
        if (!host.startsWith("[") || !host.endsWith("]")) return false
        val inner = host.substring(1, host.length - 1)
        if (inner.isEmpty() || !inner.contains(':')) return false
        // Allow optional percent-encoded zone id (e.g. [fe80::1%25wlan0]).
        val addrPart = inner.substringBefore('%')
        if (addrPart.isEmpty() || !addrPart.contains(':')) return false
        return addrPart.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }
    }

    private fun hostFromOrigin(origin: String): String? {
        val withoutScheme = origin.substringAfter("://", missingDelimiterValue = "")
        if (withoutScheme.isEmpty()) return null
        return withoutScheme.substringBefore('/').substringBefore(':').lowercase()
    }

    /** Generates a credential using [java.security.SecureRandom]. */
    fun generatePassword(length: Int = 16): String {
        require(length > 0) { "length must be positive" }
        val random = java.security.SecureRandom()
        val builder = StringBuilder(length)
        repeat(length) {
            builder.append(PASSWORD_ALPHABET[random.nextInt(PASSWORD_ALPHABET.length)])
        }
        return builder.toString()
    }

    /**
     * Escapes text for interpolation into HTML. Without this, the username and password
     * -- both settable over the network -- are injected raw into the dashboard markup.
     */
    fun escapeHtml(value: String): String {
        val builder = StringBuilder(value.length)
        for (character in value) {
            when (character) {
                '&' -> builder.append("&amp;")
                '<' -> builder.append("&lt;")
                '>' -> builder.append("&gt;")
                '"' -> builder.append("&quot;")
                '\'' -> builder.append("&#39;")
                else -> builder.append(character)
            }
        }
        return builder.toString()
    }

    /**
     * Escapes text for safe interpolation into a JSON string literal, including quotes,
     * backslashes, and control characters (newlines, tabs, etc.).
     */
    fun escapeJson(value: String): String {
        val builder = StringBuilder(value.length)
        for (character in value) {
            when (character) {
                '\\' -> builder.append("\\\\")
                '"' -> builder.append("\\\"")
                '\b' -> builder.append("\\b")
                '\u000C' -> builder.append("\\f")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                '\t' -> builder.append("\\t")
                else -> {
                    if (character.code < 0x20) {
                        builder.append(String.format(java.util.Locale.ROOT, "\\u%04x", character.code))
                    } else {
                        builder.append(character)
                    }
                }
            }
        }
        return builder.toString()
    }
}

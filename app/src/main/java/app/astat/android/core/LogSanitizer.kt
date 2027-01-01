package app.astat.android.core

import app.astat.android.BuildConfig

object LogSanitizer {
    private val proxyUriRegex = Regex(
        """\b(vless|vmess|hysteria2|hysteria|hy2|aetheria|vkturn|turn|trojan|ssconf|ssr|ss|tuic|wireguard|awg|wg|anytls|socks5|socks|naive\+https|naive\+quic|warp|v2ray)://[^\s"'<>)]+""",
        RegexOption.IGNORE_CASE,
    )
    private val vkCallUriRegex = Regex(
        """\bhttps?://(?:www\.|m\.)?vk\.(?:com|ru)/call/join/[^\s"'<>&#)]+""",
        RegexOption.IGNORE_CASE,
    )
    private val brokerUrlKvRegex = Regex(
        """(?i)\b(broker(?:[-_]url)?)=https?%3A%2F%2F[^\s&,;"')]+|\b(broker(?:[-_]url)?)=https?://[^\s&,;"')]+""",
    )
    private val httpCredsUriRegex = Regex(
        """\b(https?)://[^\s"'<>/@]+@[^\s"'<>)]+""",
        RegexOption.IGNORE_CASE,
    )
    private val httpPathUriRegex = Regex(
        """\b(https?)://([^\s"'<>/?#]+)/[^\s"'<>)]+""",
        RegexOption.IGNORE_CASE,
    )
    private val uuidRegex = Regex(
        """\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""",
    )
    private val compactUuidRegex = Regex(
        """(?<![0-9a-fA-F])[0-9a-fA-F]{32}(?![0-9a-fA-F])""",
    )
    private val secretKeys =
        "obfs-password|obfs_password|obfs-pass|private-key|private_key|privatekey|public-key|public_key|publickey|" +
            "pre-shared-key|pre_shared_key|presharedkey|short-id|short_id|auth-str|auth_str|" +
            "password|passwd|pass|pwd|username|authorization|proxy-authorization|set-cookie|cookie|" +
            "secret|token|access_token|access-token|refresh_token|refresh-token|client_secret|client-secret|" +
            "x-api-key|api_key|api-key|apikey|x-auth-token|sessionid|session|" +
            "x-hwid|hwid|pbk|psk|sid|uuid|auth|vk-link|vk_link|wg_pub|wg-key|wg_priv|wg-priv|" +
            "pinsha256|broker_key|broker-key|broker_token|broker-token|lanproxypassword"

    // Query/assignment form: key="quoted value" or key=value
    private val kvEqRegex = Regex(
        """(?i)\b($secretKeys)=("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^&\s,;}"']+)""",
    )

    // JSON quoted form supporting escaped quotes: "key": "val\"ue"
    private val jsonKvRegex = Regex(
        """(?i)"($secretKeys)"\s*:\s*"((?:\\.|[^"\\])*)"""",
    )

    // Escaped JSON inside log string: \"key\":\"value\"
    private val escapedJsonKvRegex = Regex(
        """(?i)\\"($secretKeys)\\"\s*:\s*\\"((?:\\\\.|[^"\\])*)\\"""",
    )

    // JSON non-string primitive values: "pin": 12345
    private val jsonNonStrKvRegex = Regex(
        """(?i)"($secretKeys)"\s*:\s*(?!\[REDACTED\])(-?\d+(?:\.\d+)?|\[[^\]]*\])""",
    )

    // YAML / HTTP header form: key: value (avoids double-redacting already-redacted values)
    private val colonKvRegex = Regex(
        """(?im)(^|[\s,{])($secretKeys)\s*:\s*(?!\[REDACTED\])("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\s,}\]\r\n]+)""",
    )

    private val authSchemeRegex = Regex(
        """\b(Bearer|Basic)\s+[^\s,;}"']+""",
        RegexOption.IGNORE_CASE,
    )
    private val ipv4Regex = Regex("""\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b""")
    // Matches full 8-group IPv6 or compressed IPv6 containing '::'
    private val ipv6Regex = Regex(
        """(?<![0-9a-fA-F:])((?:[0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}|(?:[0-9a-fA-F]{1,4}:){1,7}:(?:[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{1,4}){0,6})?|::(?:[0-9a-fA-F]{1,4}:){0,6}[0-9a-fA-F]{1,4})(?![0-9a-fA-F:])""",
    )

    private val authHeaderValueRegex = Regex(
        """(?im)(^|[\s,{])(authorization|proxy-authorization|set-cookie|cookie)\s*:\s*(?!\[REDACTED\])[^\r\n,;}]+""",
    )

    fun redact(input: String, maskPublicIps: Boolean = !BuildConfig.DEBUG): String {
        var out = proxyUriRegex.replace(input) { m -> "${m.groupValues[1]}://[REDACTED]" }
        out = vkCallUriRegex.replace(out, "https://vk.com/call/join/[REDACTED]")
        out = brokerUrlKvRegex.replace(out) { m ->
            val key = m.groupValues[1].ifEmpty { m.groupValues[2] }
            "$key=[REDACTED]"
        }
        out = httpCredsUriRegex.replace(out) { m -> "${m.groupValues[1]}://[REDACTED]" }
        out = httpPathUriRegex.replace(out) { m -> "${m.groupValues[1]}://${m.groupValues[2]}/[REDACTED]" }
        out = uuidRegex.replace(out, "[UUID]")
        out = compactUuidRegex.replace(out, "[UUID]")
        out = escapedJsonKvRegex.replace(out) { m -> "\\\"${m.groupValues[1]}\\\":\\\"[REDACTED]\\\"" }
        out = jsonKvRegex.replace(out) { m -> "\"${m.groupValues[1]}\":\"[REDACTED]\"" }
        out = jsonNonStrKvRegex.replace(out) { m -> "\"${m.groupValues[1]}\":\"[REDACTED]\"" }
        out = authHeaderValueRegex.replace(out) { m -> "${m.groupValues[1]}${m.groupValues[2]}: [REDACTED]" }
        out = authSchemeRegex.replace(out) { m -> "${m.groupValues[1]} [REDACTED]" }
        out = kvEqRegex.replace(out) { m -> "${m.groupValues[1]}=[REDACTED]" }
        out = colonKvRegex.replace(out) { m -> "${m.groupValues[1]}${m.groupValues[2]}: [REDACTED]" }
        if (maskPublicIps) {
            out = ipv4Regex.replace(out) { m ->
                val a = m.groupValues[1].toIntOrNull() ?: 999
                val b = m.groupValues[2].toIntOrNull() ?: 999
                val c = m.groupValues[3].toIntOrNull() ?: 999
                val d = m.groupValues[4].toIntOrNull() ?: 999
                if (a > 255 || b > 255 || c > 255 || d > 255) {
                    m.value
                } else if (isPrivateOrReservedV4(a, b)) {
                    m.value
                } else {
                    "[IPv4]"
                }
            }
            out = ipv6Regex.replace(out) { m ->
                val addr = m.value
                if (shouldPreserveIpv6(addr)) addr else "[IPv6]"
            }
        }
        return out
    }

    private fun isPrivateOrReservedV4(a: Int, b: Int): Boolean {
        return a == 0 ||
            a == 10 ||
            a == 127 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 198 && (b == 18 || b == 19)) ||
            (a == 169 && b == 254)
    }

    private fun shouldPreserveIpv6(raw: String): Boolean {
        val candidate = raw.substringBefore('%').trim()
        if (candidate == "::" || candidate == "::1" || candidate == "0:0:0:0:0:0:0:1") return true
        // Parse strictly so short public addresses like fce::1 (0fce::1) are NOT misclassified as ULA fc00::/7.
        val bytes = parseIpv6Bytes(candidate) ?: return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val isUnspecified = bytes.all { it.toInt() == 0 }
        val isLoopback = (0 until 15).all { bytes[it].toInt() == 0 } && bytes[15].toInt() == 1
        val isLinkLocal = b0 == 0xFE && (b1 and 0xC0) == 0x80
        val isUla = (b0 and 0xFE) == 0xFC
        return isUnspecified || isLoopback || isLinkLocal || isUla
    }

    private fun parseIpv6Bytes(raw: String): ByteArray? {
        if (!raw.contains(':')) return null
        val halves = raw.split("::", limit = 3)
        if (halves.size > 2) return null
        fun parseGroups(part: String): List<Int>? {
            if (part.isEmpty()) return emptyList()
            val tokens = part.split(':')
            val out = ArrayList<Int>(tokens.size)
            for (tok in tokens) {
                if (tok.isEmpty() || tok.length > 4) return null
                val v = tok.toIntOrNull(16) ?: return null
                if (v !in 0..0xFFFF) return null
                out.add(v)
            }
            return out
        }
        val left = parseGroups(halves[0]) ?: return null
        val groups = if (halves.size == 1) {
            if (left.size != 8) return null
            left.toIntArray()
        } else {
            val right = parseGroups(halves[1]) ?: return null
            val missing = 8 - left.size - right.size
            if (missing < 0) return null
            IntArray(8).also { arr ->
                left.forEachIndexed { idx, v -> arr[idx] = v }
                right.forEachIndexed { idx, v -> arr[left.size + missing + idx] = v }
            }
        }
        val out = ByteArray(16)
        for (i in 0 until 8) {
            out[i * 2] = ((groups[i] ushr 8) and 0xFF).toByte()
            out[i * 2 + 1] = (groups[i] and 0xFF).toByte()
        }
        return out
    }
}

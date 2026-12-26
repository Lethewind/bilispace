package dev.lethewind.bilispace.diagnostics

/**
 * Removes credentials and addresses from free text. Every string the recorder keeps passes through here.
 * Over-redaction is fine, a leaked credential is not. Applying it twice changes nothing.
 */
internal object DiagnosticsSanitizer {
    const val MASK = "***"

    private const val KEYS = "SESSDATA|bili[-_]jct|DedeUserID__ckMd5|DedeUserID|access[-_]?key|access[-_]?token|" +
        "refresh[-_]?token|api[-_]?key|ac[-_]time[-_]value|bili[-_]ticket|(?:x[-_])?bili[-_]csrf(?:[-_]?token)?|" +
        "csrf[-_]?token|csrf|buvid[-_]?\\w*|qrcode[-_]?key|upsig|w_rid|(?<![A-Za-z0-9])sid"
    private const val SEPARATOR = "[\\\\\"']*\\s*(?:=|:|%3D|%253D|%3A)\\s*[\\\\\"']*"
    private const val VALUE = "[^\\s;&\"'\\\\<>}\\]]+"
    private const val COMMA = "(?:,|%2C|%252C)"
    private const val OCTET = "(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)"
    private const val HEX = "[0-9a-f]{1,4}"

    private val rules = listOf(
        // A header owns the rest of its line: cookies hold several pairs and schemes contain spaces.
        "((?:cookie(?:s|header)?|authorization)$SEPARATOR)[^\\r\\n]+" to "$1$MASK",
        "(bearer\\s+)[\\w.~+/=-]+" to "$1$MASK",
        "(https?://)[^\\s/?#@\"']+@" to "$1$MASK@",
        // CDN and API queries carry signatures, account ids and tokens under many names.
        "(https?://[^\\s?#\"'<>]+)[?#][^\\s\"'<>]*" to "$1?$MASK",
        // Cookie(name=SESSDATA, value=...) and {"name":"SESSDATA","value":"..."}
        "((?:$KEYS)[\\\\\"']*\\s*,\\s*[\\\\\"']*value$SEPARATOR)$VALUE" to "$1$MASK",
        "((?:$KEYS)$SEPARATOR)$VALUE" to "$1$MASK",
        // Credentials that lost their name: SESSDATA, JWT, and the hex of bili_jct or access_key.
        "[0-9a-f]{6,}$COMMA\\d{9,}$COMMA[^\\s;&\"']+" to MASK,
        "eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]*" to MASK,
        "(?<![0-9a-z])[0-9a-f]{32,}(?![0-9a-z])" to MASK,
        "(?<!\\d)(?<!\\d\\.)(?:$OCTET\\.){3}$OCTET(?!\\d|\\.\\d)" to MASK,
        ("(?<![\\w:])(?:(?:$HEX:){7}$HEX|(?:$HEX:){1,7}:(?:$HEX(?::$HEX){0,6})?|::$HEX(?::$HEX){0,6})" +
            "(?:%\\w+)?(?![\\w:])") to MASK,
    ).map { (pattern, replacement) -> Regex(pattern, RegexOption.IGNORE_CASE) to replacement }

    fun clean(text: String?, limit: Int = 300): String {
        if (text.isNullOrEmpty() || limit <= 0) return ""
        // Sanitize before truncating so shrinking an earlier URL or header can never slide a pre-cut
        // prefix of a bare hex token, JWT, SESSDATA or IP address into the bounded output.
        return rules.fold(text) { current, (regex, replacement) -> regex.replace(current, replacement) }.take(limit)
    }
}

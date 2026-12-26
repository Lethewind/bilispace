package dev.lethewind.bilispace.diagnostics

/** Decides by the kernel-verified UID. A package name claimed by the caller is never trusted. */
internal class DiagnosticsCallerPolicy(
    private val ownUid: Int,
    private val packagesOf: (Int) -> List<String>,
    private val sameSignature: (String) -> Boolean,
    picoCuCertSha256Allowlist: Set<String> = emptySet(),
    private val signingCertSha256Of: (String) -> Set<String> = { emptySet() },
) {
    private val normalizedPicoCuCerts: Set<String> = picoCuCertSha256Allowlist
        .map(::normalizeSha256)
        .filterTo(mutableSetOf()) { it.isNotEmpty() }

    val hasPicoCuCertAllowlist: Boolean
        get() = normalizedPicoCuCerts.isNotEmpty()

    fun enforce(uid: Int) {
        if (uid == ownUid || uid == SHELL_UID) return
        if (packagesOf(uid).any { sameSignature(it) || isAllowedPicoCu(it) }) return
        throw SecurityException("BiliSpace diagnostics: caller uid $uid is not allowed")
    }

    private fun isAllowedPicoCu(packageName: String): Boolean {
        if (packageName != PICOCU_PACKAGE) return false
        if (normalizedPicoCuCerts.isEmpty()) {
            // Debug-only compatibility: when no PicoCU certificate SHA-256 allowlist is configured,
            // local dev.lethewind.picocu builds are allowed by package name. Configure a non-empty
            // picoCuCertSha256Allowlist to enforce strict signing-certificate pinning.
            return true
        }
        return signingCertSha256Of(packageName).any { normalizeSha256(it) in normalizedPicoCuCerts }
    }

    companion object {
        const val SHELL_UID = 2000
        const val PICOCU_PACKAGE = "dev.lethewind.picocu"

        internal fun normalizeSha256(fingerprint: String): String =
            fingerprint.filterNot { it == ':' || it.isWhitespace() }.lowercase()
    }
}

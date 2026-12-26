package dev.lethewind.bilispace.diagnostics

import android.content.ContentResolver
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import dev.lethewind.bilispace.state.diagnostic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DebugDiagnosticsProviderTest {
    private val app = RuntimeEnvironment.getApplication()
    private val authority = "${app.packageName}.diagnostics"
    private val resolver: ContentResolver = app.contentResolver
    private fun uri(path: String) = Uri.parse("content://$authority/$path")
    private fun rows(path: String): List<String> = checkNotNull(resolver.query(uri(path), null, null, null, null)).use {
        buildList { while (it.moveToNext()) add(it.getString(it.getColumnIndexOrThrow("json"))) }
    }

    @After fun restoreCaller() = ShadowBinder.reset()

    @Test fun manifestProviderRecordsAndServesEveryPath() {
        rows("summary") // Android creates providers at startup. Robolectric waits for the first access.
        diagnostic("provider probe")
        assertTrue(rows("events").any { "provider probe" in it })
        assertTrue(rows("summary").single().contains("\"package\":\"${app.packageName}\""))
        assertTrue(rows("last_crash").isEmpty())
        val provider = checkNotNull(resolver.acquireContentProviderClient(authority)).use {
            it.localContentProvider as DebugDiagnosticsProvider
        }
        provider.recorder.recordCrash(Thread.currentThread(), Error("boom"))
        assertTrue(app.cacheDir.resolve("debug_last_crash.json").isFile)
        assertTrue(rows("last_crash").single().contains("boom"))
        assertTrue(resolver.call(uri(""), "events", null, null)?.getString("json").orEmpty().startsWith("["))
        assertEquals("{\"ok\":true}", resolver.call(uri(""), "reset", null, null)?.getString("json"))
        assertTrue(rows("events").isEmpty() && rows("last_crash").isEmpty())
        assertThrows(IllegalArgumentException::class.java) { rows("reset") }
        assertThrows(UnsupportedOperationException::class.java) { resolver.delete(uri("events"), null, null) }
    }

    @Test fun strangersAreRejectedOnEveryEntryPoint() {
        shadowOf(app.packageManager).setPackagesForUid(STRANGER, "com.example.reader")
        ShadowBinder.setCallingUid(STRANGER)
        for (path in listOf("summary", "events", "last_crash", "nonsense")) {
            assertThrows(SecurityException::class.java) { rows(path) }
        }
        for (method in listOf("summary", "events", "last_crash", "reset", "nonsense")) {
            assertThrows(SecurityException::class.java) { resolver.call(uri(""), method, null, null) }
        }
        assertThrows(SecurityException::class.java) { resolver.delete(uri("events"), null, null) }
    }

    @Test fun picoCuAndShellAreAllowed() {
        shadowOf(app.packageManager).setPackagesForUid(PICOCU, "dev.lethewind.picocu")
        for (uid in listOf(PICOCU, 2000)) {
            ShadowBinder.setCallingUid(uid)
            assertEquals(1, rows("summary").size)
        }
        // Holding any other package name of the same developer is not enough.
        shadowOf(app.packageManager).setPackagesForUid(STRANGER, "dev.lethewind.picocu.fake")
        ShadowBinder.setCallingUid(STRANGER)
        assertThrows(SecurityException::class.java) { rows("summary") }
    }

    @Test fun policyUsesExactPackageUidAndSignature() {
        val packages = mapOf(
            10_001 to listOf("dev.lethewind.picocu"),
            10_002 to listOf("dev.lethewind.picocu.fake"),
            10_003 to listOf("com.example.signed"),
        )
        val policy = DiagnosticsCallerPolicy(10_000, { packages[it].orEmpty() }, { it == "com.example.signed" })
        assertFalse(policy.hasPicoCuCertAllowlist)
        for (uid in listOf(10_000, 2000, 10_001, 10_003)) policy.enforce(uid)
        for (uid in listOf(0, 1000, 2001, 10_002, 10_004)) {
            assertThrows("uid $uid", SecurityException::class.java) { policy.enforce(uid) }
        }
    }

    @Test fun policyEnforcesPicoCuCertFingerprintAllowlistWhenConfigured() {
        val trustedCert = "aa:bb:cc:dd:ee:ff:00:11:22:33:44:55:66:77:88:99:aa:bb:cc:dd:ee:ff:00:11:22:33:44:55:66:77:88:99"
        val trustedHex = DiagnosticsCallerPolicy.normalizeSha256(trustedCert)
        val wrongHex = "ff".repeat(32)
        val packages = mapOf(
            10_001 to listOf("dev.lethewind.picocu"),
            10_002 to listOf("com.example.other"),
            10_003 to listOf("com.example.signed"),
        )

        val matchingPolicy = DiagnosticsCallerPolicy(
            ownUid = 10_000,
            packagesOf = { packages[it].orEmpty() },
            sameSignature = { it == "com.example.signed" },
            picoCuCertSha256Allowlist = setOf(trustedCert.uppercase()),
            signingCertSha256Of = { pkg ->
                when (pkg) {
                    "dev.lethewind.picocu", "com.example.other" -> setOf(trustedHex)
                    else -> emptySet()
                }
            },
        )
        assertTrue(matchingPolicy.hasPicoCuCertAllowlist)
        // Own UID, shell, same-signature app, and cert-pinned PicoCU are allowed.
        for (uid in listOf(10_000, 2000, 10_001, 10_003)) matchingPolicy.enforce(uid)
        // Matching cert on another package name is still rejected.
        assertThrows(SecurityException::class.java) { matchingPolicy.enforce(10_002) }

        val mismatchedPolicy = DiagnosticsCallerPolicy(
            ownUid = 10_000,
            packagesOf = { packages[it].orEmpty() },
            sameSignature = { it == "com.example.signed" },
            picoCuCertSha256Allowlist = setOf(trustedCert),
            signingCertSha256Of = { setOf(wrongHex) },
        )
        assertThrows(SecurityException::class.java) { mismatchedPolicy.enforce(10_001) }
        // Own UID, shell, and same-signature caller remain allowed even when PicoCU cert mismatches.
        for (uid in listOf(10_000, 2000, 10_003)) mismatchedPolicy.enforce(uid)

        val missingCertPolicy = DiagnosticsCallerPolicy(
            ownUid = 10_000,
            packagesOf = { packages[it].orEmpty() },
            sameSignature = { false },
            picoCuCertSha256Allowlist = setOf(trustedCert),
            signingCertSha256Of = { emptySet() },
        )
        assertThrows(SecurityException::class.java) { missingCertPolicy.enforce(10_001) }

        // Helper computes lowercase SHA-256 hex and returns empty for uninstalled packages.
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            DebugDiagnosticsProvider.sha256Hex(ByteArray(0)),
        )
        assertTrue(DebugDiagnosticsProvider.signingCertSha256Of(app.packageManager, "no.such.package").isEmpty())
    }

    @Test fun debugProviderAddsNoPermission() {
        val pm = app.packageManager
        val info = checkNotNull(pm.resolveContentProvider(authority, 0))
        assertTrue(info.exported)
        assertEquals(Process.myUid(), info.applicationInfo.uid)
        val requested = pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertFalse(requested.any { "picocu" in it || "QUERY_ALL" in it })
    }

    private companion object {
        const val STRANGER = 10_501
        const val PICOCU = 10_502
    }
}

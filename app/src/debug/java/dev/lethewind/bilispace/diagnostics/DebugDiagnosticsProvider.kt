package dev.lethewind.bilispace.diagnostics

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.util.Log
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.state.DiagnosticsHook
import java.io.File
import java.lang.ref.WeakReference
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray

/**
 * Debug-only entry point. Android creates providers before Application.onCreate, so installing the
 * recorder here covers startup without touching either Application class.
 *
 * query: /summary, /events and /last_crash return a "json" column. call: the same names plus reset.
 */
class DebugDiagnosticsProvider : ContentProvider() {
    internal lateinit var recorder: DiagnosticsRecorder
        private set
    private lateinit var policy: DiagnosticsCallerPolicy

    override fun onCreate(): Boolean {
        val context = checkNotNull(context)
        val packages = context.packageManager
        policy = DiagnosticsCallerPolicy(
            ownUid = Process.myUid(),
            packagesOf = { packages.getPackagesForUid(it).orEmpty().toList() },
            sameSignature = { packages.checkSignatures(context.packageName, it) == PackageManager.SIGNATURE_MATCH },
            picoCuCertSha256Allowlist = PICOCU_CERT_SHA256_ALLOWLIST,
            signingCertSha256Of = { signingCertSha256Of(packages, it) },
        )
        if (!policy.hasPicoCuCertAllowlist) {
            // Local debug builds leave the fingerprint list empty so any local PicoCU build works;
            // populate PICOCU_CERT_SHA256_ALLOWLIST to enforce strict certificate pinning.
            Log.d(TAG, "PicoCU signing SHA-256 allowlist is empty; allowing ${DiagnosticsCallerPolicy.PICOCU_PACKAGE} in debug mode.")
        }
        val windows = WindowTracker()
        (context.applicationContext as? Application)?.registerActivityLifecycleCallbacks(windows)
        recorder = DiagnosticsRecorder(
            crashes = CrashStore(File(context.cacheDir, CrashStore.FILE_NAME)),
            app = mapOf(
                "package" to BuildConfig.APPLICATION_ID,
                "variant" to BuildConfig.FLAVOR,
                "version" to BuildConfig.VERSION_NAME,
                "version_code" to BuildConfig.VERSION_CODE.toString(),
            ),
            window = windows::summary,
        )
        DiagnosticsHook.sink = recorder
        DiagnosticsCrashHandler.install(recorder)
        return true
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor {
        enforceCaller()
        val rows = when (val path = uri.pathSegments.singleOrNull()) {
            SUMMARY -> listOf(recorder.summary())
            EVENTS -> recorder.events()
            LAST_CRASH -> listOfNotNull(recorder.lastCrash())
            else -> throw IllegalArgumentException("Unknown diagnostics path: $path")
        }
        return MatrixCursor(arrayOf(JSON), rows.size).apply { rows.forEach { addRow(arrayOf(it.toString())) } }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        enforceCaller()
        val json = when (method) {
            SUMMARY -> recorder.summary().toString()
            EVENTS -> JsonArray(recorder.events()).toString()
            LAST_CRASH -> recorder.lastCrash()?.toString()
            RESET -> {
                recorder.reset()
                """{"ok":true}"""
            }
            else -> throw IllegalArgumentException("Unknown diagnostics method: $method")
        }
        return Bundle().apply { putString(JSON, json) }
    }

    private fun enforceCaller() = policy.enforce(Binder.getCallingUid())

    private fun readOnly(): Nothing {
        enforceCaller()
        throw UnsupportedOperationException("BiliSpace diagnostics is read-only")
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = readOnly()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = readOnly()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        readOnly()

    internal companion object {
        private const val TAG = "BiliSpaceDiagnostics"
        private const val HEX_CHARS = "0123456789abcdef"
        // Empty in local debug builds for convenience; add SHA-256 cert fingerprints to enforce pinning.
        val PICOCU_CERT_SHA256_ALLOWLIST: Set<String> = emptySet()

        const val SUMMARY = "summary"
        const val EVENTS = "events"
        const val LAST_CRASH = "last_crash"
        const val RESET = "reset"
        const val JSON = "json"

        internal fun signingCertSha256Of(packages: PackageManager, packageName: String): Set<String> = runCatching {
            val info = packages.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                ?: return emptySet()
            val signers = info.apkContentsSigners?.takeIf { it.isNotEmpty() }
                ?: info.signingCertificateHistory?.takeLast(1)?.toTypedArray()
                ?: emptyArray()
            signers.map { sha256Hex(it.toByteArray()) }.toSet()
        }.getOrDefault(emptySet())

        internal fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val hex = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val value = digest[i].toInt() and 0xFF
                hex[i * 2] = HEX_CHARS[value ushr 4]
                hex[i * 2 + 1] = HEX_CHARS[value and 0x0F]
            }
            return String(hex)
        }
    }
}

/** Reads the size on demand, since free-form resizing does not always produce a lifecycle event. */
private class WindowTracker : Application.ActivityLifecycleCallbacks {
    @Volatile private var current = WeakReference<Activity>(null)
    @Volatile private var last: WindowSummary? = null

    fun summary(): WindowSummary? {
        current.get()?.let { activity ->
            runCatching {
                val bounds = activity.windowManager.currentWindowMetrics.bounds
                val density = activity.resources.displayMetrics.density
                last = WindowSummary(activity.javaClass.simpleName, bounds.width(), bounds.height(), density)
            }
        }
        return last
    }

    override fun onActivityResumed(activity: Activity) {
        current = WeakReference(activity)
        summary()
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (current.get() === activity) current = WeakReference(null)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}

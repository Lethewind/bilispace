package dev.lethewind.bilispace.diagnostics

import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Keeps the latest crash across a restart. A torn or damaged file reads as no crash. */
internal class CrashStore(private val file: File) {
    @Synchronized
    fun write(crash: JsonObject) {
        val partial = File(file.path + ".tmp")
        file.parentFile?.mkdirs()
        FileOutputStream(partial).use {
            it.write(crash.toString().toByteArray())
            it.fd.sync() // The process is about to die.
        }
        check(partial.renameTo(file)) { "crash rename failed" }
    }

    @Synchronized
    fun read(): JsonObject? = runCatching {
        if (file.length() !in 1..MAX_BYTES) null else Json.parseToJsonElement(file.readText()) as? JsonObject
    }.getOrNull()

    @Synchronized
    fun clear() {
        file.delete()
    }

    companion object {
        const val FILE_NAME = "debug_last_crash.json"
        private const val MAX_BYTES = 512L * 1024
    }
}

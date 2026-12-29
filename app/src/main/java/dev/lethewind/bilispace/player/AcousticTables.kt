package dev.lethewind.bilispace.player

import android.content.Context
import dev.lethewind.bilispace.state.diagnostic
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.function.BooleanSupplier

// libpico embeds the same coefficients. Its JNI create call has no path argument.
internal object AcousticTables {
    private const val NAME = "tables.bin"
    private const val SHA256 = "a66d86ff93bdd67a6f28399376390f55622e87d46d5c7868e1d204ef4789d980"

    fun prepare(context: Context): BooleanSupplier {
        val file = CompletableFuture.supplyAsync {
            try {
                install(context.noBackupFilesDir) { context.assets.open(NAME) }.also {
                    diagnostic("acoustics event=tables ready=true bytes=${it.length()}")
                }
            } catch (e: Exception) {
                diagnostic("acoustics event=tables ready=false", e)
                null
            }
        }
        return BooleanSupplier { file.join()?.canRead() == true }
    }

    @Synchronized
    internal fun install(directory: File, asset: () -> InputStream): File {
        val target = File(directory, NAME)
        if (target.isFile && target.canRead() && valid(target)) return target
        val temporary = File.createTempFile("tables-", ".tmp", directory)
        try {
            asset().use { input ->
                temporary.outputStream().use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            check(valid(temporary)) { "Acoustic table checksum mismatch" }
            Files.move(temporary.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            return target
        } finally {
            temporary.delete()
        }
    }

    private fun valid(file: File): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (input.read(buffer) != -1) { /* stream the entire file */ }
        }
        return digest.digest().toHexString() == SHA256
    }
}

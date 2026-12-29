package dev.lethewind.bilispace.player

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

class AcousticTablesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun installsOnceAndRecoversFromSameLengthCorruptionAndInterruptedCopy() {
        val directory = temporary.newFolder()
        val asset = File("src/main/assets/tables.bin")
        val target = AcousticTables.install(directory, asset::inputStream)
        assertTrue(target.canRead())
        assertEquals(target, AcousticTables.install(directory) { error("valid cache must be reused") })
        RandomAccessFile(target, "rw").use { file ->
            file.seek(file.length() - 1)
            val last = file.read()
            file.seek(file.length() - 1)
            file.write(last xor 1)
        }
        assertThrows(IOException::class.java) {
            AcousticTables.install(directory) { throw IOException("interrupted") }
        }
        assertThrows(IllegalStateException::class.java) {
            AcousticTables.install(directory) { byteArrayOf(1, 2, 3).inputStream() }
        }
        assertEquals(asset.length(), target.length())
        assertEquals(listOf(target), directory.listFiles()!!.toList())
        assertArrayEquals(asset.readBytes(), AcousticTables.install(directory, asset::inputStream).readBytes())
    }
}

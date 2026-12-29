package dev.terncode.feature.files

import java.io.File
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ZipsTest {
    @TempDir
    lateinit var folder: File

    @Test
    fun `an encrypted entry opens with its password and leaves nothing with another`() {
        val words = "secret words ".repeat(500)
        for (method in listOf(EncryptionMethod.AES, EncryptionMethod.ZIP_STANDARD)) {
            val zip = File(folder, "$method.zip")
            ZipFile(zip, "right".toCharArray()).use { z ->
                z.addStream(words.byteInputStream(), ZipParameters().apply { fileNameInZip = "../up/notes.txt"; isEncryptFiles = true; encryptionMethod = method })
                z.addStream("open".byteInputStream(), ZipParameters().apply { fileNameInZip = "plain.txt" })
            }
            assertEquals(listOf("../up/notes.txt" to true, "plain.txt" to false), entriesOf(zip, all = false).first.map { it.name to it.locked })
            val out = File(folder, "out-$method")
            assertSame(TakenOut.Wrong, takeOut(zip, "../up/notes.txt", out))
            // Enough of them that the old encryption's one-byte check lets some past.
            for (i in 0 until if (method == EncryptionMethod.AES) 2 else 600) assertSame(TakenOut.Wrong, takeOut(zip, "../up/notes.txt", out, "wrong$i".toCharArray()))
            assertEquals(0, out.listFiles().orEmpty().size)
            val there = (takeOut(zip, "../up/notes.txt", out, "right".toCharArray()) as TakenOut.There).file
            assertEquals(words, there.readText())
            assertEquals(out, there.parentFile.parentFile)
            assertEquals("open", (takeOut(zip, "plain.txt", out) as TakenOut.There).file.readText())
        }
    }
}

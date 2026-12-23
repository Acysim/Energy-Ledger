package com.energy.ledger.data

import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateBackupStoreTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun timestampedArchiveRejectsCollisionAndRemovesIncompleteWrite() {
        val file = File(directory.root, "test.json")
        assertThrows(IOException::class.java) {
            writePublicArchive(file) { it.write(42); throw IOException("disk full") }
        }
        assertFalse(file.exists())
        writePublicArchive(file) { it.write("first".toByteArray()) }
        assertThrows(IOException::class.java) { writePublicArchive(file) { fail() } }
        assertEquals("first", file.readText())
    }

    @Test fun sharedLatestIsUpdatedOnlyWhileItStillMatchesThisInstallation() {
        val file = directory.newFile("snapshot.json")
        file.writeText("one")
        val first = requireNotNull(refreshPublicLatest(file, null))
        val latest = File(directory.root, LATEST)
        assertEquals("one", latest.readText())
        file.writeText("two")
        assertNull(refreshPublicLatest(file, null))
        assertEquals("one", latest.readText())
        val second = requireNotNull(refreshPublicLatest(file, first))
        assertEquals("two", latest.readText())
        latest.writeText("user data")
        assertNull(refreshPublicLatest(file, second))
        assertEquals("user data", latest.readText())
    }
}

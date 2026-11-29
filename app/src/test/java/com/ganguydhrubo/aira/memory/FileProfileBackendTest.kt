package com.ganguydhrubo.aira.memory

import com.ganguydhrubo.aira.core.learn.memory.ProfileEntry
import com.ganguydhrubo.aira.core.learn.memory.ProfileStatus
import com.ganguydhrubo.aira.settings.KeyCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileProfileBackendTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun encryptedRoundTripKeepsSupersededHistory() {
        val cipher = object : KeyCipher {
            override fun encrypt(plain: ByteArray) = plain.reversedArray()
            override fun decrypt(data: ByteArray) = data.reversedArray()
        }
        val file = File(tmp.root, "memory/profile.bin")
        val store = FileProfileBackend(file, cipher)
        val rows = listOf(ProfileEntry("1", "User likes quiet hotels.", 1, ProfileStatus.superseded, 2),
            ProfileEntry("2", "User likes hotels with easy transport.", 2, ProfileStatus.active))
        store.write(rows)
        assertFalse(file.readText().contains("User likes"))
        assertEquals(rows, FileProfileBackend(file, cipher).read())
    }
}

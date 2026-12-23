package io.github.kanhaiyamisra.jarvis.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiskKvCacheManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun wipesOlderVersionDirsAndEnforcesLruCap() {
        val root = tempFolder.newFolder("kv_cache")
        val staleKv = File(root, "kv_vb12000").apply { mkdirs() }
        File(staleKv, "old.bin").writeBytes(ByteArray(1000))
        val staleSlots = File(root, "slots_vb12000").apply { mkdirs() }
        File(staleSlots, "slot.bin").writeBytes(ByteArray(500))

        val manager = DiskKvCacheManager(
            cacheRootDir = root,
            engineVersionTag = "b13648",
            maxBytes = 250L
        )
        val reclaimedInitial = manager.prepareAndPrune()
        assertFalse(staleKv.exists())
        assertFalse(staleSlots.exists())
        assertTrue(manager.activeCacheDir.exists())
        assertTrue(manager.slotSaveDir.exists())
        assertTrue(reclaimedInitial >= 1500L)

        // Populate active cache beyond 250-byte cap and verify oldest file is evicted first
        val f1 = File(manager.activeCacheDir, "oldest.kv").apply {
            writeBytes(ByteArray(120))
            setLastModified(1_000L)
        }
        val f2 = File(manager.activeCacheDir, "middle.kv").apply {
            writeBytes(ByteArray(120))
            setLastModified(2_000L)
        }
        val f3 = File(manager.activeCacheDir, "newest.kv").apply {
            writeBytes(ByteArray(120))
            setLastModified(3_000L)
        }

        val reclaimedLru = manager.prepareAndPrune()
        assertTrue(reclaimedLru >= 120L)
        assertFalse(f1.exists())
        assertTrue(f2.exists())
        assertTrue(f3.exists())
    }
}

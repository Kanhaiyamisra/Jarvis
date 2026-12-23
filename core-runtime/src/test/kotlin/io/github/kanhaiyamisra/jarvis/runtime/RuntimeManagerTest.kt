package io.github.kanhaiyamisra.jarvis.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RuntimeManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun buildsTermuxFreeEnvironmentWithCaBundleAndGitExecPath() {
        val libDir = tempFolder.newFolder("nativeLibs")
        val binDir = tempFolder.newFolder("bin")
        val homeDir = tempFolder.newFolder("home")
        val tmpDir = tempFolder.newFolder("tmp")
        val gitExecDir = tempFolder.newFolder("git-core")
        val caFile = File(tempFolder.root, "cert.pem").apply { writeText("PEM") }

        val env = RuntimeCatalog.buildEnvironment(
            nativeLibraryDir = libDir,
            binDir = binDir,
            homeDir = homeDir,
            tmpDir = tmpDir,
            gitExecDir = gitExecDir,
            caCertFile = caFile
        )

        assertEquals(libDir.absolutePath, env["LD_LIBRARY_PATH"])
        assertTrue(env["PATH"]!!.startsWith(binDir.absolutePath))
        assertEquals(homeDir.absolutePath, env["HOME"])
        assertEquals(tmpDir.absolutePath, env["TMPDIR"])
        assertEquals(gitExecDir.absolutePath, env["GIT_EXEC_PATH"])
        assertEquals(caFile.absolutePath, env["SSL_CERT_FILE"])
        assertEquals(caFile.absolutePath, env["NODE_EXTRA_CA_CERTS"])
        assertEquals(caFile.absolutePath, env["GIT_SSL_CAINFO"])
        assertEquals("1", env["GIT_CONFIG_NOSYSTEM"])
        assertFalse(env.values.any { it.contains("com.termux") })
    }

    @Test
    fun catalogIncludesAllFivePrimaryPhase1Binaries() {
        val libs = RuntimeCatalog.PRIMARY_BINARIES.map { it.libraryFileName }.toSet()
        assertEquals(
            setOf(
                "libllama-server.so",
                "libnode.so",
                "libbusybox.so",
                "librg.so",
                "libgit.so"
            ),
            libs
        )
    }
}

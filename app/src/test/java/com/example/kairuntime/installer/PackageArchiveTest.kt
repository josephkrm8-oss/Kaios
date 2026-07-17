package com.example.kairuntime.installer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory

class PackageArchiveTest {
    @Test fun unwrapsApplicationZipAndPrefersInnerManifest() {
        val root = createTempDirectory("kai-wrapper-").toFile()
        try {
            File(root, "manifest.webapp").writeText("""{"name":"Outer","launch_path":"/index.html"}""")
            File(root, "metadata.json").writeText("{}")
            writeZip(File(root, "application.zip"), mapOf(
                "manifest.webapp" to """{"name":"Inner","launch_path":"/index.html"}""".toByteArray(),
                "index.html" to "<html>ok</html>".toByteArray(),
                "assets/icon.png" to byteArrayOf(1, 2, 3),
            ))

            val normalized = PackageArchive.normalizeWrappedApplication(root, PackageArchive.ExtractionBudget())

            assertTrue(normalized)
            assertTrue(File(root, "index.html").isFile)
            assertTrue(File(root, "assets/icon.png").isFile)
            assertFalse(File(root, "application.zip").exists())
            assertFalse(File(root, "metadata.json").exists())
            assertTrue(File(root, "manifest.webapp").readText().contains("\"name\":\"Inner\""))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun usesOuterManifestWhenPayloadHasNone() {
        val root = createTempDirectory("kai-wrapper-").toFile()
        try {
            File(root, "manifest.webapp").writeText("""{"name":"Outer","launch_path":"/index.html"}""")
            writeZip(File(root, "application.zip"), mapOf(
                "index.html" to "<html>fallback</html>".toByteArray(),
            ))

            PackageArchive.normalizeWrappedApplication(root, PackageArchive.ExtractionBudget())

            assertTrue(File(root, "manifest.webapp").isFile)
            assertTrue(File(root, "index.html").isFile)
            assertTrue(File(root, "manifest.webapp").readText().contains("\"name\":\"Outer\""))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTraversalInsideApplicationZip() {
        val root = createTempDirectory("kai-wrapper-").toFile()
        try {
            File(root, "manifest.webapp").writeText("""{"name":"Unsafe","launch_path":"/index.html"}""")
            writeZip(File(root, "application.zip"), mapOf(
                "../escape.html" to "bad".toByteArray(),
            ))
            PackageArchive.normalizeWrappedApplication(root, PackageArchive.ExtractionBudget())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun writeZip(target: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }
}

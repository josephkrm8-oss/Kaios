package com.example.kairuntime.compat

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.io.path.createTempDirectory

class LegacyViewportDetectorTest {
    @Test fun detectsLandscapeCanvas() {
        val root = createTempDirectory("kai-landscape-").toFile()
        try {
            root.resolve("index.html").writeText(
                "<html><body><canvas id=\"game\" width=\"320\" height=\"240\"></canvas></body></html>",
            )
            val result = LegacyViewportDetector.detect(root, null)
            assertEquals(320, result.width)
            assertEquals(240, result.height)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun manifestOrientationWins() {
        val root = createTempDirectory("kai-orientation-").toFile()
        try {
            root.resolve("index.html").writeText("<canvas width=\"240\" height=\"320\"></canvas>")
            val result = LegacyViewportDetector.detect(root, "landscape-primary")
            assertEquals(320, result.width)
            assertEquals(240, result.height)
        } finally {
            root.deleteRecursively()
        }
    }
}

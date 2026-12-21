package com.example.rushrunner.rendering

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewModelTest {
    @Test
    fun everyPreviewModelIsPackaged() {
        // Gradle runs unit tests from the module directory.
        val assets = File("src/main/assets")
        for (model in PreviewModel.entries) {
            assertTrue("${model.assetPath} is missing", File(assets, model.assetPath).isFile)
        }
    }

    @Test
    fun coinLoopWrapsAndClampsElapsedTime() {
        val duration = 4_000_000_000L
        assertEquals(0L, advanceLoop(duration - 16_000_000L, 16_000_000L, duration))
        assertEquals(6_000_000L, advanceLoop(duration - 10_000_000L, 16_000_000L, duration))
        assertEquals(40_000_000L, advanceLoop(duration - 10_000_000L, Long.MAX_VALUE, duration))
        assertEquals(15_000_000L, advanceLoop(15_000_000L, -1L, duration))
    }
}

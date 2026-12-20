package com.example.rushrunner.rendering

import java.io.File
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
}

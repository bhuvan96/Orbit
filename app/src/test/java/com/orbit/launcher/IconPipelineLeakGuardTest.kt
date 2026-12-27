package com.orbit.launcher

import android.widget.ImageView
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.AppKey
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IconPipelineLeakGuardTest {

    @Test
    fun iconPipelineSource_usesWeakReferenceForAsyncImageViewBinds() {
        val file = listOf(
            File("src/main/java/com/orbit/launcher/apps/IconPipeline.kt"),
            File("app/src/main/java/com/orbit/launcher/apps/IconPipeline.kt")
        ).first { it.exists() }
        val text = file.readText()
        val bindOccurrences = Regex("WeakReference\\(imageView\\)").findAll(text).count()
        assertTrue(
            "Expected IconPipeline.bind and bindShortcut to wrap imageView in WeakReference",
            bindOccurrences >= 2
        )
    }

    @Test
    fun iconPipeline_bindSetsTagAndHandlesMissingIconGracefully() {
        val ctx = RuntimeEnvironment.getApplication()
        val pipeline = IconPipeline(ctx) { null }
        val iv = ImageView(ctx)
        val entry = AppEntry(
            key = AppKey("com.nonexistent.app", "Main", 0L),
            label = "Missing",
            normalizedLabel = "missing",
            initials = "m",
            packageTokens = listOf("com", "nonexistent", "app"),
            componentName = android.content.ComponentName("com.nonexistent.app", "Main"),
            user = null,
            profile = com.orbit.launcher.apps.ProfileKind.PERSONAL
        )
        pipeline.bind(iv, entry, 96)
        assertTrue("Expected IconPipeline.bind to attach icon cache tag", iv.getTag(R.id.orbit_icon_tag) != null)
    }
}

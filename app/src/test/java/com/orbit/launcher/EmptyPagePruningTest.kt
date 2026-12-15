package com.orbit.launcher

import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.WidgetStackConfig
import com.orbit.launcher.core.WorkspaceItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EmptyPagePruningTest {

    private class InMemoryBackend(initial: Map<String, String> = emptyMap()) : OrbitStorageBackend {
        val data = LinkedHashMap(initial)
        override suspend fun readAll(): Map<String, String> = data.toMap()
        override suspend fun write(entries: Map<String, String>) {
            data.putAll(entries)
        }
    }

    private fun appItem(id: String, pkg: String, slot: Int = 0) =
        WorkspaceItem.App(id = id, key = AppKey(pkg, "Main", 0L), slot = slot)

    @Test
    fun homePageIsEmptyChecksAppsWidgetsAndLegacyWidgetStack() {
        assertTrue(HomePage("p0").isEmpty)
        assertTrue(HomePage("p0", widgets = listOf(HomeWidgetItem(id = "w0", widgetIds = emptyList()))).isEmpty)

        assertFalse(HomePage("p1", items = listOf(appItem("a1", "com.one"))).isEmpty)
        assertFalse(
            HomePage(
                "p2",
                widgets = listOf(HomeWidgetItem(id = "w1", widgetIds = listOf(42)))
            ).isEmpty
        )
        assertFalse(
            HomePage(
                "p3",
                widgetStack = WidgetStackConfig(widgetIds = listOf(99))
            ).isEmpty
        )
    }

    @Test
    fun pruneEmptyPagesDeletesEmptyScreensWhilePreservingOrderWidgetsAndAtLeastOneScreen() {
        val p0 = HomePage("p0", items = listOf(appItem("a1", "com.one")))
        val p1Empty = HomePage("p1")
        val p2Widget = HomePage("p2", widgets = listOf(HomeWidgetItem(id = "w1", widgetIds = listOf(101))))
        val p3Empty = HomePage("p3")
        val layout = OrbitLayout(pages = listOf(p0, p1Empty, p2Widget, p3Empty), primaryPageId = "p0")

        val pruned = layout.pruneEmptyPages()
        assertEquals(listOf("p0", "p2"), pruned.effectivePages().map { it.id })
        assertEquals("p0", pruned.primaryPageId)

        // When all screens are empty, keeps a single screen (preferring current primaryPageId)
        val allEmpty = OrbitLayout(
            pages = listOf(HomePage("e0"), HomePage("e1"), HomePage("e2")),
            primaryPageId = "e1"
        )
        val keptOne = allEmpty.pruneEmptyPages()
        assertEquals(listOf("e1"), keptOne.effectivePages().map { it.id })
        assertEquals("e1", keptOne.primaryPageId)

        // When an empty primary page is pruned while another non-empty page exists, primaryPageId reassigns
        val emptyPrimary = OrbitLayout(
            pages = listOf(HomePage("p0"), p2Widget),
            primaryPageId = "p0"
        )
        val promoted = emptyPrimary.pruneEmptyPages()
        assertEquals(listOf("p2"), promoted.effectivePages().map { it.id })
        assertEquals("p2", promoted.primaryPageId)
    }

    @Test
    fun pruneEmptyPagesHonorsTemporaryKeepPageIds() {
        val layout = OrbitLayout(
            pages = listOf(
                HomePage("p0", items = listOf(appItem("a1", "com.one"))),
                HomePage("p_temp"),
                HomePage("p_stale")
            )
        )
        val pruned = layout.pruneEmptyPages(keepPageIds = setOf("p_temp"))
        assertEquals(listOf("p0", "p_temp"), pruned.effectivePages().map { it.id })
    }

    @Test
    fun orbitStoreAutoPrunesOnLoadMutationAndReleasesProtectionAfterContentOrExit() = runTest {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val staleInitial = OrbitLayout(
            pages = listOf(
                HomePage("p0", items = listOf(appItem("a1", "com.one"))),
                HomePage("p_empty_old"),
                HomePage("p1", items = listOf(appItem("a2", "com.two")))
            ),
            primaryPageId = "p0"
        )
        val backend = InMemoryBackend(
            mapOf(OrbitStore.KEY_LAYOUT to json.encodeToString(staleInitial))
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storeScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val store = OrbitStore(
                backend = backend,
                defaultLayoutProvider = { OrbitLayout() },
                scope = storeScope
            )
            store.awaitLoaded()
            advanceUntilIdle()

            // 1) Stale empty screen from disk is pruned automatically on startup hydration
            assertEquals(listOf("p0", "p1"), store.layout.value.effectivePages().map { it.id })

            // 2) Moving the last app off p1 onto p0 automatically deletes p1
            store.updateLayout { cur ->
                cur.moveItemToPageSlot(
                    fromPageIndex = 1,
                    itemId = "a2",
                    toPageIndex = 0,
                    targetSlot = 1,
                    gridColumns = 4,
                    gridRows = 4,
                    newPageIdProvider = { "unused" }
                ).first
            }
            assertEquals(listOf("p0"), store.layout.value.effectivePages().map { it.id })
            assertEquals(setOf("a1", "a2"), store.layout.value.effectivePages()[0].items.map { it.id }.toSet())

            // 3) Explicitly creating a protected new screen keeps it alive while editing
            store.protectEmptyPage("p_new")
            store.updateLayout { it.addHomePage("p_new") }
            assertEquals(listOf("p0", "p_new"), store.layout.value.effectivePages().map { it.id })

            // 4) Dropping an app onto p_new auto-clears protection; removing that app later deletes p_new
            store.updateLayout { cur ->
                cur.moveItemToPageSlot(
                    fromPageIndex = 0,
                    itemId = "a2",
                    toPageIndex = 1,
                    targetSlot = 0,
                    gridColumns = 4,
                    gridRows = 4,
                    newPageIdProvider = { "unused" }
                ).first
            }
            assertEquals(listOf("p0", "p_new"), store.layout.value.effectivePages().map { it.id })

            store.updateLayout { cur ->
                cur.withUpdatedPage(1) { p -> p.copy(items = emptyList()) }
            }
            assertEquals(listOf("p0"), store.layout.value.effectivePages().map { it.id })

            // 5) Creating a protected empty screen and releasing protection without adding items deletes it
            store.protectEmptyPage("p_unused")
            store.updateLayout { it.addHomePage("p_unused") }
            assertEquals(listOf("p0", "p_unused"), store.layout.value.effectivePages().map { it.id })

            store.releaseProtectedEmptyPages()
            assertEquals(listOf("p0"), store.layout.value.effectivePages().map { it.id })

            // 6) Owner-scoped protection keeps page alive until ALL owners release
            store.protectEmptyPage("p_widget_drop", owner = "drag")
            store.updateLayout { it.addHomePage("p_widget_drop") }
            store.protectEmptyPage("p_widget_drop", owner = "pending_widget")
            store.releaseProtectedEmptyPages(setOf("p_widget_drop"), owner = "drag")
            assertEquals(listOf("p0", "p_widget_drop"), store.layout.value.effectivePages().map { it.id })

            store.releaseProtectedEmptyPages(setOf("p_widget_drop"), owner = "pending_widget")
            assertEquals(listOf("p0"), store.layout.value.effectivePages().map { it.id })
        } finally {
            storeScope.cancel()
        }
    }
}

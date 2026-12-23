package com.orbit.launcher

import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.SmartCheckInEngine
import com.orbit.launcher.smartspace.SmartCheckInKind
import com.orbit.launcher.smartspace.SmartCheckInSnoozeState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class SmartCheckInEngineTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun utcTime(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        Calendar.getInstance(utc).apply {
            set(year, month - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun parkedCar_respectsStrictConfidenceThresholdsAndOvernightRule() {
        val prefs = OrbitPrefs(parkedCarEnabled = true, smartCheckInEnabled = true)
        val parkedAt = utcTime(2025, 3, 10, 18, 0) // 6:00 PM

        // 4 hours later (10:00 PM same day) -> confidence 35 (< 85) -> hidden
        val at4h = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = parkedAt + 4L * 3_600_000L,
            parkedCar = ParkedCarSession(parkedAtMs = parkedAt, deviceName = "My Car"),
            notifications = emptyList(),
            notes = emptyList(),
            timeZone = utc
        )
        assertNull(at4h)

        // Active running meter suppresses stale parked car prompt even at 12h
        val withRunningMeter = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = parkedAt + 12L * 3_600_000L,
            parkedCar = ParkedCarSession(
                parkedAtMs = parkedAt,
                deviceName = "My Car",
                meterEndsAtMs = parkedAt + 13L * 3_600_000L
            ),
            notifications = emptyList(),
            notes = emptyList(),
            timeZone = utc
        )
        assertNull(withRunningMeter)

        // Next morning 11:00 AM (17h later) -> high confidence (96)
        val at17h = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = parkedAt + 17L * 3_600_000L,
            parkedCar = ParkedCarSession(parkedAtMs = parkedAt, deviceName = "My Car"),
            notifications = emptyList(),
            notes = emptyList(),
            timeZone = utc
        )
        assertNotNull(at17h)
        assertEquals(SmartCheckInKind.STALE_PARKED_CAR, at17h!!.kind)
        assertTrue(at17h.confidence >= 95)
        assertTrue(at17h.promptText.contains("17h"))

        // Overnight rule: parked at 10:30 PM, next morning 7:30 AM (9h elapsed >= 8h, >= 7 AM) -> confidence 92
        val latePark = utcTime(2025, 3, 10, 22, 30)
        val nextMorning = utcTime(2025, 3, 11, 7, 30)
        val overnight = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = nextMorning,
            parkedCar = ParkedCarSession(parkedAtMs = latePark, deviceName = "My Car"),
            notifications = emptyList(),
            notes = emptyList(),
            timeZone = utc
        )
        assertNotNull(overnight)
        assertEquals(SmartCheckInKind.STALE_PARKED_CAR, overnight!!.kind)
        assertEquals(92, overnight.confidence)
    }

    @Test
    fun hangingNotification_excludesGroupSummaryPromoDigestAndRecentlyOpenedApps() {
        val now = utcTime(2025, 3, 11, 14, 0)
        val threeHoursAgo = now - 3L * 3_600_000L
        val prefs = OrbitPrefs(
            smartspaceShowNotifications = true,
            smartCheckInEnabled = true,
            digestOnlyPackages = setOf("com.digest.app"),
            hiddenApps = setOf("com.secret.app/com.secret.app.Main@0"),
            catchUpVipPackages = setOf("com.vip.chat")
        )

        val noiseOnly = listOf(
            // Group summary stub must be excluded
            ActiveNotificationItem(
                key = "k_summary",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                title = "3 new messages",
                text = "Summary",
                postTimeMs = threeHoursAgo,
                contentIntent = null,
                priority = NotificationPriority.COMMUNICATION,
                canReply = true,
                isGroupSummary = true
            ),
            // Promo must be excluded
            ActiveNotificationItem(
                key = "k_promo",
                packageName = "com.shop.app",
                appLabel = "Shop",
                title = "50% off",
                text = "Sale ends tonight",
                postTimeMs = threeHoursAgo,
                contentIntent = null,
                priority = NotificationPriority.PROMO
            ),
            // Non-clearable ongoing alert must be excluded
            ActiveNotificationItem(
                key = "k_ongoing",
                packageName = "com.chat.app",
                appLabel = "Chat",
                title = "Connected",
                text = "Running",
                postTimeMs = threeHoursAgo,
                contentIntent = null,
                isClearable = false,
                priority = NotificationPriority.COMMUNICATION
            ),
            // Digest-only package excluded
            ActiveNotificationItem(
                key = "k_digest",
                packageName = "com.digest.app",
                appLabel = "Digest",
                title = "Alex",
                text = "Hey",
                postTimeMs = threeHoursAgo,
                contentIntent = null,
                priority = NotificationPriority.COMMUNICATION,
                canReply = true
            ),
            // Hidden app excluded
            ActiveNotificationItem(
                key = "k_hidden",
                packageName = "com.secret.app",
                appLabel = "Secret",
                title = "Alex",
                text = "Hey",
                postTimeMs = threeHoursAgo,
                contentIntent = null,
                priority = NotificationPriority.COMMUNICATION,
                canReply = true
            ),
            // Too fresh (45m < 2h)
            ActiveNotificationItem(
                key = "k_fresh",
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                title = "Sam",
                text = "On my way",
                postTimeMs = now - 45L * 60_000L,
                contentIntent = null,
                priority = NotificationPriority.COMMUNICATION,
                canReply = true
            )
        )

        assertNull(
            SmartCheckInEngine.evaluate(
                prefs = prefs,
                nowMs = now,
                parkedCar = null,
                notifications = noiseOnly,
                notes = emptyList(),
                timeZone = utc
            )
        )

        // Real unread DM from Alex (3h old, non-summary) triggers cleanly when Usage Access isn't granted
        val dm = ActiveNotificationItem(
            key = "k_real_dm",
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            title = "Alex",
            text = "Are we still on for dinner?",
            postTimeMs = threeHoursAgo,
            contentIntent = null,
            priority = NotificationPriority.COMMUNICATION,
            canReply = true,
            isGroupSummary = false
        )
        val promptNoUsage = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            parkedCar = null,
            notifications = noiseOnly + dm,
            notes = emptyList(),
            recentAppForegroundMs = emptyMap(),
            timeZone = utc
        )
        assertNotNull(promptNoUsage)
        assertEquals(SmartCheckInKind.HANGING_NOTIFICATION, promptNoUsage!!.kind)
        assertTrue(promptNoUsage.promptText.contains("Alex"))

        // If Usage Access shows the user opened WhatsApp AFTER the notification arrived, suppress!
        val suppressedByUsage = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            parkedCar = null,
            notifications = listOf(dm),
            notes = emptyList(),
            recentAppForegroundMs = mapOf("com.whatsapp" to (threeHoursAgo + 10L * 60_000L)),
            timeZone = utc
        )
        assertNull(suppressedByUsage)

        // During Work Focus, non-VIP DM is suppressed, while VIP still surfaces
        assertNull(
            SmartCheckInEngine.evaluate(
                prefs = prefs,
                nowMs = now,
                parkedCar = null,
                notifications = listOf(dm),
                notes = emptyList(),
                effectiveFocusMode = FocusMode.WORK,
                timeZone = utc
            )
        )
        val vipNotif = dm.copy(key = "k_vip", packageName = "com.vip.chat", title = "Mom")
        val vipPrompt = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            parkedCar = null,
            notifications = listOf(dm, vipNotif),
            notes = emptyList(),
            effectiveFocusMode = FocusMode.WORK,
            timeZone = utc
        )
        assertNotNull(vipPrompt)
        assertTrue(vipPrompt!!.promptText.contains("Mom"))
    }

    @Test
    fun pinnedNotes_onlyChecksTasksNeverReferenceNotesAndRespectsPriorityOrder() {
        val now = utcTime(2025, 3, 12, 23, 0) // 11:00 PM
        val prefs = OrbitPrefs(
            parkedCarEnabled = true,
            smartspaceShowNotifications = true,
            focusMode = FocusMode.WORK,
            smartCheckInEnabled = true
        )

        // Pinned non-task reference note (e.g. gate code) 72h old must NEVER nag
        val refNote = QuickNote(
            id = "ref_1",
            text = "Gate code #4491",
            isTask = false,
            done = false,
            createdAtMs = now - 72L * 3_600_000L,
            pinned = true
        )
        val taskNote = QuickNote(
            id = "task_1",
            text = "Call dentist",
            isTask = true,
            done = false,
            createdAtMs = now - 20L * 3_600_000L,
            pinned = true
        )

        // With only reference note and no work focus -> null
        assertNull(
            SmartCheckInEngine.evaluate(
                prefs = prefs.copy(focusMode = FocusMode.ALL),
                nowMs = now,
                parkedCar = null,
                notifications = emptyList(),
                notes = listOf(refNote),
                timeZone = utc
            )
        )

        // With pinned task + late-night Work Focus -> task wins over Work Focus
        val taskPrompt = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            parkedCar = null,
            notifications = emptyList(),
            notes = listOf(refNote, taskNote),
            timeZone = utc
        )
        assertNotNull(taskPrompt)
        assertEquals(SmartCheckInKind.STALE_PINNED_NOTE, taskPrompt!!.kind)
        assertTrue(taskPrompt.promptText.contains("Call dentist"))

        // With ongoing meeting at 11 PM -> late-night Work Focus suppressed
        assertNull(
            SmartCheckInEngine.evaluate(
                prefs = prefs,
                nowMs = now,
                parkedCar = null,
                notifications = emptyList(),
                notes = emptyList(),
                calendarEvents = listOf(
                    CalendarEventItem(
                        eventId = 1L,
                        title = "APAC Sync",
                        startMs = now - 10L * 60_000L,
                        endMs = now + 20L * 60_000L,
                        location = null,
                        meetingLink = null
                    )
                ),
                timeZone = utc
            )
        )

        // Strict priority ordering: Expired Meter > Stale Parked Car > Hanging Notif > Pinned Task > Work Focus
        val expiredMeterCar = ParkedCarSession(
            parkedAtMs = now - 14L * 3_600_000L,
            deviceName = "My Car",
            meterEndsAtMs = now - 25L * 60_000L
        )
        val dm = ActiveNotificationItem(
            key = "k_dm",
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            title = "Alex",
            text = "Ping",
            postTimeMs = now - 3L * 3_600_000L,
            contentIntent = null,
            priority = NotificationPriority.COMMUNICATION,
            canReply = true
        )
        val top1 = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            parkedCar = expiredMeterCar,
            notifications = listOf(dm),
            notes = listOf(taskNote),
            timeZone = utc
        )
        assertEquals(SmartCheckInKind.EXPIRED_PARKING_METER, top1?.kind)

        val top2 = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            parkedCar = expiredMeterCar.copy(meterEndsAtMs = 0L),
            notifications = listOf(dm),
            notes = listOf(taskNote),
            timeZone = utc
        )
        assertEquals(SmartCheckInKind.STALE_PARKED_CAR, top2?.kind)
    }

    @Test
    fun smartBackoff_globalCooldownBoundedPruningAndStoreBackupSeparation() = runBlocking {
        val now = utcTime(2025, 3, 12, 12, 0)
        val prefs = OrbitPrefs(parkedCarEnabled = true, smartCheckInEnabled = true)
        val parked = ParkedCarSession(parkedAtMs = now - 15L * 3_600_000L, deviceName = "My Car")
        val task = QuickNote(
            id = "t1",
            text = "Pay rent",
            isTask = true,
            done = false,
            createdAtMs = now - 24L * 3_600_000L,
            pinned = true
        )

        val first = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            parkedCar = parked,
            notifications = emptyList(),
            notes = listOf(task),
            timeZone = utc
        )
        assertEquals(SmartCheckInKind.STALE_PARKED_CAR, first?.kind)

        // Tap No -> 12h snooze for parked car + 30m global quiet cooldown blocks even other categories
        val afterNo = SmartCheckInSnoozeState().withSnooze(
            id = first!!.id,
            snoozeUntilMs = now + SmartCheckInEngine.snoozeDurationFor(first.kind),
            globalQuietUntilMs = now + SmartCheckInEngine.GLOBAL_QUIET_COOLDOWN_MS,
            nowMs = now
        )
        assertNull(
            SmartCheckInEngine.evaluate(
                prefs = prefs,
                nowMs = now + 10L * 60_000L,
                parkedCar = parked,
                notifications = emptyList(),
                notes = listOf(task),
                snoozeState = afterNo,
                timeZone = utc
            )
        )

        // After 30m global quiet cooldown expires, parked car stays snoozed (12h) while pinned task can surface
        val afterGlobalCooldown = SmartCheckInEngine.evaluate(
            prefs = prefs,
            nowMs = now + 31L * 60_000L,
            parkedCar = parked,
            notifications = emptyList(),
            notes = listOf(task),
            snoozeState = afterNo,
            timeZone = utc
        )
        assertEquals(SmartCheckInKind.STALE_PINNED_NOTE, afterGlobalCooldown?.kind)

        // Bounded snooze map caps at 32 entries and prunes expired timestamps
        var huge = SmartCheckInSnoozeState()
        for (i in 1..45) {
            huge = huge.withSnooze(
                id = "item_$i",
                snoozeUntilMs = now + i * 60_000L,
                globalQuietUntilMs = 0L,
                nowMs = now
            )
        }
        assertEquals(SmartCheckInEngine.MAX_SNOOZE_ENTRIES, huge.snoozes.size)
        assertTrue(huge.snoozes.containsKey("item_45"))
        assertFalse(huge.snoozes.containsKey("item_1"))

        // Next threshold wakeup schedules exact boundary when cooldown expires
        val nextWake = SmartCheckInEngine.nextThresholdWakeupMs(
            prefs = prefs,
            nowMs = now + 10L * 60_000L,
            parkedCar = parked,
            notifications = emptyList(),
            notes = listOf(task),
            snoozeState = afterNo,
            timeZone = utc
        )
        assertEquals(now + SmartCheckInEngine.GLOBAL_QUIET_COOLDOWN_MS + 1L, nextWake)

        // OrbitStore keeps snooze state completely separate from OrbitPrefs and .orbit.json backups
        val memMap = LinkedHashMap<String, String>()
        val backend = object : OrbitStorageBackend {
            override suspend fun readAll(): Map<String, String> = memMap.toMap()
            override suspend fun write(entries: Map<String, String>) {
                memMap.putAll(entries)
            }
        }
        val store = OrbitStore(backend = backend, defaultLayoutProvider = { OrbitLayout() })
        store.loadAsync()
        store.awaitLoaded()

        val prefsBefore = store.prefs.value
        store.snoozeSmartCheckIn(first.id, SmartCheckInEngine.PARKED_CAR_SNOOZE_MS, applyGlobalCooldown = true, nowMs = now)
        assertEquals(prefsBefore, store.prefs.value)
        assertTrue(store.smartCheckInState.value.isItemSnoozed(first.id, now + 1_000L))

        val backupJson = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(smartCheckInEnabled = false),
            layout = OrbitLayout(pages = listOf(HomePage(id = "p1"))),
            notes = emptyList(),
            snippets = emptyList()
        )
        assertFalse("Backup must not contain ephemeral snooze IDs", backupJson.contains(first.id))
        val decoded = OrbitBackupManager.decodeBackup(backupJson)
        assertNotNull(decoded)
        assertFalse(decoded!!.prefs.smartCheckInEnabled)
    }
}

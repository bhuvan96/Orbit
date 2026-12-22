package com.orbit.launcher

import android.app.Notification
import android.bluetooth.BluetoothClass
import android.media.AudioDeviceInfo
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.AudioDeviceNameFormatter
import com.orbit.launcher.smartspace.AudioOutputClassifier
import com.orbit.launcher.smartspace.AudioOutputDevice
import com.orbit.launcher.smartspace.AudioRouteKind
import com.orbit.launcher.smartspace.BluetoothDeviceBattery
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.LiveActivityItem
import com.orbit.launcher.smartspace.MediaInfo
import com.orbit.launcher.smartspace.MediaOptimisticToggle
import com.orbit.launcher.smartspace.MeetingLink
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.NowPlayingSong
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.OtpAlert
import com.orbit.launcher.smartspace.SmartspaceBoundaryScheduler
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import com.orbit.launcher.smartspace.SmartspaceSelection
import com.orbit.launcher.smartspace.SmartspaceSwipeMath
import com.orbit.launcher.widgets.WidgetStackSwipeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartspacePriorityTest {

    @Test
    fun ordersCardsByPriorityWithoutOtpOrOrbitReadyClutter() {
        val now = 1_700_000_000_000L
        val prefs = OrbitPrefs()

        val notifs = NotificationSnapshot(
            notifications = listOf(
                ActiveNotificationItem("k1", "com.chat", "Chat", "Alex", "On my way", now - 5000, null)
            ),
            otpAlert = OtpAlert("123456", "Auth", now - 30_000L)
        )
        val events = listOf(
            CalendarEventItem(1L, "Sync", now + 5 * 60_000L, now + 35 * 60_000L, null, MeetingLink("https://meet.google.com/a-b-c", "Meet")),
            CalendarEventItem(2L, "Later", now + 2 * 3600_000L, now + 3 * 3600_000L, "Room B", null)
        )
        val media = MediaInfo("com.music", "Track 1", "Artist", true, null)
        val bt = listOf(BluetoothDeviceBattery("Pixel Buds Pro", "00:11", 85))

        val cards = SmartspacePrioritizer.buildCards(now, prefs, notifs, events, media, bt)
        assertEquals(5, cards.size)
        assertTrue(cards[0] is SmartspaceCard.MeetingNowCard)
        assertTrue(cards[1] is SmartspaceCard.MediaCard)
        assertTrue(cards[2] is SmartspaceCard.LiveNotificationCard)
        assertTrue(cards[3] is SmartspaceCard.UpcomingEventCard)
        assertTrue(cards[4] is SmartspaceCard.BtBatteryCard)
    }

    @Test
    fun respectsPrefsTogglesMeetingBoundariesAndAmbientSongTtl() {
        val now = 1_700_000_000_000L
        val disabledPrefs = OrbitPrefs(
            smartspaceShowCalendar = false,
            smartspaceShowMedia = false,
            smartspaceShowNotifications = false,
            smartspaceShowBluetooth = false,
            smartspaceShowAlarm = false,
            smartspaceShowBattery = false
        )
        val notifs = NotificationSnapshot(
            notifications = listOf(
                ActiveNotificationItem("k1", "com.chat", "Chat", "Alex", "Hi", now, null)
            ),
            nowPlaying = NowPlayingSong("Midnight City", "M83", now - 60_000L)
        )
        val events = listOf(
            CalendarEventItem(1L, "Far Future", now + 45 * 60_000L, now + 75 * 60_000L, null, null)
        )
        val media = MediaInfo("com.music", "Track", "Artist", true, null)
        val bt = listOf(BluetoothDeviceBattery("Watch", "00:11", 90))

        val suppressed = SmartspacePrioritizer.buildCards(now, disabledPrefs, notifs, events, media, bt)
        assertEquals(1, suppressed.size)
        val ambient = suppressed.first() as SmartspaceCard.AmbientSongCard
        assertEquals("Midnight City • M83", ambient.songText)

        // 45 minutes out is UpcomingEventCard, not MeetingNowCard; stale ambient song is omitted
        val upcomingOnly = SmartspacePrioritizer.buildCards(
            now,
            OrbitPrefs(),
            NotificationSnapshot(nowPlaying = NowPlayingSong("Old Song", "Old", now - SmartspacePrioritizer.AMBIENT_SONG_TTL_MS - 1L)),
            events,
            null,
            emptyList()
        )
        assertTrue(upcomingOnly.any { it is SmartspaceCard.UpcomingEventCard })
        assertTrue(upcomingOnly.none { it is SmartspaceCard.MeetingNowCard })
        assertTrue(upcomingOnly.none { it is SmartspaceCard.AmbientSongCard })
    }

    @Test
    fun selectionDefaultsToHighestPriorityAndPrioritizerPrefersImportantNotifications() {
        val ambient = SmartspaceCard.AmbientSongCard("Midnight City • M83")
        val notif = SmartspaceCard.LiveNotificationCard("k1", "com.chat", "Chat", "Alex", "On my way")
        val bt = SmartspaceCard.BtBatteryCard("Pixel Buds", 85)
        val urgent = SmartspaceCard.MindfulTimerCard("com.instagram.android", "Instagram", 1000L, 4)

        // Initial load starts on AmbientSongCard -> when higher priority cards load, defaults to index 0
        assertEquals(
            0,
            SmartspaceSelection.resolveIndex(
                previousCard = ambient,
                newCards = listOf(notif, bt, ambient),
                userManuallySelected = false
            )
        )

        // Manual user selection stays pinned on BtBatteryCard across routine updates
        assertEquals(
            1,
            SmartspaceSelection.resolveIndex(
                previousCard = bt,
                newCards = listOf(notif, bt, ambient),
                userManuallySelected = true
            )
        )

        // Urgent rank <= 1 (Mindful timer / Keep-Active / MeetingNow) jumps straight to index 0
        assertEquals(
            0,
            SmartspaceSelection.resolveIndex(
                previousCard = bt,
                newCards = listOf(urgent, notif, bt, ambient),
                userManuallySelected = true
            )
        )

        // SmartspacePrioritizer ranks COMMUNICATION ahead of newer PROMO across up to 3 app cards
        val now = 1_700_000_000_000L
        val notifs = NotificationSnapshot(
            notifications = listOf(
                ActiveNotificationItem("p1", "com.costco", "Costco", "Deals", "Save", now, null, priority = NotificationPriority.PROMO),
                ActiveNotificationItem("c1", "com.slack", "Slack", "Maya", "Deploy done", now - 5_000L, null, priority = NotificationPriority.COMMUNICATION)
            )
        )
        val cards = SmartspacePrioritizer.buildCards(now, OrbitPrefs(), notifs, emptyList(), null, emptyList())
        val notifCards = cards.filterIsInstance<SmartspaceCard.LiveNotificationCard>()
        assertEquals(2, notifCards.size)
        assertEquals("c1", notifCards[0].key)
        assertEquals("p1", notifCards[1].key)
    }

    @Test
    fun audioOutputClassifierRanksActiveConnectedAndPairedDevicesAndPopulatesMediaCard() {
        assertEquals(
            AudioRouteKind.WATCH,
            AudioOutputClassifier.classifyKind("Pixel Watch 5 50EL", AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        )
        assertEquals(
            AudioRouteKind.CAST,
            AudioOutputClassifier.classifyKind("Bathroom speaker", 0, isCast = true)
        )
        assertEquals(
            AudioRouteKind.BLUETOOTH_AUDIO,
            AudioOutputClassifier.classifyKind("Google Home Mini", AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        )

        val watch = AudioOutputDevice("a1", "Pixel Watch 5 50EL", AudioRouteKind.WATCH, isActive = false, isConnected = true)
        val speaker = AudioOutputDevice("b1", "Google Home Mini", AudioRouteKind.BLUETOOTH_AUDIO, isActive = false, isConnected = false)
        val snap = AudioOutputClassifier.buildSnapshot(
            selectedRouteName = "Google Home Mini",
            selectedRouteIsCast = false,
            connectedOutputs = listOf(watch),
            bondedAudioDevices = listOf(speaker, watch.copy(isConnected = false))
        )

        assertEquals("Google Home Mini", snap.activeDeviceName)
        assertEquals(AudioRouteKind.BLUETOOTH_AUDIO, snap.activeKind)
        assertEquals(listOf("Google Home Mini", "Pixel Watch 5", "Phone"), snap.devices.map { it.name })
        assertTrue(snap.devices[0].isActive)
        assertTrue(snap.devices[1].isConnected)

        val media = MediaInfo("com.music", "Daylight", "Artist", true, null)
        val cards = SmartspacePrioritizer.buildCards(
            nowMs = 1_700_000_000_000L,
            prefs = OrbitPrefs(),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = media,
            btDevices = emptyList(),
            audioOutput = snap
        )
        val mediaCard = cards.filterIsInstance<SmartspaceCard.MediaCard>().single()
        assertEquals("Google Home Mini", mediaCard.outputDeviceName)
    }

    @Test
    fun audioOutputClassifierDetectsWatchSpeakerCarAndSupportsMediaProfile() {
        assertTrue(AudioOutputClassifier.isAudioOrWearable(0x1F00, emptyList(), "Pixel Watch 5 50EL"))
        assertTrue(
            AudioOutputClassifier.isAudioOrWearable(
                BluetoothClass.Device.Major.AUDIO_VIDEO,
                emptyList(),
                "Bathroom speaker"
            )
        )
        assertTrue(AudioOutputClassifier.isAudioOrWearable(0x1F00, emptyList(), "AirPods Pro"))
        assertTrue(
            AudioOutputClassifier.isAudioOrWearable(
                BluetoothClass.Device.Major.AUDIO_VIDEO,
                emptyList(),
                "Bhuvan's Tucson"
            )
        )
        assertFalse(AudioOutputClassifier.isAudioOrWearable(0x1F00, emptyList(), "SmartLock"))

        // HFP-only Pixel Watch keeps supportsMediaAudio=false so Phone remains active media output
        assertFalse(
            AudioOutputClassifier.supportsMediaProfile(
                majorDeviceClass = 0x1F00,
                uuidStrings = listOf("0000111e-0000-1000-8000-00805f9b34fb"),
                kind = AudioRouteKind.WATCH
            )
        )
        assertTrue(
            AudioOutputClassifier.supportsMediaProfile(
                majorDeviceClass = 0x1F00,
                uuidStrings = listOf("0000110b-0000-1000-8000-00805f9b34fb"),
                kind = AudioRouteKind.WATCH
            )
        )
        assertTrue(
            AudioOutputClassifier.supportsMediaProfile(
                majorDeviceClass = BluetoothClass.Device.Major.AUDIO_VIDEO,
                uuidStrings = emptyList(),
                kind = AudioRouteKind.BLUETOOTH_AUDIO
            )
        )

        val watchConnected = AudioOutputDevice(
            id = "bt_watch",
            name = "Pixel Watch 5 50EL",
            kind = AudioRouteKind.WATCH,
            isActive = false,
            isConnected = true,
            address = "AA:BB:CC:DD:12:52",
            supportsMediaAudio = false
        )
        val speakerPaired = AudioOutputDevice(
            id = "bt_speaker",
            name = "Bathroom speaker",
            kind = AudioRouteKind.BLUETOOTH_AUDIO,
            isActive = false,
            isConnected = false,
            address = "AA:BB:CC:DD:86:FD",
            supportsMediaAudio = true
        )
        val airpodsPaired = AudioOutputDevice(
            id = "bt_airpods",
            name = "AirPods Pro",
            kind = AudioRouteKind.BLUETOOTH_AUDIO,
            isActive = false,
            isConnected = false,
            address = "AA:BB:CC:DD:16:B6",
            supportsMediaAudio = true
        )
        val carPaired = AudioOutputDevice(
            id = "bt_car",
            name = "Bhuvan's Tucson",
            kind = AudioRouteKind.BLUETOOTH_AUDIO,
            isActive = false,
            isConnected = false,
            address = "AA:BB:CC:DD:EE:7A",
            supportsMediaAudio = true
        )

        val snap = AudioOutputClassifier.buildSnapshot(
            selectedRouteName = "Phone",
            selectedRouteIsCast = false,
            connectedOutputs = emptyList(),
            bondedAudioDevices = listOf(watchConnected, speakerPaired, airpodsPaired, carPaired)
        )

        assertEquals("Phone", snap.activeDeviceName)
        assertEquals(AudioRouteKind.PHONE, snap.activeKind)
        assertEquals(
            setOf("Phone", "Pixel Watch 5", "Bathroom speaker", "AirPods Pro", "Bhuvan's Tucson"),
            snap.devices.map { it.name }.toSet()
        )
        val watchOut = snap.devices.first { it.name == "Pixel Watch 5" }
        assertTrue(watchOut.isConnected)
        assertFalse(watchOut.supportsMediaAudio)
    }

    @Test
    fun smartspaceClearsAllNotificationsForPackageWithoutFallingBackToOlderAlert() {
        val now = 1_700_000_000_000L
        val ibkrNew = ActiveNotificationItem(
            key = "ibkr_new",
            packageName = "com.ibkr.mobile",
            appLabel = "IBKR",
            title = "Bought 10 QQQ",
            text = "Filled",
            postTimeMs = now,
            contentIntent = null,
            autoCancel = true,
            isClearable = true
        )
        val ibkrOld = ActiveNotificationItem(
            key = "ibkr_old",
            packageName = "com.ibkr.mobile",
            appLabel = "IBKR",
            title = "Bought 5 VOO",
            text = "Filled",
            postTimeMs = now - 60_000L,
            contentIntent = null,
            autoCancel = true,
            isClearable = true
        )
        val initial = NotificationSnapshot(
            badgeCounts = mapOf("com.ibkr.mobile" to 2),
            notifications = listOf(ibkrNew, ibkrOld)
        )
        val keysToDismiss = OrbitNotificationListener.collectDismissKeysForPackage(
            current = initial,
            packageName = "com.ibkr.mobile",
            fallbackKey = "ibkr_new"
        )
        val afterDismiss = OrbitNotificationListener.removeAllFromSnapshot(initial, keysToDismiss)
        val cards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = OrbitPrefs(),
            notifSnapshot = afterDismiss,
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList()
        )
        assertTrue(cards.none { it is SmartspaceCard.LiveNotificationCard })
        assertTrue(cards.isEmpty())
    }

    @Test
    fun audioOutputClassifierKeepsExplicitPhoneActiveWhenSpeakersConnectedAndMatchesRouteId() {
        val phoneConnected = AudioOutputDevice(
            id = "phone",
            name = "Phone",
            kind = AudioRouteKind.PHONE,
            isActive = true,
            isConnected = true,
            routeId = "ROUTE_ID_BUILTIN_SPEAKER;address="
        )
        val airpodsConnected = AudioOutputDevice(
            id = "mr2_30:D8:75:1E:16:B6",
            name = "AirPods Pro",
            kind = AudioRouteKind.BLUETOOTH_AUDIO,
            isActive = false,
            isConnected = true,
            supportsMediaAudio = true,
            routeId = "android/com.android.server.media.router.SystemMediaRoute2Provider:30:D8:75:1E:16:B6"
        )
        val speakerConnected = AudioOutputDevice(
            id = "mr2_B4:23:A2:C2:86:FD",
            name = "Bathroom speaker",
            kind = AudioRouteKind.BLUETOOTH_AUDIO,
            isActive = false,
            isConnected = true,
            supportsMediaAudio = true,
            routeId = "android/com.android.server.media.router.SystemMediaRoute2Provider:B4:23:A2:C2:86:FD"
        )
        val bondedSpeaker = speakerConnected.copy(
            id = "bt_B4:23:A2:C2:86:FD",
            address = "B4:23:A2:C2:86:FD",
            isConnected = false,
            routeId = null
        )

        // 1) Explicit "Phone" selection stays active even when AirPods Pro & Bathroom speaker are connected
        val phoneSnap = AudioOutputClassifier.buildSnapshot(
            selectedRouteName = "Phone",
            selectedRouteIsCast = false,
            connectedOutputs = listOf(phoneConnected, airpodsConnected, speakerConnected),
            bondedAudioDevices = listOf(bondedSpeaker)
        )
        assertEquals("Phone", phoneSnap.activeDeviceName)
        assertEquals(AudioRouteKind.PHONE, phoneSnap.activeKind)
        val mergedSpeaker = phoneSnap.devices.first { it.name == "Bathroom speaker" }
        assertFalse(mergedSpeaker.isActive)
        assertTrue(mergedSpeaker.isConnected)
        assertEquals(
            "android/com.android.server.media.router.SystemMediaRoute2Provider:B4:23:A2:C2:86:FD",
            mergedSpeaker.routeId
        )

        // 2) Selecting Bathroom speaker makes it active while Phone and AirPods Pro remain connected non-active
        val speakerSnap = AudioOutputClassifier.buildSnapshot(
            selectedRouteName = "Bathroom speaker",
            selectedRouteIsCast = false,
            connectedOutputs = listOf(phoneConnected.copy(isActive = false), airpodsConnected, speakerConnected),
            bondedAudioDevices = listOf(bondedSpeaker)
        )
        assertEquals("Bathroom speaker", speakerSnap.activeDeviceName)
        assertEquals(AudioRouteKind.BLUETOOTH_AUDIO, speakerSnap.activeKind)
        assertTrue(speakerSnap.devices.first { it.name == "Bathroom speaker" }.isActive)
        assertFalse(speakerSnap.devices.first { it.name == "Phone" }.isActive)
        assertTrue(speakerSnap.devices.first { it.name == "Phone" }.isConnected)
        assertFalse(speakerSnap.devices.first { it.name == "AirPods Pro" }.isActive)
        assertTrue(speakerSnap.devices.first { it.name == "AirPods Pro" }.isConnected)

        // 3) Route matching resolves builtin phone, exact routeId, address substring, and name fallback
        val candidates = listOf(
            AudioOutputClassifier.RouteCandidate(
                id = "android/com.android.server.media.router.SystemMediaRoute2Provider:ROUTE_ID_BUILTIN_SPEAKER;address=",
                name = "Phone",
                isBuiltinSpeaker = true
            ),
            AudioOutputClassifier.RouteCandidate(
                id = "android/com.android.server.media.router.SystemMediaRoute2Provider:30:D8:75:1E:16:B6",
                name = "AirPods Pro",
                isBuiltinSpeaker = false
            ),
            AudioOutputClassifier.RouteCandidate(
                id = "android/com.android.server.media.router.SystemMediaRoute2Provider:B4:23:A2:C2:86:FD",
                name = "Bathroom speaker",
                isBuiltinSpeaker = false
            )
        )
        assertEquals(
            candidates[0].id,
            AudioOutputClassifier.matchRouteId(phoneConnected.copy(routeId = null), candidates)
        )
        assertEquals(
            candidates[1].id,
            AudioOutputClassifier.matchRouteId(airpodsConnected, candidates)
        )
        assertEquals(
            candidates[2].id,
            AudioOutputClassifier.matchRouteId(bondedSpeaker, candidates)
        )
        assertEquals(
            candidates[2].id,
            AudioOutputClassifier.matchRouteId(
                AudioOutputDevice("name_only", "bathroom speaker", AudioRouteKind.BLUETOOTH_AUDIO, false, true),
                candidates
            )
        )
    }

    @Test
    fun mediaOptimisticToggleEliminatesPausePlayStaleEchoAndReconcilesAfterWindow() {
        val now = 1_000_000L
        val until = now + MediaOptimisticToggle.OPTIMISTIC_WINDOW_MS

        // Stale "playing=true" arrives 120ms after user taps Pause (target=false): stays paused (false, clear=false)
        assertEquals(
            false to false,
            MediaOptimisticToggle.resolveIsPlaying(
                reportedPlaying = true,
                optimisticTarget = false,
                optimisticUntilMs = until,
                nowMs = now + 120L
            )
        )

        // Player catches up and reports "playing=false" at 300ms: clears optimistic state early
        assertEquals(
            false to true,
            MediaOptimisticToggle.resolveIsPlaying(
                reportedPlaying = false,
                optimisticTarget = false,
                optimisticUntilMs = until,
                nowMs = now + 300L
            )
        )

        // After optimistic window expires without catch-up, reconciles back to player's true state
        assertEquals(
            true to true,
            MediaOptimisticToggle.resolveIsPlaying(
                reportedPlaying = true,
                optimisticTarget = false,
                optimisticUntilMs = until,
                nowMs = until
            )
        )

        // No optimistic target simply passes through reported state
        assertEquals(
            true to true,
            MediaOptimisticToggle.resolveIsPlaying(
                reportedPlaying = true,
                optimisticTarget = null,
                optimisticUntilMs = 0L,
                nowMs = now
            )
        )
    }

    @Test
    fun audioDeviceNameFormatterStripsPairingCodeAndRouteMatcherPrefersSystemRoutes() {
        assertEquals("Pixel Watch 5", AudioDeviceNameFormatter.clean("Pixel Watch 5 50EL"))
        assertEquals("Pixel Watch 5", AudioDeviceNameFormatter.clean("Pixel Watch 5 (50EL)"))
        assertEquals("Pixel Buds Pro", AudioDeviceNameFormatter.clean("Pixel Buds Pro 7K2M"))
        assertEquals("AirPods Pro 2", AudioDeviceNameFormatter.clean("AirPods Pro 2"))
        assertEquals("WH-1000XM5", AudioDeviceNameFormatter.clean("WH-1000XM5"))
        assertEquals("Bathroom speaker", AudioDeviceNameFormatter.clean("Bathroom speaker"))

        // System Bluetooth route wins over Cast provider route of the same name so hardware volume stays sync'd
        val mixedCandidates = listOf(
            AudioOutputClassifier.RouteCandidate(
                id = "com.google.android.gms/.cast.CastMediaRoute2Provider:33fb",
                name = "Bathroom speaker",
                isBuiltinSpeaker = false,
                isSystemRoute = false
            ),
            AudioOutputClassifier.RouteCandidate(
                id = "android/com.android.server.media.router.SystemMediaRoute2Provider:B4:23:A2:C2:86:FD",
                name = "Bathroom speaker",
                isBuiltinSpeaker = false,
                isSystemRoute = true
            )
        )
        val speakerDev = AudioOutputDevice("b", "Bathroom speaker", AudioRouteKind.BLUETOOTH_AUDIO, false, true)
        assertEquals(mixedCandidates[1].id, AudioOutputClassifier.matchRouteId(speakerDev, mixedCandidates))

        // Cast-only route returns null when allowNonSystemFallback=false (falls back to OS Output Switcher)
        assertNull(AudioOutputClassifier.matchRouteId(speakerDev, mixedCandidates.take(1)))
    }

    @Test
    fun liveActivityDetectionCapturesCricketScoresAndPromotesIntoSmartspace() {
        assertTrue(
            OrbitNotificationListener.isLiveActivityNotification(
                packageName = "com.google.android.googlequicksearchbox",
                category = "",
                channelId = "sports_live_scores",
                template = "",
                title = "IND vs AUS • Live",
                text = "IND 245/3 (41.2 ov)",
                flags = 0,
                shortCriticalText = null
            )
        )
        assertTrue(
            OrbitNotificationListener.isLiveActivityNotification(
                packageName = "com.cricbuzz.android",
                category = "",
                channelId = "match_updates",
                template = "",
                title = "IND 198/2 (32.4)",
                text = "Kohli 78* • Need 84 off 104 balls",
                flags = OrbitNotificationListener.FLAG_PROMOTED_ONGOING,
                shortCriticalText = "IND 198/2"
            )
        )
        assertFalse(
            OrbitNotificationListener.isLiveActivityNotification(
                packageName = "app.morphe.android.apps.youtube.music",
                category = "",
                channelId = "media",
                template = "android.app.Notification\$MediaStyle",
                title = "Song",
                text = "Artist",
                flags = 0,
                shortCriticalText = null
            )
        )
        assertFalse(
            OrbitNotificationListener.isLiveActivityNotification(
                packageName = "com.android.systemui",
                category = Notification.CATEGORY_PROGRESS,
                channelId = "battery",
                template = "",
                title = "Charging",
                text = "80%",
                flags = 0,
                shortCriticalText = null
            )
        )

        val now = 1_700_000_000_000L
        val cards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = OrbitPrefs(),
            notifSnapshot = NotificationSnapshot(
                liveActivities = listOf(
                    LiveActivityItem(
                        key = "live_cricket",
                        packageName = "com.google.android.googlequicksearchbox",
                        appLabel = "Google",
                        title = "IND 245/3 (41.2 ov)",
                        text = "IND vs AUS",
                        chipText = "IND 245/3",
                        postTimeMs = now,
                        contentIntent = null
                    )
                )
            ),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList()
        )
        val liveCard = cards.filterIsInstance<SmartspaceCard.LiveActivityCard>().single()
        assertEquals(1, liveCard.priorityRank)
        assertEquals("IND 245/3", liveCard.chipText)
    }

    @Test
    fun manualSmartspaceSwipeDoesNotSnapBackWhenExistingUrgentCardUpdatesOrTrackChanges() {
        val live1 = SmartspaceCard.LiveActivityCard(
            key = "live_score",
            packageName = "com.cricbuzz.android",
            appLabel = "Cricbuzz",
            title = "IND 245/3",
            text = "41.2 ov"
        )
        val live1Updated = live1.copy(title = "IND 249/3", text = "41.3 ov")
        val mediaTrack1 = SmartspaceCard.MediaCard("Song A", "Artist A", isPlaying = true)
        val mediaTrack2 = SmartspaceCard.MediaCard("Song B", "Artist B", isPlaying = true)
        val bt = SmartspaceCard.BtBatteryCard("Pixel Buds", 85)
        val newMeeting = SmartspaceCard.MeetingNowCard(99L, "Standup", 1000L, 2000L, null)

        val initialCards = listOf(live1, mediaTrack1, bt)
        val initialIds = initialCards.map { it.id }.toSet()

        // User swiped past existing rank-1 LiveActivityCard to MediaCard; live score updates -> must NOT snap back to 0!
        assertEquals(
            1,
            SmartspaceSelection.resolveIndex(
                previousCard = mediaTrack1,
                newCards = listOf(live1Updated, mediaTrack1, bt),
                userManuallySelected = true,
                previousCardIds = initialIds
            )
        )

        // While pinned on MediaCard, track advances from Song A to Song B -> stays pinned on MediaCard!
        assertEquals(
            1,
            SmartspaceSelection.resolveIndex(
                previousCard = mediaTrack1,
                newCards = listOf(live1Updated, mediaTrack2, bt),
                userManuallySelected = true,
                previousCardIds = initialIds
            )
        )

        // A genuinely brand-new rank <= 1 urgent card arrives -> surfaces at index 0
        assertEquals(
            0,
            SmartspaceSelection.resolveIndex(
                previousCard = bt,
                newCards = listOf(newMeeting, live1Updated, mediaTrack2, bt),
                userManuallySelected = true,
                previousCardIds = initialIds
            )
        )
    }

    @Test
    fun smartspaceAndWidgetStackSwipeMathHandleFlicksAndThumbArcsReliably() {
        // Smartspace horizontal swipe math
        assertTrue(SmartspaceSwipeMath.shouldInterceptHorizontal(dx = -16f, dy = 4f, touchSlopPx = 24f))
        assertFalse(SmartspaceSwipeMath.shouldInterceptHorizontal(dx = 8f, dy = 22f, touchSlopPx = 24f))
        assertTrue(SmartspaceSwipeMath.shouldCommitSwipe(dx = -70f, velocityX = 0f, minDistancePx = 66f, minFlickDistancePx = 30f))
        assertTrue(SmartspaceSwipeMath.shouldCommitSwipe(dx = -34f, velocityX = -520f, minDistancePx = 66f, minFlickDistancePx = 30f))
        // User started swiping left then pulled back right -> velocity disagrees -> do not commit
        assertFalse(SmartspaceSwipeMath.shouldCommitSwipe(dx = -34f, velocityX = 600f, minDistancePx = 66f, minFlickDistancePx = 30f))

        // WidgetStack vertical swipe math: intentional vertical swipes (including natural thumb arcs) intercept,
        // while tap jitter and horizontal diagonals do not
        assertTrue(WidgetStackSwipeMath.shouldInterceptVertical(dx = 16f, dy = -18f, touchSlopPx = 24f))
        assertTrue(WidgetStackSwipeMath.shouldInterceptVertical(dx = 20f, dy = -18f, touchSlopPx = 24f))
        assertFalse(WidgetStackSwipeMath.shouldInterceptVertical(dx = 2f, dy = -12f, touchSlopPx = 24f))
        assertFalse(WidgetStackSwipeMath.shouldInterceptVertical(dx = 28f, dy = -16f, touchSlopPx = 24f))
        assertFalse(WidgetStackSwipeMath.shouldInterceptVertical(dx = 30f, dy = -12f, touchSlopPx = 24f))
        assertTrue(
            WidgetStackSwipeMath.shouldCommitSwipe(
                rawDy = -30f,
                velocityY = -450f,
                stageHeightPx = 540f,
                minDistanceCapPx = 66f,
                minFlickDistancePx = 24f
            )
        )
        assertTrue(
            WidgetStackSwipeMath.shouldCommitSwipe(
                rawDy = -68f,
                velocityY = 0f,
                stageHeightPx = 540f,
                minDistanceCapPx = 66f,
                minFlickDistancePx = 24f
            )
        )
        // Short confident swipe with lift-off deceleration still commits
        assertTrue(
            WidgetStackSwipeMath.shouldCommitSwipe(
                rawDy = -36f,
                velocityY = 0f,
                stageHeightPx = 540f,
                minDistanceCapPx = 54f,
                minFlickDistancePx = 24f
            )
        )
        // Reversing direction before lift cancels cleanly
        assertFalse(
            WidgetStackSwipeMath.shouldCommitSwipe(
                rawDy = -30f,
                velocityY = 500f,
                stageHeightPx = 540f,
                minDistanceCapPx = 66f,
                minFlickDistancePx = 24f
            )
        )
        // Fast 1-frame flick ending directly in ACTION_UP still commits, while taps/horizontal swipes do not
        assertTrue(
            WidgetStackSwipeMath.shouldCommitQuickFlickOnUp(
                dx = 14f,
                dy = -36f,
                velocityY = -420f,
                stageHeightPx = 540f,
                minDistanceCapPx = 54f,
                minFlickDistancePx = 24f
            )
        )
        assertFalse(
            WidgetStackSwipeMath.shouldCommitQuickFlickOnUp(
                dx = 4f,
                dy = -6f,
                velocityY = -100f,
                stageHeightPx = 540f,
                minDistanceCapPx = 54f,
                minFlickDistancePx = 24f
            )
        )
        assertFalse(
            WidgetStackSwipeMath.shouldCommitQuickFlickOnUp(
                dx = 60f,
                dy = -30f,
                velocityY = -400f,
                stageHeightPx = 540f,
                minDistanceCapPx = 54f,
                minFlickDistancePx = 24f
            )
        )

        // Edge-rail override lets scrollable widgets still be swiped on the right dot rail or top/bottom edges
        assertTrue(WidgetStackSwipeMath.isInSwipeEdgeRail(x = 340f, y = 120f, width = 360f, height = 240f, rightRailPx = 36f, verticalEdgePx = 18f))
        assertTrue(WidgetStackSwipeMath.isInSwipeEdgeRail(x = 180f, y = 12f, width = 360f, height = 240f, rightRailPx = 36f, verticalEdgePx = 18f))
        assertFalse(WidgetStackSwipeMath.isInSwipeEdgeRail(x = 180f, y = 120f, width = 360f, height = 240f, rightRailPx = 36f, verticalEdgePx = 18f))
    }

    @Test
    fun activeConferencingMeetingsAndMediaQuickResumeSurfaceReliablyInSmartspace() {
        // Webex active meeting on a foreground_service channel without CATEGORY_CALL must still be captured
        assertTrue(
            OrbitNotificationListener.isActiveMeetingOrCallNotification(
                packageName = "com.cisco.wx2.android",
                category = "service",
                channelId = "webex_meeting_foreground_service",
                template = "",
                title = "Design Review",
                text = "Tap to return to meeting"
            )
        )
        assertTrue(
            OrbitNotificationListener.isLiveActivityNotification(
                packageName = "com.cisco.wx2.android",
                category = "service",
                channelId = "webex_meeting_foreground_service",
                template = "",
                title = "Design Review",
                text = "Tap to return to meeting",
                flags = 0,
                shortCriticalText = null
            )
        )
        // CallStyle ongoing notification from any non-system app is captured
        assertTrue(
            OrbitNotificationListener.isActiveMeetingOrCallNotification(
                packageName = "us.zoom.videomeetings",
                category = "",
                channelId = "foreground_service",
                template = "android.app.Notification\$CallStyle",
                title = "Zoom Meeting",
                text = "00:14:22"
            )
        )
        // Idle background sync or MediaStyle notifications must NOT trigger active meeting detection
        assertFalse(
            OrbitNotificationListener.isActiveMeetingOrCallNotification(
                packageName = "com.cisco.wx2.android",
                category = "service",
                channelId = "webex_sync_service",
                template = "",
                title = "Webex",
                text = "Connected"
            )
        )
        assertFalse(
            OrbitNotificationListener.isActiveMeetingOrCallNotification(
                packageName = "com.google.android.youtube",
                category = "",
                channelId = "media",
                template = "android.app.Notification\$MediaStyle",
                title = "Keynote Video",
                text = "Google"
            )
        )

        val now = 1_700_000_000_000L
        val ytMedia = MediaInfo("com.google.android.youtube", "Android Keynote", "Google", isPlaying = true, art = null)
        val webexLive = LiveActivityItem(
            key = "webex_call_1",
            packageName = "com.cisco.wx2.android",
            appLabel = "Webex",
            title = "Design Review",
            text = "Meeting in progress",
            chipText = "Return",
            postTimeMs = now,
            contentIntent = null,
            isCallOrMeeting = true
        )
        val cards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = OrbitPrefs(),
            notifSnapshot = NotificationSnapshot(liveActivities = listOf(webexLive)),
            calendarEvents = emptyList(),
            media = ytMedia,
            btDevices = emptyList()
        )
        val liveCard = cards[0] as SmartspaceCard.LiveActivityCard
        assertTrue(liveCard.isCallOrMeeting)
        assertEquals("Return", liveCard.chipText)
        assertEquals("com.cisco.wx2.android", liveCard.packageName)

        val mediaCard = cards[1] as SmartspaceCard.MediaCard
        assertEquals("com.google.android.youtube", mediaCard.packageName)
        assertTrue(mediaCard.isPlaying)

        // Case-insensitive conferencing lookup matches both "com.Slack" and "com.slack"
        assertTrue(OrbitNotificationListener.isConferencingPackage("com.Slack"))
        assertTrue(OrbitNotificationListener.isConferencingPackage("com.slack"))
        assertTrue(
            OrbitNotificationListener.isActiveMeetingOrCallNotification(
                packageName = "com.slack",
                category = "service",
                channelId = "huddle_channel",
                template = "",
                title = "Engineering Huddle",
                text = "3 people"
            )
        )

        // Newly arrived playing YouTube MediaCard surfaces at index 0 over an older manual selection
        val bt = SmartspaceCard.BtBatteryCard("Pixel Buds", 85)
        assertEquals(
            0,
            SmartspaceSelection.resolveIndex(
                previousCard = bt,
                newCards = listOf(mediaCard, bt),
                userManuallySelected = true,
                previousCardIds = setOf(bt.id),
                previousMediaPlaying = false
            )
        )

        // Resuming a previously paused MediaCard (already in previousCardIds) also promotes to index 0
        assertEquals(
            0,
            SmartspaceSelection.resolveIndex(
                previousCard = bt,
                newCards = listOf(mediaCard, bt),
                userManuallySelected = true,
                previousCardIds = setOf(mediaCard.id, bt.id),
                previousMediaPlaying = false
            )
        )

        // While already playing, track updates must NOT snap back after the user manually swiped away
        assertEquals(
            1,
            SmartspaceSelection.resolveIndex(
                previousCard = bt,
                newCards = listOf(mediaCard.copy(title = "Next Video"), bt),
                userManuallySelected = true,
                previousCardIds = setOf(mediaCard.id, bt.id),
                previousMediaPlaying = true
            )
        )
    }

    @Test
    fun dismissingLaterSmartspaceCardKeepsStackPositionInsteadOfResettingToFirst() {
        val c0 = SmartspaceCard.LiveNotificationCard("k0", "com.app0", "App0", "T0", "M0")
        val c1 = SmartspaceCard.LiveNotificationCard("k1", "com.app1", "App1", "T1", "M1")
        val c2 = SmartspaceCard.LiveNotificationCard("k2", "com.app2", "App2", "T2", "M2")
        val c3 = SmartspaceCard.BtBatteryCard("Pixel Buds", 85)
        val allIds = setOf(c0.id, c1.id, c2.id, c3.id)

        // Dismissing middle card c1 (index 1) lands directly on c2 (index 1), NOT back on c0
        assertEquals(
            1,
            SmartspaceSelection.resolveIndex(
                previousCard = c1,
                newCards = listOf(c0, c2, c3),
                userManuallySelected = true,
                previousCardIds = allIds,
                previousIndex = 1
            )
        )

        // Dismissing last card c3 (index 3) clamps to the new last card c2 (index 2), NOT back on c0
        assertEquals(
            2,
            SmartspaceSelection.resolveIndex(
                previousCard = c3,
                newCards = listOf(c0, c1, c2),
                userManuallySelected = true,
                previousCardIds = allIds,
                previousIndex = 3
            )
        )
    }

    @Test
    fun freshOtpEmailPromotesToLeadAndRankOneThenDemotesAfterWindow() {
        val now = 1_800_000_000_000L
        val prefs = OrbitPrefs()
        val olderImportantEmail = ActiveNotificationItem(
            key = "gmail_1",
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            title = "Alex",
            text = "Weekly sync notes",
            postTimeMs = now - 20_000L,
            contentIntent = null,
            priority = NotificationPriority.COMMUNICATION
        )
        val freshOtpEmail = ActiveNotificationItem(
            key = "gmail_otp",
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            title = "Notion",
            text = "Sign in to Notion",
            postTimeMs = now - 60_000L,
            contentIntent = null,
            priority = NotificationPriority.NORMAL,
            otpCode = "482910",
            expandedText = "Sign in to Notion\nYour code is 482910"
        )
        val snapshot = NotificationSnapshot(notifications = listOf(olderImportantEmail, freshOtpEmail))
        val media = MediaInfo(title = "Track", artist = "Artist", isPlaying = true, packageName = "com.music")

        // While fresh (1m old <= 10m), OTP email becomes Gmail's lead and ranks above MediaCard (rank 1 vs 2)
        val freshCards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = snapshot,
            calendarEvents = emptyList(),
            media = media,
            btDevices = emptyList()
        )
        val otpCard = freshCards.first() as SmartspaceCard.LiveNotificationCard
        assertEquals("482910", otpCard.otpCode)
        assertTrue(otpCard.isFreshOtp)
        assertEquals(1, otpCard.priorityRank)
        assertEquals(1, otpCard.extraCount)
        assertTrue(freshCards[1] is SmartspaceCard.MediaCard)

        // Boundary scheduler schedules wakeup right when the 10-minute OTP boost expires
        val expectedExpiry = freshOtpEmail.postTimeMs + SmartspacePrioritizer.OTP_URGENT_WINDOW_MS + 1L
        val wakeup = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = snapshot,
            calendarEvents = emptyList()
        )
        assertEquals(expectedExpiry, wakeup)

        // After 10 minutes, OTP boost expires: card demotes below MediaCard (rank 3)
        val afterExpiryCards = SmartspacePrioritizer.buildCards(
            nowMs = expectedExpiry,
            prefs = prefs,
            notifSnapshot = snapshot,
            calendarEvents = emptyList(),
            media = media,
            btDevices = emptyList()
        )
        assertTrue(afterExpiryCards.first() is SmartspaceCard.MediaCard)
        val demotedGmail = afterExpiryCards.filterIsInstance<SmartspaceCard.LiveNotificationCard>().single()
        assertFalse(demotedGmail.isFreshOtp)
        assertEquals(3, demotedGmail.priorityRank)

        // SmartspaceSelection surfaces newly arrived fresh OTP even if Gmail already had an older card
        val weather = SmartspaceCard.WeatherCard("SF", "68°F", "Clear", "", now)
        val oldGmail = SmartspaceCard.LiveNotificationCard("gmail_1", "com.google.android.gm", "Gmail", "Alex", "Notes")
        assertEquals(
            0,
            SmartspaceSelection.resolveIndex(
                previousCard = weather,
                newCards = listOf(otpCard, weather),
                userManuallySelected = true,
                previousCardIds = setOf(oldGmail.id, weather.id)
            )
        )
        // Once user manually swipes away from the fresh OTP card, stay on their chosen card
        assertEquals(
            1,
            SmartspaceSelection.resolveIndex(
                previousCard = weather,
                newCards = listOf(otpCard, weather),
                userManuallySelected = true,
                previousCardIds = setOf(otpCard.id, weather.id)
            )
        )

        // Expansion overlay curator puts the fresh NORMAL OTP email at the top ahead of COMMUNICATION
        val curatedFresh = com.orbit.launcher.smartspace.SmartspaceNotificationCurator.curateForPackage(
            notifications = listOf(olderImportantEmail, freshOtpEmail),
            packageName = "com.google.android.gm",
            nowMs = now
        )!!
        assertEquals("gmail_otp", curatedFresh.groups.first().items.first().key)

        // Once expired, expansion curator reverts to COMMUNICATION ahead of NORMAL
        val curatedExpired = com.orbit.launcher.smartspace.SmartspaceNotificationCurator.curateForPackage(
            notifications = listOf(olderImportantEmail, freshOtpEmail),
            packageName = "com.google.android.gm",
            nowMs = expectedExpiry
        )!!
        assertEquals("gmail_1", curatedExpired.groups.first().items.first().key)
    }

    @Test
    fun promoOtpsDoNotPromoteAndBoundarySchedulerSkipsHiddenAndDigestPackages() {
        val now = 1_800_000_000_000L
        val promoWithCode = ActiveNotificationItem(
            key = "promo_1",
            packageName = "com.shop.deals",
            appLabel = "Shop",
            title = "Flash Sale",
            text = "Use code 500000",
            postTimeMs = now - 30_000L,
            contentIntent = null,
            priority = NotificationPriority.PROMO,
            otpCode = "500000"
        )
        val hiddenOtp = ActiveNotificationItem(
            key = "hidden_otp",
            packageName = "com.vault.mail",
            appLabel = "VaultMail",
            title = "Sign in",
            text = "Code 482910",
            postTimeMs = now - 30_000L,
            contentIntent = null,
            priority = NotificationPriority.COMMUNICATION,
            otpCode = "482910"
        )
        val digestLive = LiveActivityItem(
            key = "digest_live",
            packageName = "com.digest.rides",
            appLabel = "Rides",
            title = "Driver arriving",
            text = "2 min away",
            chipText = "2m",
            postTimeMs = now - 30_000L,
            contentIntent = null,
            isOngoing = false,
            isClearable = true,
            expiresAtMs = now + 5 * 60_000L
        )
        val prefs = OrbitPrefs(
            hiddenApps = setOf("com.vault.mail/com.vault.mail.MainActivity"),
            digestOnlyPackages = setOf("com.digest.rides")
        )
        val snapshot = NotificationSnapshot(
            notifications = listOf(promoWithCode, hiddenOtp),
            liveActivities = listOf(digestLive)
        )
        val media = MediaInfo(title = "Track", artist = "Artist", isPlaying = true, packageName = "com.music")
        val cards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = snapshot,
            calendarEvents = emptyList(),
            media = media,
            btDevices = emptyList()
        )
        // Promo notification must stay at rank 3 below MediaCard (never promoted to rank 1)
        assertTrue(cards.first() is SmartspaceCard.MediaCard)
        val shopCard = cards.filterIsInstance<SmartspaceCard.LiveNotificationCard>().single()
        assertFalse(shopCard.isFreshOtp)
        assertEquals(3, shopCard.priorityRank)

        // Boundary scheduler must ignore promo OTP, hidden OTP, and digest live activity (falling back to midnight)
        val midnight = SmartspaceBoundaryScheduler.nextMidnightMs(now)
        val wakeup = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = snapshot,
            calendarEvents = emptyList()
        )
        assertEquals(midnight, wakeup)
    }
}

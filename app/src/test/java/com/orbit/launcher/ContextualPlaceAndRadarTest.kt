package com.orbit.launcher

import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.PlaceBranchPin
import com.orbit.launcher.core.PlaceCardActionType
import com.orbit.launcher.screenshot.FreshScreenshotItem
import com.orbit.launcher.screenshot.ScreenshotRadarSource
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.AudioOutputSnapshot
import com.orbit.launcher.smartspace.AudioRouteKind
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.GhostActionEngine
import com.orbit.launcher.smartspace.GhostContextKind
import com.orbit.launcher.smartspace.InstantPlaceCardEngine
import com.orbit.launcher.smartspace.MediaInfo
import com.orbit.launcher.smartspace.NavigationDestinationMemory
import com.orbit.launcher.smartspace.NearbyBrandHit
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.PassImageCropper
import com.orbit.launcher.smartspace.PassiveLocationFix
import com.orbit.launcher.smartspace.PickupCodeRadarEngine
import com.orbit.launcher.smartspace.PlaceMatchReason
import com.orbit.launcher.smartspace.SmartspaceBoundaryScheduler
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextualPlaceAndRadarTest {

    private fun notif(
        key: String,
        pkg: String,
        label: String,
        title: String,
        text: String,
        postTimeMs: Long
    ): ActiveNotificationItem = ActiveNotificationItem(
        key = key,
        packageName = pkg,
        appLabel = label,
        title = title,
        text = text,
        postTimeMs = postTimeMs,
        contentIntent = null,
        autoCancel = true,
        isClearable = true,
        priority = NotificationPriority.NORMAL
    )

    @Test
    fun instantPlaceCard_haversineAndClosestWithinRadiusAndStaleRejection() {
        val now = 10_000_000L
        // NYC Times Square vs ~111m north vs ~2.5km away
        val costco = InstantPlaceCard(
            id = "costco",
            name = "Costco Wholesale",
            latitude = 40.7580,
            longitude = -73.9855,
            radiusMeters = 1000,
            actionType = PlaceCardActionType.APP,
            targetPackage = "com.costco.app.android"
        )
        val acePickleball = InstantPlaceCard(
            id = "ace",
            name = "Ace Pickleball Club",
            latitude = 40.7590, // ~111m from 40.7580
            longitude = -73.9855,
            radiusMeters = 500,
            calendarKeywords = listOf("pickleball", "ace"),
            actionType = PlaceCardActionType.QR_TEXT,
            qrContent = "ACE-MEMBER-99"
        )

        val dist = InstantPlaceCardEngine.haversineMeters(40.7580, -73.9855, 40.7590, -73.9855)
        assertTrue(dist in 90.0..130.0)

        // Fresh passive fix right next to Ace Pickleball (closer than Costco)
        val freshFix = PassiveLocationFix(40.7591, -73.9855, now - 60_000L)
        val closest = InstantPlaceCardEngine.evaluate(
            cards = listOf(costco, acePickleball),
            location = freshFix,
            calendarEvents = emptyList(),
            nowMs = now
        )
        assertNotNull(closest)
        assertEquals("ace", closest?.card?.id)
        assertEquals(PlaceMatchReason.NEARBY, closest?.reason)

        // Dismissing ace surfaces costco instead
        val second = InstantPlaceCardEngine.evaluate(
            cards = listOf(costco, acePickleball),
            location = freshFix,
            calendarEvents = emptyList(),
            nowMs = now,
            dismissedCardIds = setOf("ace")
        )
        assertEquals("costco", second?.card?.id)

        // Stale location (> 20m old) should be ignored completely
        val staleFix = PassiveLocationFix(40.7591, -73.9855, now - InstantPlaceCardEngine.MAX_LOCATION_AGE_MS - 1_000L)
        assertNull(
            InstantPlaceCardEngine.evaluate(
                cards = listOf(costco, acePickleball),
                location = staleFix,
                calendarEvents = emptyList(),
                nowMs = now
            )
        )
    }

    @Test
    fun instantPlaceCard_calendarFallbackAndNearbyPriority() {
        val now = 20_000_000L
        val ace = InstantPlaceCard(
            id = "ace",
            name = "Ace Pickleball Club",
            latitude = 40.7580,
            longitude = -73.9855,
            radiusMeters = 500,
            calendarKeywords = listOf("pickleball")
        )
        val gym = InstantPlaceCard(
            id = "gym",
            name = "Equinox Gym",
            actionType = PlaceCardActionType.QR_TEXT,
            qrContent = "EQ-123"
        )
        val events = listOf(
            CalendarEventItem(
                eventId = 1L,
                title = "Doubles session",
                startMs = now + 15 * 60_000L,
                endMs = now + 75 * 60_000L,
                location = "Ace Pickleball Club",
                meetingLink = null
            ),
            CalendarEventItem(
                eventId = 2L,
                title = "Equinox Gym workout",
                startMs = now + 10 * 60_000L,
                endMs = now + 70 * 60_000L,
                location = null,
                meetingLink = null
            )
        )

        // Calendar-only match when no passive location available
        val calMatch = InstantPlaceCardEngine.evaluate(
            cards = listOf(ace, gym),
            location = null,
            calendarEvents = events,
            nowMs = now
        )
        assertEquals("ace", calMatch?.card?.id)
        assertEquals(PlaceMatchReason.CALENDAR_EVENT, calMatch?.reason)

        // Name-fallback match without explicit keywords
        val nameFallback = InstantPlaceCardEngine.evaluate(
            cards = listOf(gym),
            location = null,
            calendarEvents = events,
            nowMs = now
        )
        assertEquals("gym", nameFallback?.card?.id)

        // Physical location overrides Calendar match
        val locNearCostco = PassiveLocationFix(41.0, -74.0, now - 5_000L)
        val costco = InstantPlaceCard(
            id = "costco",
            name = "Costco",
            latitude = 41.0,
            longitude = -74.0,
            radiusMeters = 1000
        )
        val nearbyWins = InstantPlaceCardEngine.evaluate(
            cards = listOf(ace, costco),
            location = locNearCostco,
            calendarEvents = events,
            nowMs = now
        )
        assertEquals("costco", nearbyWins?.card?.id)
        assertEquals(PlaceMatchReason.NEARBY, nearbyWins?.reason)
    }

    @Test
    fun pickupCodeRadar_extractsLockerPickupGateAndFiltersOtpPromoHidden() {
        val now = 50_000_000L
        val hidden = setOf("com.secret.app")
        val items = listOf(
            notif("locker1", "com.amazon.mShop", "Amazon", "Package at Hub", "Use locker code: 748291 to open", now - 30_000L),
            notif("target1", "com.target.ui", "Target", "Order is ready", "Your Drive Up order #88291 is ready for pickup", now - 40_000L),
            notif("gate1", "com.delta.mobile.android", "Delta", "Flight DL402", "Now boarding at Gate B14", now - 50_000L),
            notif("otp1", "com.bank", "Bank", "Verification code", "Your 2FA verification code is 992011", now - 1_000L),
            notif("promo1", "com.shop", "Shop", "Flash sale 50% off!", "Use promo code SAVE50 order ready", now - 500L),
            notif("secret1", "com.secret.app", "Secret", "Locker ready", "Locker code 112233", now - 100L),
            notif("expired1", "com.amazon.mShop", "Amazon", "Old Locker", "Locker code 445566", now - PickupCodeRadarEngine.TTL_MS - 5_000L)
        )

        // Fresh locker wins (otp1, promo1, secret1, expired1 are ignored)
        val first = PickupCodeRadarEngine.extract(items, hidden, now)
        assertNotNull(first)
        assertEquals("748291", first?.code)
        assertEquals("Locker Code", first?.kindLabel)

        // Dismiss locker1 -> pickup #88291 wins
        val second = PickupCodeRadarEngine.extract(items, hidden, now, dismissedKeys = setOf("locker1"))
        assertEquals("88291", second?.code)
        assertEquals("Pickup #", second?.kindLabel)

        // Dismiss target1 too -> gate B14 wins
        val third = PickupCodeRadarEngine.extract(items, hidden, now, dismissedKeys = setOf("locker1", "target1"))
        assertEquals("B14", third?.code)
        assertEquals("Gate", third?.kindLabel)

        // Expired only returns null
        assertNull(PickupCodeRadarEngine.extract(listOf(items.last()), hidden, now))
    }

    @Test
    fun ghostActionEngine_handlesTravelAudioWorkFocusAndSuppressesCarOrPlayingMedia() {
        val now = 100_000_000L
        val prefs = OrbitPrefs(ghostActionsEnabled = true, parkedCarDeviceName = "Hyundai Tucson")
        val boardingCard = InstantPlaceCard(
            id = "delta_pass",
            name = "Delta Boarding Pass",
            calendarKeywords = listOf("flight", "dl402"),
            actionType = PlaceCardActionType.QR_TEXT,
            qrContent = "M1DOE/JOHN"
        )
        val flightEvent = CalendarEventItem(
            eventId = 77L,
            title = "Flight DL402 to SFO",
            startMs = now + 90 * 60_000L,
            endMs = now + 240 * 60_000L,
            location = "Terminal 2",
            meetingLink = null
        )

        // 1. Travel event with linked pass
        val travelWithPass = GhostActionEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            calendarEvents = listOf(flightEvent),
            placeCards = listOf(boardingCard),
            audioOutput = AudioOutputSnapshot(activeDeviceName = "Phone", activeKind = AudioRouteKind.PHONE),
            media = null,
            effectiveFocusMode = FocusMode.ALL
        )
        assertEquals(GhostContextKind.TRAVEL_EVENT, travelWithPass?.kind)
        assertEquals("delta_pass", travelWithPass?.linkedPlaceCardId)
        assertEquals("Open Pass", travelWithPass?.primaryLabel)

        // 2. Travel event without linked pass -> Open Event fallback
        val travelNoPass = GhostActionEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            calendarEvents = listOf(flightEvent),
            placeCards = emptyList(),
            audioOutput = AudioOutputSnapshot(),
            media = null,
            effectiveFocusMode = FocusMode.ALL
        )
        assertEquals("Open Event", travelNoPass?.primaryLabel)
        assertEquals(77L, travelNoPass?.eventId)

        // 3. Headphones connected with no media -> Audio Connected
        val audioGhost = GhostActionEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            calendarEvents = emptyList(),
            placeCards = emptyList(),
            audioOutput = AudioOutputSnapshot(activeDeviceName = "Pixel Buds Pro", activeKind = AudioRouteKind.BLUETOOTH_AUDIO),
            media = null,
            effectiveFocusMode = FocusMode.ALL
        )
        assertEquals(GhostContextKind.AUDIO_CONNECTED, audioGhost?.kind)
        assertEquals("Pixel Buds Pro", audioGhost?.subtitle)

        // Suppressed when media is already playing or connected to car BT
        assertNull(
            GhostActionEngine.evaluate(
                prefs = prefs,
                nowMs = now,
                calendarEvents = emptyList(),
                placeCards = emptyList(),
                audioOutput = AudioOutputSnapshot(activeDeviceName = "Pixel Buds Pro", activeKind = AudioRouteKind.BLUETOOTH_AUDIO),
                media = MediaInfo("com.spotify", "Song", "Artist", true),
                effectiveFocusMode = FocusMode.ALL
            )
        )
        assertNull(
            GhostActionEngine.evaluate(
                prefs = prefs,
                nowMs = now,
                calendarEvents = emptyList(),
                placeCards = emptyList(),
                audioOutput = AudioOutputSnapshot(activeDeviceName = "Hyundai Tucson", activeKind = AudioRouteKind.BLUETOOTH_AUDIO),
                media = null,
                effectiveFocusMode = FocusMode.ALL
            )
        )

        // 4. Work Focus active
        val workGhost = GhostActionEngine.evaluate(
            prefs = prefs,
            nowMs = now,
            calendarEvents = emptyList(),
            placeCards = emptyList(),
            audioOutput = AudioOutputSnapshot(),
            media = null,
            effectiveFocusMode = FocusMode.WORK
        )
        assertEquals(GhostContextKind.WORK_FOCUS, workGhost?.kind)

        // Dismissed ghost stays hidden
        assertNull(
            GhostActionEngine.evaluate(
                prefs = prefs,
                nowMs = now,
                calendarEvents = emptyList(),
                placeCards = emptyList(),
                audioOutput = AudioOutputSnapshot(),
                media = null,
                effectiveFocusMode = FocusMode.WORK,
                dismissedIds = setOf("work_focus")
            )
        )
    }

    @Test
    fun smartspacePrioritizerAndBoundaryScheduler_emitContextualCardsAndScheduleBoundaries() {
        com.orbit.launcher.core.OrbitCapabilities.overrideForTests(sideloadEnabled = true)
        try {
            val now = 200_000_000L
            val prefs = OrbitPrefs(
                instantPlaceCardsEnabled = true,
                pickupRadarEnabled = true,
                screenshotRadarEnabled = true,
                ghostActionsEnabled = true,
                smartspaceShowNotifications = true
            )
            val place = InstantPlaceCard(
                id = "costco",
                name = "Costco",
                latitude = 40.0,
                longitude = -74.0,
                radiusMeters = 1000
            )
            val pickupNotif = notif("hub1", "com.amazon.mShop", "Amazon", "Delivered", "Hub code: 551200", now - 60_000L)
            val screenshot = FreshScreenshotItem(42L, "content://media/external/images/media/42", "Screenshot_1.png", now - 20_000L)
            val audioOut = AudioOutputSnapshot("Sony XM5", AudioRouteKind.BLUETOOTH_AUDIO)

            val cards = SmartspacePrioritizer.buildCards(
                nowMs = now,
                prefs = prefs,
                notifSnapshot = NotificationSnapshot(notifications = listOf(pickupNotif)),
                calendarEvents = emptyList(),
                media = null,
                btDevices = emptyList(),
                audioOutput = audioOut,
                placeCards = listOf(place),
                passiveLocation = PassiveLocationFix(40.0, -74.0, now - 10_000L),
                freshScreenshot = screenshot
            )

            assertTrue(cards.any { it is SmartspaceCard.PlacePassCard })
            assertTrue(cards.any { it is SmartspaceCard.PickupCodeCard })
            assertTrue(cards.any { it is SmartspaceCard.ScreenshotRadarCard })
            assertTrue(cards.any { it is SmartspaceCard.GhostActionCard })

            // Boundary scheduler chooses screenshot expiry when it's earliest
            val nextWake = SmartspaceBoundaryScheduler.nextWakeupMs(
                nowMs = now,
                prefs = prefs,
                notifSnapshot = NotificationSnapshot(),
                calendarEvents = emptyList(),
                placeCards = listOf(place),
                freshScreenshot = screenshot
            )
            val expectedShotExp = screenshot.capturedAtMs + (ScreenshotRadarSource.MAX_AGE_SEC * 1000L) + 1L
            assertEquals(expectedShotExp, nextWake)
        } finally {
            com.orbit.launcher.core.OrbitCapabilities.resetForTests()
        }
    }

    @Test
    fun backupManager_roundTripsAndSanitizesPlaceCards() {
        val rawCards = listOf(
            InstantPlaceCard(
                id = "c1",
                name = "  Costco  ",
                subtitle = "  Warehouse  ",
                latitude = 40.75,
                longitude = -73.98,
                radiusMeters = 999_999,
                calendarKeywords = listOf("costco", "  ", "costco"),
                actionType = PlaceCardActionType.PASS_IMAGE,
                passImageFileName = "secret_local.jpg"
            ),
            InstantPlaceCard(
                id = "blank",
                name = "   "
            )
        )
        val encoded = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(),
            layout = OrbitLayout(),
            notes = emptyList(),
            placeCards = rawCards
        )
        val decoded = OrbitBackupManager.decodeBackup(encoded)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.placeCards.size)
        val restored = decoded.placeCards.first()
        assertEquals("Costco", restored.name)
        assertEquals("Warehouse", restored.subtitle)
        assertEquals(5000, restored.radiusMeters)
        assertEquals(listOf("costco"), restored.calendarKeywords)
        assertNull(restored.passImageFileName)
    }

    @Test
    fun instantPlaceCard_parsesGoogleMapsUrlsGeoUrisAndPlainCoordinates() {
        // !3d...!4d... pin takes precedence over @viewport coords and extracts place label
        val fullPlaceUrl =
            "https://www.google.com/maps/place/Costco+Wholesale/@30.2500,-97.7500,15z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d30.2672!4d-97.7431!16s"
        val pinParsed = InstantPlaceCardEngine.parseCoordinatesOrMapsUrl(fullPlaceUrl)
        assertNotNull(pinParsed)
        assertEquals(30.2672, pinParsed!!.latitude, 0.0001)
        assertEquals(-97.7431, pinParsed.longitude, 0.0001)
        assertEquals("Costco Wholesale", pinParsed.label)

        // @lat,lon URL fallback
        val atParsed = InstantPlaceCardEngine.parseCoordinatesOrMapsUrl(
            "https://www.google.com/maps/@40.7580,-73.9855,17z"
        )
        assertEquals(40.7580, atParsed!!.latitude, 0.0001)
        assertEquals(-73.9855, atParsed.longitude, 0.0001)

        // ?q= and geo: URI
        val qParsed = InstantPlaceCardEngine.parseCoordinatesOrMapsUrl("https://maps.google.com/?q=37.7749,-122.4194")
        assertEquals(37.7749, qParsed!!.latitude, 0.0001)
        assertEquals(-122.4194, qParsed.longitude, 0.0001)

        val geoParsed = InstantPlaceCardEngine.parseCoordinatesOrMapsUrl("geo:51.5074,-0.1278")
        assertEquals(51.5074, geoParsed!!.latitude, 0.0001)
        assertEquals(-0.1278, geoParsed.longitude, 0.0001)

        // Plain coordinates
        val plain = InstantPlaceCardEngine.parseCoordinatesOrMapsUrl("  34.0522 , -118.2437 ")
        assertEquals(34.0522, plain!!.latitude, 0.0001)
        assertEquals(-118.2437, plain.longitude, 0.0001)

        // Out-of-range rejected
        assertNull(InstantPlaceCardEngine.parseCoordinatesOrMapsUrl("91.0, -73.0"))
        assertNull(InstantPlaceCardEngine.parseCoordinatesOrMapsUrl("40.0, 181.0"))

        // Short Google Maps URLs & /maps/place/ name extraction
        assertTrue(InstantPlaceCardEngine.isShortMapsUrl("Costco https://maps.app.goo.gl/abcXYZ123"))
        assertTrue(InstantPlaceCardEngine.isShortMapsUrl("https://goo.gl/maps/xyz"))
        assertFalse(InstantPlaceCardEngine.isShortMapsUrl("Costco Wholesale Austin TX"))
        assertEquals(
            "Ace Pickleball Club",
            InstantPlaceCardEngine.extractPlaceNameFromMapsUrl(
                "https://www.google.com/maps/place/Ace+Pickleball+Club/data=!3m1"
            )
        )
    }

    @Test
    fun instantPlaceCard_threeLayerWaterfallMultiBranchNavMemoryOverpassAndBackup() {
        val now = 300_000_000L
        val costco = InstantPlaceCard(
            id = "costco",
            name = "Costco Wholesale",
            latitude = 30.2672,
            longitude = -97.7431,
            radiusMeters = 500,
            calendarKeywords = listOf("costco"),
            extraPins = listOf(
                PlaceBranchPin(30.4500, -97.7900, "Cedar Park"),
                PlaceBranchPin(999.0, -97.0, "Invalid")
            ),
            matchAnyBranchOnline = true
        )
        val gym = InstantPlaceCard(
            id = "gym",
            name = "Ace Pickleball",
            calendarKeywords = listOf("pickleball")
        )
        val nav = NavigationDestinationMemory("Costco Wholesale 12 min", now - 5 * 60_000L)
        val cal = listOf(
            CalendarEventItem(9L, "Pickleball match", now + 10 * 60_000L, now + 60 * 60_000L, null, null)
        )
        val brandHit = NearbyBrandHit("costco", "Costco Gasoline", 120, now - 10_000L, 30.50, -97.80)

        // Layer 1: Saved secondary branch pin (Cedar Park) wins over Nav/Calendar/Brand
        val nearCedarPark = PassiveLocationFix(30.4502, -97.7901, now - 10_000L)
        val layer1 = InstantPlaceCardEngine.evaluate(
            cards = listOf(costco, gym),
            location = nearCedarPark,
            calendarEvents = cal,
            nowMs = now,
            navMemory = nav,
            nearbyBrandHit = brandHit
        )
        assertEquals(PlaceMatchReason.NEARBY, layer1?.reason)
        assertEquals("Cedar Park", layer1?.matchedBranchLabel)

        // Layer 2: Navigation destination memory wins over Calendar and Brand hit
        val layer2 = InstantPlaceCardEngine.evaluate(
            cards = listOf(costco, gym),
            location = null,
            calendarEvents = cal,
            nowMs = now,
            navMemory = nav,
            nearbyBrandHit = brandHit
        )
        assertEquals(PlaceMatchReason.NAVIGATED_TO, layer2?.reason)
        assertEquals("costco", layer2?.card?.id)

        // Expired Nav (>45m) falls through to Layer 3 (Calendar)
        val staleNav = NavigationDestinationMemory("Costco", now - InstantPlaceCardEngine.NAV_MEMORY_TTL_MS - 1_000L)
        val layer3 = InstantPlaceCardEngine.evaluate(
            cards = listOf(costco, gym),
            location = null,
            calendarEvents = cal,
            nowMs = now,
            navMemory = staleNav,
            nearbyBrandHit = brandHit
        )
        assertEquals(PlaceMatchReason.CALENDAR_EVENT, layer3?.reason)
        assertEquals("gym", layer3?.card?.id)

        // Layer 4: On-Unlock Overpass brand hit matches when offline layers don't match
        val layer4 = InstantPlaceCardEngine.evaluate(
            cards = listOf(costco, gym),
            location = null,
            calendarEvents = emptyList(),
            nowMs = now,
            navMemory = staleNav,
            nearbyBrandHit = brandHit
        )
        assertEquals(PlaceMatchReason.ANY_BRANCH_NEARBY, layer4?.reason)
        assertEquals("Costco Gasoline", layer4?.matchedBranchLabel)

        // Overpass throttle: same spot within 30m skips; >=400m or >=30m runs
        val origin = PassiveLocationFix(30.4500, -97.7900, now)
        val nearbySpot = PassiveLocationFix(30.4505, -97.7900, now + 60_000L) // ~55m away
        val farSpot = PassiveLocationFix(30.4560, -97.7900, now + 60_000L) // ~667m away
        assertFalse(InstantPlaceCardEngine.shouldRunOnlineBrandCheck(origin, nearbySpot, now + 60_000L))
        assertTrue(InstantPlaceCardEngine.shouldRunOnlineBrandCheck(origin, farSpot, now + 60_000L))
        assertTrue(
            InstantPlaceCardEngine.shouldRunOnlineBrandCheck(
                origin,
                nearbySpot,
                now + InstantPlaceCardEngine.BRAND_CHECK_TTL_MS + 1_000L
            )
        )

        // Overpass JSON parsing handles nodes and way centers
        val overpassJson = """
            {
              "elements": [
                {"type":"node","lat":30.4510,"lon":-97.7910,"tags":{"name":"Other Store"}},
                {"type":"way","center":{"lat":30.4503,"lon":-97.7902},"tags":{"name":"Costco Wholesale"}}
              ]
            }
        """.trimIndent()
        val parsed = InstantPlaceCardEngine.parseOverpassBrandMatch(
            responseJson = overpassJson,
            cards = listOf(costco, gym),
            originLat = 30.4500,
            originLon = -97.7900,
            nowMs = now
        )
        assertNotNull(parsed)
        assertEquals("costco", parsed?.cardId)
        assertEquals("Costco Wholesale", parsed?.matchedPoiName)

        // Backup preserves extraPins (filtering invalid coords) and matchAnyBranchOnline
        val encoded = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(),
            layout = OrbitLayout(),
            notes = emptyList(),
            placeCards = listOf(costco)
        )
        val decoded = OrbitBackupManager.decodeBackup(encoded)!!.placeCards.single()
        assertTrue(decoded.matchAnyBranchOnline)
        assertEquals(1, decoded.extraPins.size)
        assertEquals("Cedar Park", decoded.extraPins.single().label)
    }

    @Test
    fun quickSavePlaceHelpers_findBuildAppendAndBackupShortcutRoundTrip() {
        val now = 200_000_000L
        val fix = PassiveLocationFix(30.2672, -97.7431, now)

        // 1. buildQuickSaveCard sets radius by fine vs coarse permission and shortcut/pass fields
        val shortcutCard = InstantPlaceCardEngine.buildQuickSaveCard(
            id = "costco_sc",
            name = "Costco",
            location = fix,
            hasFineLocation = true,
            actionType = PlaceCardActionType.APP,
            targetPackage = "com.costco.app.android",
            targetShortcutId = "membership_card",
            targetShortcutLabel = "Membership Card",
            matchAnyBranchOnline = true
        )
        assertEquals(350, shortcutCard.radiusMeters)
        assertEquals("membership_card", shortcutCard.targetShortcutId)
        assertEquals("Membership Card", shortcutCard.targetShortcutLabel)
        assertEquals(30.2672, shortcutCard.latitude!!, 0.0001)
        assertEquals(-97.7431, shortcutCard.longitude!!, 0.0001)

        val passCard = InstantPlaceCardEngine.buildQuickSaveCard(
            id = "ace_pass",
            name = "Ace Pickleball",
            location = fix,
            hasFineLocation = false,
            actionType = PlaceCardActionType.PASS_IMAGE,
            targetPackage = "com.ace.app",
            passImageFileName = "pass_ace_pass.jpg"
        )
        assertEquals(1500, passCard.radiusMeters)
        assertEquals(PlaceCardActionType.PASS_IMAGE, passCard.actionType)
        assertEquals("pass_ace_pass.jpg", passCard.passImageFileName)

        // 2. findExistingCardForQuickSave matches by package or name
        val existingList = listOf(shortcutCard, passCard)
        assertEquals(
            "costco_sc",
            InstantPlaceCardEngine.findExistingCardForQuickSave(existingList, "com.costco.app.android", "Other Name")?.id
        )
        assertEquals(
            "ace_pass",
            InstantPlaceCardEngine.findExistingCardForQuickSave(existingList, "com.unknown.pkg", "ace pickleball")?.id
        )
        assertNull(
            InstantPlaceCardEngine.findExistingCardForQuickSave(existingList, "com.other.pkg", "Target")
        )

        // 3. appendBranchPinIfDistinct adds distinct pin, rejects nearby (<100m), caps at 10
        val sameSpotIgnored = InstantPlaceCardEngine.appendBranchPinIfDistinct(
            existing = shortcutCard,
            lat = 30.2674, // ~22m north
            lon = -97.7431
        )
        assertEquals(0, sameSpotIgnored.extraPins.size)

        val secondBranchAdded = InstantPlaceCardEngine.appendBranchPinIfDistinct(
            existing = shortcutCard,
            lat = 30.3500, // ~9km away
            lon = -97.7500,
            label = "Arboretum"
        )
        assertEquals(1, secondBranchAdded.extraPins.size)
        assertEquals("Arboretum", secondBranchAdded.extraPins.single().label)

        // Duplicate near existing extra pin is also ignored
        val duplicateExtraIgnored = InstantPlaceCardEngine.appendBranchPinIfDistinct(
            existing = secondBranchAdded,
            lat = 30.3502,
            lon = -97.7500
        )
        assertEquals(1, duplicateExtraIgnored.extraPins.size)

        // Cap at 10 extra pins
        var capped = shortcutCard
        for (i in 1..15) {
            capped = InstantPlaceCardEngine.appendBranchPinIfDistinct(
                existing = capped,
                lat = 30.30 + (i * 0.05),
                lon = -97.80,
                label = "Branch $i"
            )
        }
        assertEquals(10, capped.extraPins.size)

        // 4. Backup round-trip preserves targetShortcutId & targetShortcutLabel
        val encoded = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(),
            layout = OrbitLayout(),
            notes = emptyList(),
            placeCards = listOf(shortcutCard)
        )
        val decoded = OrbitBackupManager.decodeBackup(encoded)!!.placeCards.single()
        assertEquals("membership_card", decoded.targetShortcutId)
        assertEquals("Membership Card", decoded.targetShortcutLabel)
    }

    @Test
    fun navigationMemoryThrottle_skipsFrequentSameTitleAndAllowsNewOrExpiredUpdates() {
        val now = 500_000L
        // First update always allowed
        assertTrue(
            com.orbit.launcher.smartspace.OrbitNotificationListener.shouldRecordNavMemoryUpdate(
                prevTitle = "",
                newTitle = "Costco Wholesale",
                prevCapturedAtMs = 0L,
                nowMs = now
            )
        )
        // Unchanged title within 20s throttle window is skipped
        assertFalse(
            com.orbit.launcher.smartspace.OrbitNotificationListener.shouldRecordNavMemoryUpdate(
                prevTitle = "Costco Wholesale",
                newTitle = "costco wholesale",
                prevCapturedAtMs = now - 5_000L,
                nowMs = now
            )
        )
        // Changed destination title within 20s is allowed immediately
        assertTrue(
            com.orbit.launcher.smartspace.OrbitNotificationListener.shouldRecordNavMemoryUpdate(
                prevTitle = "Costco Wholesale",
                newTitle = "Trader Joe's",
                prevCapturedAtMs = now - 5_000L,
                nowMs = now
            )
        )
        // Same title after 20s throttle expires is allowed
        assertTrue(
            com.orbit.launcher.smartspace.OrbitNotificationListener.shouldRecordNavMemoryUpdate(
                prevTitle = "Costco Wholesale",
                newTitle = "Costco Wholesale",
                prevCapturedAtMs = now - com.orbit.launcher.smartspace.OrbitNotificationListener.NAV_CAPTURE_THROTTLE_MS,
                nowMs = now
            )
        )
    }

    @Test
    fun passImageCropper_isolatesCenteredQrRegionAndReturnsNullForUniformImage() {
        val w = 180
        val h = 320
        val uniform = ByteArray(w * h) { 40.toByte() }
        assertNull(PassImageCropper.detectCodeRegion(uniform, w, h))

        // Dark background (~30) + tiny status bar activity + centered checkerboard QR block (x=42..138, y=100..196)
        val screen = ByteArray(w * h) { 30.toByte() }
        // Status bar text simulation in top 6% (must be skipped by ROI)
        for (y in 4 until 16) {
            for (x in 10 until 170) {
                screen[y * w + x] = if (((x / 2) + (y / 2)) % 2 == 0) 240.toByte() else 20.toByte()
            }
        }
        // Centered QR block
        val qrLeft = 42
        val qrTop = 100
        val qrRight = 138
        val qrBottom = 196
        for (y in qrTop until qrBottom) {
            for (x in qrLeft until qrRight) {
                val cell = (((x - qrLeft) / 3) + ((y - qrTop) / 3)) % 2
                screen[y * w + x] = if (cell == 0) 250.toByte() else 10.toByte()
            }
        }

        val box = PassImageCropper.detectCodeRegion(screen, w, h)
        assertNotNull("Expected PassImageCropper to detect centered QR block", box)
        assertTrue("Expected crop left near QR region (${box!!.left})", box.left <= qrLeft + 4 && box.left >= 20)
        assertTrue("Expected crop top below status bar (${box.top})", box.top >= 24 && box.top <= qrTop + 4)
        assertTrue("Expected crop right to cover QR region (${box.right})", box.right >= qrRight - 4)
        assertTrue("Expected crop bottom to cover QR region (${box.bottom})", box.bottom >= qrBottom - 4)
    }
}

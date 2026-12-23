package com.orbit.launcher.settings

import com.orbit.launcher.core.OrbitCapabilities

/**
 * Logical Settings sections mapped to stable routes and search categories.
 */
enum class SettingsCategory(val title: String, val routeKey: String) {
    APPEARANCE("Icons & Appearance", "appearance"),
    HOME_LAYOUT("Home & Layout", "layout"),
    GESTURES("Gestures & Edge Flick", "gestures"),
    SMARTSPACE("Smartspace & Feed", "smartspace"),
    FOCUS_MINDFUL("Focus & Mindful Pause", "focus"),
    PERMISSIONS("Permissions, Online & Privacy", "permissions"),
    BACKUP("Vault, Snippets & Backup", "backup"),
    POWER_TOOLS("Power Tools", "power_tools")
}

/**
 * Capability gate for declarative settings entries so Play Edition search and UI
 * automatically omit features unavailable in the active distribution.
 */
enum class SettingCapability {
    NONE,
    ACCESSIBILITY,
    SCREENSHOT_STORAGE,
    KEEP_ACTIVE,
    SIDELOAD_ANY;

    fun isAvailable(): Boolean = when (this) {
        NONE -> true
        ACCESSIBILITY -> OrbitCapabilities.canUseAccessibility
        SCREENSHOT_STORAGE -> OrbitCapabilities.canUseScreenshotStorage
        KEEP_ACTIVE -> OrbitCapabilities.canUseKeepActive
        SIDELOAD_ANY -> OrbitCapabilities.isSideloadEdition
    }
}

/**
 * Single searchable setting descriptor with category route, UI tag ID, and synonyms.
 */
data class SettingsSearchItem(
    val id: String,
    val category: SettingsCategory,
    val title: String,
    val subtitle: String,
    val keywords: List<String>,
    val capability: SettingCapability = SettingCapability.NONE
)

/**
 * Complete declarative catalog of Orbit settings controls for instant Hub search.
 */
object SettingsRegistry {

    val allItems: List<SettingsSearchItem> = listOf(
        // Appearance
        SettingsSearchItem(
            id = "appearance_icon_shape",
            category = SettingsCategory.APPEARANCE,
            title = "Material 3 Expressive Icon Shape",
            subtitle = "Circle, squircle, pebble, clover, cookie or flower icons",
            keywords = listOf("shape", "icon", "circle", "squircle", "pebble", "flower")
        ),
        SettingsSearchItem(
            id = "appearance_themed_icons",
            category = SettingsCategory.APPEARANCE,
            title = "Material You Themed Icons",
            subtitle = "Tint icons with your live wallpaper palette",
            keywords = listOf("themed", "monet", "material you", "palette", "color", "tint")
        ),
        SettingsSearchItem(
            id = "appearance_auto_monochrome",
            category = SettingsCategory.APPEARANCE,
            title = "Universal Auto-Monochrome",
            subtitle = "Extract crisp monochrome glyphs for every app icon",
            keywords = listOf("monochrome", "mono", "minimal", "grayscale", "icons")
        ),
        SettingsSearchItem(
            id = "appearance_home_labels",
            category = SettingsCategory.APPEARANCE,
            title = "Show Home App Labels",
            subtitle = "Hide or show app titles beneath Home icons",
            keywords = listOf("labels", "text", "hide labels", "clean", "minimal")
        ),
        SettingsSearchItem(
            id = "appearance_accent_palette",
            category = SettingsCategory.APPEARANCE,
            title = "Accent Palette",
            subtitle = "Use Material You wallpaper colors or choose a curated Orbit accent seed",
            keywords = listOf("accent", "color", "seed", "cobalt", "sage", "terracotta", "slate", "amethyst", "theme")
        ),
        SettingsSearchItem(
            id = "appearance_label_contrast",
            category = SettingsCategory.APPEARANCE,
            title = "Home Label Contrast",
            subtitle = "Auto-detect or force light/dark label ink over bright or dark wallpapers",
            keywords = listOf("contrast", "labels", "wallpaper", "legibility", "dark text", "light text")
        ),
        SettingsSearchItem(
            id = "appearance_dock_chip",
            category = SettingsCategory.APPEARANCE,
            title = "Dock Search Shortcut Chip",
            subtitle = "Customize Visual Search, Assistant, Voice, Song or Note chip in the Dock",
            keywords = listOf("dock", "lens", "visual", "voice", "assistant", "gemini", "search bar")
        ),
        SettingsSearchItem(
            id = "appearance_parallax",
            category = SettingsCategory.APPEARANCE,
            title = "Wallpaper Parallax & Depth",
            subtitle = "Wallpaper glide across screens & zoom depth behind sheets",
            keywords = listOf("wallpaper", "parallax", "depth", "zoom")
        ),
        SettingsSearchItem(
            id = "appearance_blur",
            category = SettingsCategory.APPEARANCE,
            title = "Frosted Glass & Blur Effects",
            subtitle = "Hardware blur & translucent surfaces across Orbit overlays",
            keywords = listOf("blur", "glass", "frosted", "transparency")
        ),
        SettingsSearchItem(
            id = "appearance_blur_style",
            category = SettingsCategory.APPEARANCE,
            title = "Surface Blur Style",
            subtitle = "Choose Auto, Hardware Blur, Frosted Scrim, or Solid Surfaces",
            keywords = listOf("blur style", "scrim", "solid", "performance", "battery", "gpu")
        ),

        // Home & Layout
        SettingsSearchItem(
            id = "layout_grid_size",
            category = SettingsCategory.HOME_LAYOUT,
            title = "Home Grid Size",
            subtitle = "Choose 4×4, 4×5, 5×4 or 5×5 icon grid",
            keywords = listOf("grid", "columns", "rows", "4x4", "5x5", "density")
        ),
        SettingsSearchItem(
            id = "layout_home_screens",
            category = SettingsCategory.HOME_LAYOUT,
            title = "Home Screens",
            subtitle = "Manage multiple Home pages and screen count",
            keywords = listOf("pages", "screens", "home pages")
        ),
        SettingsSearchItem(
            id = "layout_dock_search_pill",
            category = SettingsCategory.HOME_LAYOUT,
            title = "Bottom Search Pill",
            subtitle = "Show or hide the universal Search bar in the Dock",
            keywords = listOf("search pill", "dock", "search bar")
        ),
        SettingsSearchItem(
            id = "layout_dock_search_provider",
            category = SettingsCategory.HOME_LAYOUT,
            title = "Dock Search Provider",
            subtitle = "Choose Orbit Palette, Google, DuckDuckGo, Brave, Startpage or System Search",
            keywords = listOf("search provider", "google", "duckduckgo", "brave", "startpage", "web", "dock")
        ),
        SettingsSearchItem(
            id = "layout_recent_dock",
            category = SettingsCategory.HOME_LAYOUT,
            title = "Recent App in Dock",
            subtitle = "Suggest your most recently used app in the bottom-right slot",
            keywords = listOf("recent", "mru", "dock", "suggestion")
        ),
        SettingsSearchItem(
            id = "layout_audio_dock",
            category = SettingsCategory.HOME_LAYOUT,
            title = "Context-Aware Audio Dock",
            subtitle = "Surface your music app in Dock when Bluetooth audio connects",
            keywords = listOf("audio", "music", "bluetooth", "headphones", "dock")
        ),
        SettingsSearchItem(
            id = "layout_haptics",
            category = SettingsCategory.HOME_LAYOUT,
            title = "Haptic Feedback",
            subtitle = "Crisp tactile vibration feedback on gestures and actions",
            keywords = listOf("haptics", "vibration", "tactile")
        ),
        SettingsSearchItem(
            id = "layout_haptic_intensity",
            category = SettingsCategory.HOME_LAYOUT,
            title = "Haptic Intensity",
            subtitle = "Tune Standard, Light, or Off tactile feedback for your phone's motor",
            keywords = listOf("haptic intensity", "light", "standard", "vibration strength", "motor")
        ),

        // Gestures & Edge Flick
        SettingsSearchItem(
            id = "gestures_home_bindings",
            category = SettingsCategory.GESTURES,
            title = "Home Gesture Shortcuts",
            subtitle = "Customize swipe up/down, double-tap, two-finger & pinch gestures",
            keywords = listOf("gesture", "swipe", "double tap", "pinch", "shortcuts")
        ),
        SettingsSearchItem(
            id = "gestures_pip_guide",
            category = SettingsCategory.GESTURES,
            title = "Picture-in-Picture & Mini-Players",
            subtitle = "Android PiP settings & Smartspace quick-resume helper",
            keywords = listOf("pip", "picture in picture", "video", "youtube", "maps")
        ),
        SettingsSearchItem(
            id = "gestures_edge_flick_toggle",
            category = SettingsCategory.GESTURES,
            title = "Edge Flick Overlay",
            subtitle = "Flick from screen edge in any app for Search, OTPs & Clipboard",
            keywords = listOf("edge", "edge flick", "overlay", "panel", "drawer", "floating")
        ),
        SettingsSearchItem(
            id = "gestures_edge_side",
            category = SettingsCategory.GESTURES,
            title = "Edge Side & Position",
            subtitle = "Choose left or right edge, vertical height and opacity",
            keywords = listOf("edge side", "left", "right", "handle", "pill", "opacity")
        ),
        SettingsSearchItem(
            id = "gestures_edge_pinned_apps",
            category = SettingsCategory.GESTURES,
            title = "Pinned Quick Apps",
            subtitle = "Pin up to 5 favorite apps into Edge Flick",
            keywords = listOf("pinned", "edge apps", "quick apps")
        ),
        SettingsSearchItem(
            id = "gestures_edge_cmd_tab",
            category = SettingsCategory.GESTURES,
            title = "Flick-Up Cmd+Tab",
            subtitle = "Flick up diagonally on the Edge pill to switch to previous app",
            keywords = listOf("cmd tab", "alt tab", "switch", "previous app", "edge")
        ),
        SettingsSearchItem(
            id = "gestures_clipboard_actions",
            category = SettingsCategory.GESTURES,
            title = "Intent-Aware Clipboard Actions",
            subtitle = "Clean URLs, calc/temp conversions, Maps, Pin Cards & QR chips",
            keywords = listOf("clipboard", "pin", "floating", "qr", "clean link", "utm", "copy")
        ),

        // Smartspace & Feed
        SettingsSearchItem(
            id = "smartspace_position",
            category = SettingsCategory.SMARTSPACE,
            title = "Smartspace Position",
            subtitle = "Place Smartspace at top of Home or bottom near the Dock",
            keywords = listOf("smartspace", "position", "top", "bottom", "one handed")
        ),
        SettingsSearchItem(
            id = "smartspace_feed_page",
            category = SettingsCategory.SMARTSPACE,
            title = "Dashboard Feed Page",
            subtitle = "Swipe left from Home for Media, Agenda, Notes & Battery",
            keywords = listOf("feed", "dashboard", "notes", "minus one")
        ),
        SettingsSearchItem(
            id = "smartspace_calendar",
            category = SettingsCategory.SMARTSPACE,
            title = "Calendar Smartspace",
            subtitle = "Meeting countdowns with 1-tap Meet, Teams & Zoom Join",
            keywords = listOf("calendar", "meeting", "zoom", "teams", "meet", "agenda")
        ),
        SettingsSearchItem(
            id = "smartspace_media",
            category = SettingsCategory.SMARTSPACE,
            title = "Media & Now Playing",
            subtitle = "Active playback controls and ambient song detection when supported",
            keywords = listOf("media", "music", "spotify", "now playing")
        ),
        SettingsSearchItem(
            id = "smartspace_weather_app",
            category = SettingsCategory.SMARTSPACE,
            title = "Preferred Weather App",
            subtitle = "Choose which installed weather app opens from Smartspace",
            keywords = listOf("weather app", "forecast", "samsung weather", "breezy", "smartspace")
        ),
        SettingsSearchItem(
            id = "smartspace_notifications",
            category = SettingsCategory.SMARTSPACE,
            title = "Live Activities & Priority Alerts",
            subtitle = "OTP codes, rides, deliveries, sports & top alerts",
            keywords = listOf("otp", "code", "notifications", "live", "uber", "delivery", "flight")
        ),
        SettingsSearchItem(
            id = "smartspace_alarm",
            category = SettingsCategory.SMARTSPACE,
            title = "Next Alarm",
            subtitle = "Upcoming alarm within the next 12 hours",
            keywords = listOf("alarm", "wake", "clock")
        ),
        SettingsSearchItem(
            id = "smartspace_battery",
            category = SettingsCategory.SMARTSPACE,
            title = "Charging ETA & Bluetooth Battery",
            subtitle = "Charging completion ETA, low battery & earbuds/watch level",
            keywords = listOf("battery", "charging", "watch", "earbuds", "bluetooth")
        ),
        SettingsSearchItem(
            id = "smartspace_place_cards",
            category = SettingsCategory.SMARTSPACE,
            title = "Instant Place Cards",
            subtitle = "Surface Costco/gym memberships or passes automatically nearby",
            keywords = listOf("place", "costco", "gym", "membership", "qr", "pass", "location")
        ),
        SettingsSearchItem(
            id = "smartspace_manage_places",
            category = SettingsCategory.SMARTSPACE,
            title = "Manage Place Cards",
            subtitle = "Add or edit saved places, pins & pass images",
            keywords = listOf("manage place", "branch", "card", "pass image")
        ),
        SettingsSearchItem(
            id = "smartspace_pickup_radar",
            category = SettingsCategory.SMARTSPACE,
            title = "Pickup & Locker Code Radar",
            subtitle = "Extract Amazon locker PINs, order codes & flight gates",
            keywords = listOf("pickup", "locker", "amazon", "gate", "boarding")
        ),
        SettingsSearchItem(
            id = "smartspace_ghost_actions",
            category = SettingsCategory.SMARTSPACE,
            title = "Contextual Ghost Actions",
            subtitle = "Temporary cards for flights, headphones & Work Focus",
            keywords = listOf("ghost", "contextual", "flight", "travel")
        ),
        SettingsSearchItem(
            id = "smartspace_smart_check_in",
            category = SettingsCategory.SMARTSPACE,
            title = "Smart Check-In",
            subtitle = "High-confidence Yes/No check-ins below Smartspace",
            keywords = listOf("check in", "check-in", "smart check", "stale", "parked car", "unread", "housekeeper")
        ),
        SettingsSearchItem(
            id = "smartspace_parked_car",
            category = SettingsCategory.SMARTSPACE,
            title = "Smart Parked Car",
            subtitle = "Drop a Parked Card when Car Bluetooth disconnects",
            keywords = listOf("car", "parked", "parking", "bluetooth", "hyundai", "meter")
        ),

        // Focus & Mindful Pause
        SettingsSearchItem(
            id = "focus_mode_selector",
            category = SettingsCategory.FOCUS_MINDFUL,
            title = "Active Focus Mode",
            subtitle = "Switch All, Work, Personal, or Evening Focus filtering",
            keywords = listOf("focus", "work", "personal", "evening", "badges")
        ),
        SettingsSearchItem(
            id = "focus_mindful_apps",
            category = SettingsCategory.FOCUS_MINDFUL,
            title = "Mindful Pause Apps",
            subtitle = "2-second breathing check-in & timed unlock before opening",
            keywords = listOf("mindful", "pause", "breathing", "screen time", "timer")
        ),
        SettingsSearchItem(
            id = "focus_blurred_overlay",
            category = SettingsCategory.FOCUS_MINDFUL,
            title = "Blurred In-App Mindful Check-In",
            subtitle = "Blur timed apps when time expires using Overlay access",
            keywords = listOf("blurred", "check in", "mindful", "overlay")
        ),
        SettingsSearchItem(
            id = "focus_context_audio",
            category = SettingsCategory.FOCUS_MINDFUL,
            title = "Audio & Meeting Context Modes",
            subtitle = "Event-driven Audio Dock and calendar meeting focus",
            keywords = listOf("context", "commute", "meeting", "auto focus")
        ),
        SettingsSearchItem(
            id = "focus_wind_down",
            category = SettingsCategory.FOCUS_MINDFUL,
            title = "Night Wind-Down Mode",
            subtitle = "Schedule calm evening monochrome icons & Mindful defaults",
            keywords = listOf("wind down", "night", "bedtime", "schedule")
        ),
        SettingsSearchItem(
            id = "focus_auto_mindful",
            category = SettingsCategory.FOCUS_MINDFUL,
            title = "Smart Auto-Mindful",
            subtitle = "Auto-pause any app once you spend too much time in it today",
            keywords = listOf("auto mindful", "smart mindful", "screen time", "daily limit", "doomscroll", "mindful", "compulsive")
        ),
        SettingsSearchItem(
            id = "focus_auto_mindful_limit",
            category = SettingsCategory.FOCUS_MINDFUL,
            title = "Daily Single-App Limit",
            subtitle = "Choose how many minutes in one app today triggers Auto-Mindful",
            keywords = listOf("daily limit", "app limit", "screen time", "auto mindful", "minutes")
        ),
        SettingsSearchItem(
            id = "focus_departure_card",
            category = SettingsCategory.FOCUS_MINDFUL,
            title = "Before You Leave Card",
            subtitle = "Morning unplug & 15m pre-event departure brief",
            keywords = listOf("departure", "before you leave", "commute", "navigate")
        ),

        // Permissions, Online & Privacy
        SettingsSearchItem(
            id = "perm_online_master",
            category = SettingsCategory.PERMISSIONS,
            title = "Enable Online Features",
            subtitle = "Opt-in HTTPS only for Weather, currency & ? answers (default OFF)",
            keywords = listOf("online", "internet", "weather", "fx", "currency", "offline")
        ),
        SettingsSearchItem(
            id = "perm_online_weather",
            category = SettingsCategory.PERMISSIONS,
            title = "Weather Above Day & Date",
            subtitle = "Open-Meteo weather header with Fahrenheit/Celsius & manual city",
            keywords = listOf("weather", "forecast", "temperature", "city", "fahrenheit", "celsius")
        ),
        SettingsSearchItem(
            id = "perm_usage_access",
            category = SettingsCategory.PERMISSIONS,
            title = "Usage Access Permission",
            subtitle = "On-device daily screen time & Edge Cmd+Tab history",
            keywords = listOf("usage access", "screen time", "stats", "mru")
        ),
        SettingsSearchItem(
            id = "perm_default_home",
            category = SettingsCategory.PERMISSIONS,
            title = "Default Home Launcher",
            subtitle = "Set Orbit as your active system Home app",
            keywords = listOf("default home", "launcher", "role")
        ),
        SettingsSearchItem(
            id = "perm_notifications",
            category = SettingsCategory.PERMISSIONS,
            title = "Notification Access",
            subtitle = "On-device listener for Smartspace OTPs, media & unread dots",
            keywords = listOf("notification access", "listener", "unread", "badges")
        ),
        SettingsSearchItem(
            id = "perm_overlay",
            category = SettingsCategory.PERMISSIONS,
            title = "Display Over Other Apps",
            subtitle = "Overlay access for Edge Flick Drawer, Floating Pins & Mindful blur",
            keywords = listOf("overlay", "draw over", "edge", "floating")
        ),
        SettingsSearchItem(
            id = "perm_calendar_contacts_bt",
            category = SettingsCategory.PERMISSIONS,
            title = "Calendar, Contacts & Bluetooth",
            subtitle = "Manage optional local device permissions",
            keywords = listOf("calendar", "contacts", "bluetooth", "call", "dial", "location")
        ),
        SettingsSearchItem(
            id = "perm_device_health",
            category = SettingsCategory.PERMISSIONS,
            title = "Device Compatibility & Battery Health",
            subtitle = "OEM background guide, blur tier, navigation & Notification Listener health",
            keywords = listOf("device health", "oem", "samsung", "xiaomi", "oneplus", "oppo", "vivo", "motorola", "nothing", "battery", "background", "optimization")
        ),

        // Vault, Snippets & Backup
        SettingsSearchItem(
            id = "backup_private_vault",
            category = SettingsCategory.BACKUP,
            title = "Open Private Vault",
            subtitle = "Biometric-locked hidden apps & private notes",
            keywords = listOf("vault", "private", "hide", "hidden apps", "biometric", "notes")
        ),
        SettingsSearchItem(
            id = "backup_snippets",
            category = SettingsCategory.BACKUP,
            title = "Text Snippets",
            subtitle = "Reusable ;trigger snippets in Command Palette",
            keywords = listOf("snippets", "templates", "text", "semicolon")
        ),
        SettingsSearchItem(
            id = "backup_catch_up_capsule",
            category = SettingsCategory.BACKUP,
            title = "Catch-Up Capsule (Focus Digest)",
            subtitle = "Group non-urgent alerts in Feed while VIPs & OTPs punch through",
            keywords = listOf("digest", "catch up", "capsule", "quiet", "mute")
        ),
        SettingsSearchItem(
            id = "backup_export",
            category = SettingsCategory.BACKUP,
            title = "Export Orbit Backup",
            subtitle = "Save layout, settings & snippets to .orbit.json",
            keywords = listOf("backup", "export", "save", "json")
        ),
        SettingsSearchItem(
            id = "backup_restore",
            category = SettingsCategory.BACKUP,
            title = "Restore Orbit Backup",
            subtitle = "Import layout & preferences from an .orbit.json file",
            keywords = listOf("restore", "import", "load", "backup")
        ),
        SettingsSearchItem(
            id = "pro_membership",
            category = SettingsCategory.BACKUP,
            title = "Orbit Pro Membership",
            subtitle = "Annual plan with 30-day trial, Lifetime unlock & Restore Purchases",
            keywords = listOf("pro", "upgrade", "subscription", "lifetime", "annual", "trial", "billing", "restore", "purchase")
        ),

        // Sideload-only Power Tools
        SettingsSearchItem(
            id = "power_keep_active_launch",
            category = SettingsCategory.POWER_TOOLS,
            title = "Keep-Active Presence Mode",
            subtitle = "Pocket-safe session with OLED shield & timed auto-lock",
            keywords = listOf("keep active", "teams", "webex", "slack", "awake", "pocket", "scroll"),
            capability = SettingCapability.KEEP_ACTIVE
        ),
        SettingsSearchItem(
            id = "power_screenshot_actions",
            category = SettingsCategory.POWER_TOOLS,
            title = "Screenshot Quick Actions & Radar",
            subtitle = "Instant Copy / Copy & Delete notification + 90s Home radar pill",
            keywords = listOf("screenshot", "copy", "delete", "radar", "capture"),
            capability = SettingCapability.SCREENSHOT_STORAGE
        ),
        SettingsSearchItem(
            id = "power_split_nudge",
            category = SettingsCategory.POWER_TOOLS,
            title = "Smart Split-Screen Nudge",
            subtitle = "Offer 1-tap Split-Screen when bouncing rapidly between two apps",
            keywords = listOf("split", "split screen", "multitask", "nudge"),
            capability = SettingCapability.ACCESSIBILITY
        ),
        SettingsSearchItem(
            id = "power_mindful_auto_home",
            category = SettingsCategory.POWER_TOOLS,
            title = "Auto-Return Home on Timer End",
            subtitle = "Return Home via Orbit Accessibility when timer finishes",
            keywords = listOf("auto return", "lock screen", "accessibility", "timer"),
            capability = SettingCapability.ACCESSIBILITY
        ),
        SettingsSearchItem(
            id = "power_accessibility_perm",
            category = SettingsCategory.POWER_TOOLS,
            title = "Orbit Accessibility Service",
            subtitle = "Global lock, split-screen, app-switch & Place Card screen capture",
            keywords = listOf("accessibility", "lock", "capture", "screen lock", "service"),
            capability = SettingCapability.ACCESSIBILITY
        ),
        SettingsSearchItem(
            id = "power_screenshot_perm",
            category = SettingsCategory.POWER_TOOLS,
            title = "Screenshot Storage & Silent Delete",
            subtitle = "Media access & 1-tap delete for screenshot automation",
            keywords = listOf("media", "manage media", "silent delete", "screenshot permission"),
            capability = SettingCapability.SCREENSHOT_STORAGE
        )
    )
}

/**
 * Capability-aware instant search over [SettingsRegistry].
 */
object SettingsSearchEngine {

    val SUGGESTED_QUERIES = listOf("grid", "blur", "edge", "place", "smartspace", "backup")

    fun visibleItems(): List<SettingsSearchItem> =
        SettingsRegistry.allItems.filter { it.capability.isAvailable() }

    fun search(query: String, maxResults: Int = 18): List<SettingsSearchItem> {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return emptyList()
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        return visibleItems()
            .asSequence()
            .mapNotNull { item ->
                val score = scoreItem(item, trimmed, tokens)
                if (score > 0) score to item else null
            }
            .sortedWith(compareByDescending<Pair<Int, SettingsSearchItem>> { it.first }
                .thenBy { it.second.category.ordinal }
                .thenBy { it.second.title })
            .take(maxResults)
            .map { it.second }
            .toList()
    }

    private fun scoreItem(
        item: SettingsSearchItem,
        fullQuery: String,
        tokens: List<String>
    ): Int {
        val titleLower = item.title.lowercase()
        val subtitleLower = item.subtitle.lowercase()
        val categoryLower = item.category.title.lowercase()
        val keywordsLower = item.keywords.map { it.lowercase() }

        var total = 0
        for (token in tokens) {
            val tokenScore = when {
                titleLower.startsWith(token) -> 120
                containsWordStart(titleLower, token) -> 95
                keywordsLower.any { it.startsWith(token) } -> 85
                keywordsLower.any { it.contains(token) } -> 65
                titleLower.contains(token) -> 55
                categoryLower.contains(token) -> 40
                subtitleLower.contains(token) -> 30
                else -> return 0
            }
            total += tokenScore
        }

        if (titleLower.contains(fullQuery)) total += 60
        if (keywordsLower.any { it == fullQuery }) total += 80
        return total
    }

    private fun containsWordStart(haystack: String, token: String): Boolean {
        val words = haystack.split(' ', '-', '/', '&', '×')
        return words.any { it.startsWith(token) }
    }
}

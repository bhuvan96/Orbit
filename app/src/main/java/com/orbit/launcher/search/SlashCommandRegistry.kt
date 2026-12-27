package com.orbit.launcher.search

import com.orbit.launcher.smartspace.FocusTimerParser
import com.orbit.launcher.smartspace.TimerSlashCommand
import java.util.Locale

data class SlashCommandSpec(
    val commandId: String,
    val primarySlash: String,
    val aliases: List<String>,
    val title: String,
    val subtitle: String,
    val featuredOrder: Int = Int.MAX_VALUE,
    val requiresAccessibility: Boolean = false
)

/**
 * Pure Kotlin registry and matcher for Command Palette `/` slash commands.
 * Covers workspace controls, Focus Mode, quick system actions, and page jumping.
 */
object SlashCommandRegistry {

    const val CMD_FOCUS_CYCLE = "focus_cycle"
    const val CMD_FOCUS_ALL = "focus_all"
    const val CMD_FOCUS_WORK = "focus_work"
    const val CMD_FOCUS_PERSONAL = "focus_personal"
    const val CMD_FOCUS_EVENING = "focus_evening"
    const val CMD_TOGGLE_EDIT = "toggle_edit"
    const val CMD_OPEN_FEED = "open_feed"
    const val CMD_OPEN_DRAWER = "open_drawer"
    const val CMD_ORBIT_SETTINGS = "orbit_settings"
    const val CMD_OPEN_BACKUP = "open_backup"
    const val CMD_FLASHLIGHT = "flashlight"
    const val CMD_LOCK = "lock"
    const val CMD_EXPAND_SHADE = "expand_shade"
    const val CMD_QUICK_SETTINGS = "quick_settings"
    const val CMD_RECENTS = "recents"
    const val CMD_SCREENSHOT = "screenshot"
    const val CMD_AUDIO_OUTPUT = "audio_output"
    const val CMD_OPEN_VAULT = "open_vault"
    const val CMD_MANAGE_SNIPPETS = "manage_snippets"
    const val CMD_MANAGE_BANGS = "manage_bangs"
    const val CMD_TIMER_DEFAULT = "timer_start:600000:"
    const val CMD_POMO_DEFAULT = "pomo_start:1500000:300000:"
    const val CMD_JUMP_PAGE_PREFIX = "jump_page_"

    private val specs = listOf(
        SlashCommandSpec(
            commandId = CMD_FOCUS_CYCLE,
            primarySlash = "/focus",
            aliases = listOf("focus", "mode"),
            title = "/focus — Cycle Focus Mode",
            subtitle = "Switch between All, Work, Personal & Evening",
            featuredOrder = 0
        ),
        SlashCommandSpec(
            commandId = CMD_FOCUS_ALL,
            primarySlash = "/focus all",
            aliases = listOf("focus all", "all"),
            title = "/focus all — Focus: All",
            subtitle = "Show all app badges & notifications"
        ),
        SlashCommandSpec(
            commandId = CMD_FOCUS_WORK,
            primarySlash = "/focus work",
            aliases = listOf("focus work", "work"),
            title = "/focus work — Focus: Work",
            subtitle = "Dim distracting apps & suppress their badges"
        ),
        SlashCommandSpec(
            commandId = CMD_FOCUS_PERSONAL,
            primarySlash = "/focus personal",
            aliases = listOf("focus personal", "personal"),
            title = "/focus personal — Focus: Personal",
            subtitle = "Hide Work profile badges & quiet alerts"
        ),
        SlashCommandSpec(
            commandId = CMD_FOCUS_EVENING,
            primarySlash = "/focus evening",
            aliases = listOf("focus evening", "evening", "night"),
            title = "/focus evening — Focus: Evening",
            subtitle = "Calm evening mode with Work apps dimmed"
        ),
        SlashCommandSpec(
            commandId = CMD_TIMER_DEFAULT,
            primarySlash = "/timer",
            aliases = listOf("timer", "countdown", "t"),
            title = "/timer 10m — Smartspace Timer",
            subtitle = "Try /timer 5m pasta, /timer +5m, or /timer stop",
            featuredOrder = 1
        ),
        SlashCommandSpec(
            commandId = CMD_POMO_DEFAULT,
            primarySlash = "/pomo",
            aliases = listOf("pomo", "pomodoro"),
            title = "/pomo — Start 25m Pomodoro",
            subtitle = "25m Focus / 5m Break • Try /pomo 50/10 or /pomo stop",
            featuredOrder = 2
        ),
        SlashCommandSpec(
            commandId = CMD_FLASHLIGHT,
            primarySlash = "/torch",
            aliases = listOf("torch", "flash", "flashlight", "light"),
            title = "/torch — Toggle Flashlight",
            subtitle = "Instant camera torch on/off",
            featuredOrder = 3
        ),
        SlashCommandSpec(
            commandId = CMD_LOCK,
            primarySlash = "/lock",
            aliases = listOf("lock", "sleep"),
            title = "/lock — Lock Screen",
            subtitle = "Biometric-safe lock via Orbit Accessibility",
            featuredOrder = 4,
            requiresAccessibility = true
        ),
        SlashCommandSpec(
            commandId = CMD_TOGGLE_EDIT,
            primarySlash = "/edit",
            aliases = listOf("edit", "customize", "arrange"),
            title = "/edit — Toggle Edit Mode",
            subtitle = "Rearrange apps, resize widgets & manage pages",
            featuredOrder = 5
        ),
        SlashCommandSpec(
            commandId = CMD_EXPAND_SHADE,
            primarySlash = "/shade",
            aliases = listOf("shade", "notif", "notifications"),
            title = "/shade — Notification Shade",
            subtitle = "Pull down the system notification shade",
            featuredOrder = 6,
            requiresAccessibility = true
        ),
        SlashCommandSpec(
            commandId = CMD_QUICK_SETTINGS,
            primarySlash = "/qs",
            aliases = listOf("qs", "quick", "quicksettings", "tiles"),
            title = "/qs — Quick Settings",
            subtitle = "Expand system Quick Settings tiles",
            requiresAccessibility = true
        ),
        SlashCommandSpec(
            commandId = CMD_RECENTS,
            primarySlash = "/recents",
            aliases = listOf("recents", "overview", "switcher"),
            title = "/recents — Recent Apps",
            subtitle = "Open Android app switcher",
            requiresAccessibility = true
        ),
        SlashCommandSpec(
            commandId = CMD_SCREENSHOT,
            primarySlash = "/screenshot",
            aliases = listOf("screenshot", "shot", "capture"),
            title = "/screenshot — Take Screenshot",
            subtitle = "Capture current screen via Accessibility",
            requiresAccessibility = true
        ),
        SlashCommandSpec(
            commandId = CMD_AUDIO_OUTPUT,
            primarySlash = "/audio",
            aliases = listOf("audio", "output", "speaker", "cast"),
            title = "/audio — Media Output",
            subtitle = "Switch between Phone, Bluetooth & Cast speakers"
        ),
        SlashCommandSpec(
            commandId = CMD_OPEN_FEED,
            primarySlash = "/feed",
            aliases = listOf("feed", "brief", "cockpit"),
            title = "/feed — Orbit Feed",
            subtitle = "Jump to your left-hand Feed page"
        ),
        SlashCommandSpec(
            commandId = CMD_OPEN_DRAWER,
            primarySlash = "/drawer",
            aliases = listOf("drawer", "apps"),
            title = "/drawer — App Drawer",
            subtitle = "Open the full A–Z App Drawer"
        ),
        SlashCommandSpec(
            commandId = CMD_OPEN_VAULT,
            primarySlash = "/vault",
            aliases = listOf("vault", "private", "hidden", "secret"),
            title = "/vault — Private Vault",
            subtitle = "Biometric vault for hidden apps & private notes",
            featuredOrder = 7
        ),
        SlashCommandSpec(
            commandId = CMD_MANAGE_SNIPPETS,
            primarySlash = "/snippets",
            aliases = listOf("snippets", "snippet", "templates", "macros"),
            title = "/snippets — Text Snippets",
            subtitle = "Create & edit reusable ;trigger text snippets"
        ),
        SlashCommandSpec(
            commandId = CMD_MANAGE_BANGS,
            primarySlash = "/bangs",
            aliases = listOf("bangs", "bang", "shortcuts", "custombangs"),
            title = "/bangs — Custom Bangs",
            subtitle = "Add or edit custom !prefix search shortcuts"
        ),
        SlashCommandSpec(
            commandId = CMD_OPEN_BACKUP,
            primarySlash = "/backup",
            aliases = listOf("backup", "restore", "export", "import"),
            title = "/backup — Backup & Restore",
            subtitle = "Export or restore your .orbit.json layout"
        ),
        SlashCommandSpec(
            commandId = CMD_ORBIT_SETTINGS,
            primarySlash = "/settings",
            aliases = listOf("settings", "prefs", "config"),
            title = "/settings — Orbit Settings",
            subtitle = "Customize grid, gestures, icons & theme",
            featuredOrder = 8
        )
    )

    private val pageNumberRegex = Regex("""^(?:page|p)\s*(\d+)?$""", RegexOption.IGNORE_CASE)

    private fun availableSpecs(): List<SlashCommandSpec> = specs

    fun isSlashQuery(rawQuery: String): Boolean = rawQuery.trimStart().startsWith("/")

    fun match(rawQuery: String, pageCount: Int = 1, limit: Int = 6): List<SearchResult.SystemCommand> {
        val trimmed = rawQuery.trim()
        if (!trimmed.startsWith("/")) return emptyList()
        val body = trimmed.removePrefix("/").trim().lowercase(Locale.US)
        val safePageCount = pageCount.coerceAtLeast(1)
        val activeSpecs = availableSpecs()

        if (body.isEmpty()) {
            return activeSpecs
                .filter { it.featuredOrder != Int.MAX_VALUE }
                .sortedBy { it.featuredOrder }
                .take(limit)
                .map { it.toResult() }
        }

        val out = ArrayList<Pair<Int, SearchResult.SystemCommand>>(limit + 4)

        // Dynamic `/timer <duration> [label]` and `/pomo [focus/break] [label]` matching
        val parsedTimer = FocusTimerParser.parseSlashCommand(trimmed)
        if (parsedTimer != null) {
            out += 220 to timerCommandResult(parsedTimer)
        }

        // Dynamic `/page <n>` matching
        val pageMatch = pageNumberRegex.matchEntire(body)
        if (pageMatch != null) {
            val requested = pageMatch.groupValues[1].toIntOrNull()
            if (requested != null) {
                if (requested in 1..safePageCount) {
                    out += 200 to pageJumpResult(requested - 1, safePageCount)
                }
            } else {
                val maxShow = minOf(safePageCount, 4)
                for (i in 0 until maxShow) {
                    out += (160 - i) to pageJumpResult(i, safePageCount)
                }
            }
        } else if ("page".startsWith(body) && body.isNotEmpty()) {
            val maxShow = minOf(safePageCount, 3)
            for (i in 0 until maxShow) {
                out += (115 - i) to pageJumpResult(i, safePageCount)
            }
        }

        for (spec in activeSpecs) {
            if (parsedTimer != null &&
                (spec.commandId == CMD_TIMER_DEFAULT || spec.commandId == CMD_POMO_DEFAULT)
            ) {
                continue
            }
            val score = scoreSpec(spec, body)
            if (score > 0) {
                out += score to spec.toResult()
            }
        }

        return out
            .sortedWith(compareByDescending<Pair<Int, SearchResult.SystemCommand>> { it.first }.thenBy { it.second.title })
            .distinctBy { it.second.commandId }
            .take(limit)
            .map { it.second }
    }

    fun parseJumpPageIndex(commandId: String): Int? {
        if (!commandId.startsWith(CMD_JUMP_PAGE_PREFIX)) return null
        return commandId.removePrefix(CMD_JUMP_PAGE_PREFIX).toIntOrNull()
    }

    private fun timerCommandResult(cmd: TimerSlashCommand): SearchResult.SystemCommand {
        val payloadId = FocusTimerParser.encodeCommandPayload(cmd)
        val (title, subtitle) = when (cmd) {
            is TimerSlashCommand.StartCountdown -> {
                val dur = FocusTimerParser.formatDurationCompact(cmd.durationMs)
                val t = if (cmd.label.isNotBlank()) "Start $dur timer — ${cmd.label}" else "Start $dur timer"
                t to "Live countdown in Smartspace"
            }
            is TimerSlashCommand.StartPomodoro -> {
                val f = FocusTimerParser.formatDurationCompact(cmd.focusMs)
                val b = FocusTimerParser.formatDurationCompact(cmd.breakMs)
                val t = if (cmd.label.isNotBlank()) "Start Pomodoro ($f / $b) — ${cmd.label}" else "Start Pomodoro ($f / $b)"
                t to "Live focus session in Smartspace"
            }
            is TimerSlashCommand.Extend -> {
                val d = FocusTimerParser.formatDurationCompact(cmd.deltaMs)
                "Extend timer by +$d" to "Adds time to your active Smartspace timer"
            }
            TimerSlashCommand.StartBreak -> "Start Pomodoro Break" to "Switch active session to break countdown"
            TimerSlashCommand.TogglePause -> "Pause / Resume Timer" to "Toggle your active Smartspace timer"
            TimerSlashCommand.Stop -> "Stop Active Timer" to "Clear the built-in Smartspace timer"
        }
        return SearchResult.SystemCommand(
            id = "slash_timer_$payloadId",
            title = title,
            subtitle = subtitle,
            commandId = payloadId,
            isSlashCommand = true
        )
    }

    private fun pageJumpResult(zeroBasedIndex: Int, pageCount: Int): SearchResult.SystemCommand {
        val display = zeroBasedIndex + 1
        return SearchResult.SystemCommand(
            id = "slash_page_$zeroBasedIndex",
            title = "/page $display — Jump to Page $display",
            subtitle = if (pageCount == 1) "Home screen" else "Home page $display of $pageCount",
            commandId = "$CMD_JUMP_PAGE_PREFIX$zeroBasedIndex",
            isSlashCommand = true
        )
    }

    private fun scoreSpec(spec: SlashCommandSpec, body: String): Int {
        val primary = spec.primarySlash.removePrefix("/")
        if (primary == body) return 200
        if (spec.aliases.any { it == body }) return 190
        if (primary.startsWith(body)) return 150
        if (spec.aliases.any { it.startsWith(body) }) return 135
        if (spec.title.lowercase(Locale.US).contains(body)) return 85
        if (spec.subtitle.lowercase(Locale.US).contains(body)) return 60
        return 0
    }

    private fun SlashCommandSpec.toResult(): SearchResult.SystemCommand =
        SearchResult.SystemCommand(
            id = "slash_$commandId",
            title = title,
            subtitle = subtitle,
            commandId = commandId,
            isSlashCommand = true
        )
}

package com.orbit.launcher.settings

import android.Manifest
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.orbit.launcher.AppGraph
import com.orbit.launcher.R
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.PlaceBranchPin
import com.orbit.launcher.core.PlaceCardActionType
import com.orbit.launcher.smartspace.InstantPlaceCardEngine
import com.orbit.launcher.smartspace.PlacePassStore
import com.orbit.launcher.ui.PermissionDisclosureSheet
import com.orbit.launcher.ui.PermissionDisclosureSpec
import com.orbit.launcher.ui.dp
import com.orbit.launcher.workspace.AppPickerSheet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

/**
 * Hosts Instant Place Cards management sheets and the manual weather city picker
 * outside [com.orbit.launcher.SettingsActivity].
 */
class SettingsPlaceAndLocationSheets(
    private val host: Host
) {
    interface Host {
        val activity: AppCompatActivity
        val graph: AppGraph
        val palette: OrbitPalette
        val scope: CoroutineScope
        fun requestLocationPermissions()
        fun pickPlacePassImage(onPicked: (Uri) -> Unit)
        fun resolveAppLabel(key: AppKey): String?
        fun rebuildUi()
    }


    fun showPlaceCardsManagerSheet() {
        val activity = host.activity
        val palette = host.palette
        val graph = host.graph
        val currentCards = graph.store.placeCards.value
        OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = host.activity.getString(R.string.settings_instant_place_cards),
            subtitle = host.activity.getString(R.string.settings_zero_gps_unlock_check_using_os_passive_locat)
        ) { dialog, col ->
            col.addView(
                OrbitUi.sheetActionRow(
                    context = activity,
                    palette = palette,
                    iconRes = R.drawable.ic_add,
                    title = host.activity.getString(R.string.settings_add_place_card),
                    subtitle = host.activity.getString(R.string.settings_save_current_location_or_calendar_keywords_a),
                    pos = OrbitUi.SegmentPos.SINGLE,
                    tintPrimary = true,
                    bottomMarginDp = if (currentCards.isEmpty()) 0 else 10
                ) {
                    dialog.dismiss()
                    showAddPlaceCardDialog()
                }
            )

            if (currentCards.isEmpty()) {
                col.addView(TextView(activity).apply {
                    text = host.activity.getString(R.string.settings_no_place_cards_yet_add_costco_ace_pickleball)
                    textSize = 13f
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(host.activity.dp(4), host.activity.dp(8), host.activity.dp(4), host.activity.dp(4))
                })
            } else {
                currentCards.forEachIndexed { idx, card ->
                    val pos = when {
                        currentCards.size == 1 -> OrbitUi.SegmentPos.SINGLE
                        idx == 0 -> OrbitUi.SegmentPos.TOP
                        idx == currentCards.lastIndex -> OrbitUi.SegmentPos.BOTTOM
                        else -> OrbitUi.SegmentPos.MIDDLE
                    }
                    val actionSummary = when (card.actionType) {
                        PlaceCardActionType.APP -> if (card.targetShortcutId.isNotBlank()) {
                            "Shortcut: ${card.targetShortcutLabel.ifBlank { card.targetPackage }}"
                        } else {
                            card.targetPackage.ifBlank { "No app" }
                        }
                        PlaceCardActionType.QR_TEXT -> "Offline QR"
                        PlaceCardActionType.PASS_IMAGE -> "Pass image"
                    }
                    val totalPins = (if (card.latitude != null && card.longitude != null) 1 else 0) + card.extraPins.size
                    val triggerSummary = listOfNotNull(
                        if (totalPins == 1) "${card.radiusMeters}m" else if (totalPins > 1) "$totalPins locations • ${card.radiusMeters}m" else null,
                        if (card.matchAnyBranchOnline) "Any branch" else null,
                        if (card.calendarKeywords.isNotEmpty()) card.calendarKeywords.joinToString(",") else null
                    ).joinToString(" • ").ifBlank { "Calendar / Nav match" }

                    col.addView(
                        OrbitUi.sheetActionRow(
                            context = activity,
                            palette = palette,
                            iconRes = if (card.actionType == PlaceCardActionType.APP) R.drawable.ic_apps else R.drawable.ic_qr_code,
                            title = if (card.enabled) card.name else "${card.name} (Paused)",
                            subtitle = "$actionSummary • $triggerSummary",
                            pos = pos,
                            tintPrimary = card.enabled,
                            bottomMarginDp = if (idx == currentCards.lastIndex) 0 else 2
                        ) {
                            val opts = arrayOf(
                                if (card.enabled) "Pause Card" else "Enable Card",
                                "+ Add Another Branch",
                                if (card.matchAnyBranchOnline) "Any Branch Online: ON (tap to turn OFF)" else "Any Branch Online: OFF (tap to turn ON)",
                                "Delete Card"
                            )
                            AlertDialog.Builder(activity)
                                .setTitle(card.name)
                                .setItems(opts) { _, which ->
                                    when (which) {
                                        0 -> {
                                            graph.store.upsertPlaceCard(card.copy(enabled = !card.enabled))
                                            dialog.dismiss()
                                            host.rebuildUi()
                                            showPlaceCardsManagerSheet()
                                        }
                                        1 -> {
                                            dialog.dismiss()
                                            showAddBranchDialog(card)
                                        }
                                        2 -> {
                                            val nextOnline = !card.matchAnyBranchOnline
                                            graph.store.upsertPlaceCard(card.copy(matchAnyBranchOnline = nextOnline))
                                            if (nextOnline && !graph.store.prefs.value.onlineFeaturesEnabled) {
                                                Toast.makeText(activity, R.string.settings_enable_online_features_in_permissions_for_an, Toast.LENGTH_LONG).show()
                                            }
                                            dialog.dismiss()
                                            host.rebuildUi()
                                            showPlaceCardsManagerSheet()
                                        }
                                        3 -> {
                                            PlacePassStore.deletePassImage(activity, card.passImageFileName)
                                            graph.store.deletePlaceCard(card.id)
                                            dialog.dismiss()
                                            host.rebuildUi()
                                            showPlaceCardsManagerSheet()
                                        }
                                    }
                                }
                                .setNegativeButton("Close", null)
                                .show()
                        }
                    )
                }
            }
        }.show()
    }

    fun showAddPlaceCardDialog() {
        val activity = host.activity
        val palette = host.palette
        val graph = host.graph
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(20), activity.dp(10), activity.dp(20), activity.dp(4))
        }
        val nameInput = EditText(activity).apply {
            hint = host.activity.getString(R.string.settings_place_name_e_g_costco_ace_pickleball)
            isSingleLine = true
        }
        val subtitleInput = EditText(activity).apply {
            hint = host.activity.getString(R.string.settings_subtitle_note_optional)
            isSingleLine = true
        }
        val keywordsInput = EditText(activity).apply {
            hint = host.activity.getString(R.string.settings_calendar_keywords_comma_separated)
            isSingleLine = true
        }
        val locationLookupInput = EditText(activity).apply {
            hint = host.activity.getString(R.string.settings_paste_google_maps_link_address_or_place_city)
            isSingleLine = true
        }
        box.addView(nameInput)
        box.addView(subtitleInput)
        box.addView(keywordsInput)
        box.addView(locationLookupInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })

        var capturedLat: Double? = null
        var capturedLon: Double? = null
        var radiusMeters = if (InstantPlaceCardEngine.hasFineLocationPermission(activity)) 350 else 1500
        var matchAnyBranch = false
        var selectedType = PlaceCardActionType.APP
        var selectedPackage = ""
        var pickedImageUri: Uri? = null

        val locBtn = TextView(activity).apply {
            text = host.activity.getString(R.string.settings_use_current_passive_location)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, activity.dp(12).toFloat(), palette)
            setPadding(host.activity.dp(12), host.activity.dp(10), host.activity.dp(12), host.activity.dp(10))
        }
        val findLocBtn = TextView(activity).apply {
            text = host.activity.getString(R.string.settings_find_location_from_link_address)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, activity.dp(12).toFloat(), palette)
            setPadding(host.activity.dp(12), host.activity.dp(10), host.activity.dp(12), host.activity.dp(10))
        }
        findLocBtn.setOnClickListener {
            val query = locationLookupInput.text?.toString()?.trim().orEmpty()
            if (query.isEmpty()) {
                Toast.makeText(activity, R.string.settings_paste_a_google_maps_link_address_or_place_ci, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            findLocBtn.text = host.activity.getString(R.string.settings_finding)
            findLocBtn.isEnabled = false
            host.scope.launch {
                val resolved = InstantPlaceCardEngine.resolveLocationInput(activity, query)
                findLocBtn.text = host.activity.getString(R.string.settings_find_location_from_link_address)
                findLocBtn.isEnabled = true
                if (resolved != null) {
                    capturedLat = resolved.latitude
                    capturedLon = resolved.longitude
                    val coordStr = String.format(
                        Locale.US,
                        "%.4f, %.4f",
                        resolved.latitude,
                        resolved.longitude
                    )
                    locBtn.text = if (!resolved.label.isNullOrBlank()) {
                        "Saved (${resolved.label}: $coordStr)"
                    } else {
                        "Saved ($coordStr)"
                    }
                    if (nameInput.text?.toString()?.trim().isNullOrEmpty() && !resolved.label.isNullOrBlank()) {
                        nameInput.setText(resolved.label)
                    }
                    Toast.makeText(activity, R.string.settings_location_found, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(
                        activity,
                        "Could not resolve — try adding city/zip or pasting a Google Maps link",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        val radiusBtn = TextView(activity).apply {
            text = "Radius: ${radiusMeters}m"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(palette.onSurface)
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, host.activity.dp(12).toFloat(), palette)
            setPadding(host.activity.dp(12), host.activity.dp(10), host.activity.dp(12), host.activity.dp(10))
            setOnClickListener {
                radiusMeters = when (radiusMeters) {
                    300 -> 800
                    800 -> 1500
                    1500 -> 3000
                    else -> 300
                }
                text = "Radius: ${radiusMeters}m"
            }
        }
        locBtn.setOnClickListener {
            if (!InstantPlaceCardEngine.hasFineLocationPermission(activity) &&
                !InstantPlaceCardEngine.hasCoarseLocationPermission(activity)
            ) {
                PermissionDisclosureSheet.show(
                    context = activity,
                    palette = palette,
                    spec = PermissionDisclosureSpec(
                        iconRes = R.drawable.ic_pin,
                        title = host.activity.getString(R.string.settings_location_for_instant_place_cards),
                        whatItEnables = host.activity.getString(R.string.settings_matches_this_saved_location_passively_when_y),
                        privacyGuarantee = host.activity.getString(R.string.settings_zero_background_tracking_orbit_only_reads_ca),
                        ifDeclined = host.activity.getString(R.string.settings_calendar_keywords_and_navigation_memory_trig)
                    )
                ) {
                    host.requestLocationPermissions()
                    Toast.makeText(activity, R.string.settings_grant_location_then_tap_again_optional_if_us, Toast.LENGTH_LONG).show()
                }
                return@setOnClickListener
            }
            val fix = InstantPlaceCardEngine.readPassiveLocation(activity)
            if (fix != null) {
                capturedLat = fix.latitude
                capturedLon = fix.longitude
                locBtn.text = "Saved (${String.format(Locale.US, "%.4f, %.4f", fix.latitude, fix.longitude)})"
            } else {
                Toast.makeText(activity, R.string.settings_no_recent_passive_fix_yet_calendar_nav_still, Toast.LENGTH_LONG).show()
            }
        }
        val anyBranchBtn = TextView(activity).apply {
            fun renderAnyBranchBtn() {
                text = if (matchAnyBranch) {
                    "Any Branch Anywhere (Online on Unlock): ON"
                } else {
                    "Any Branch Anywhere (Online on Unlock): OFF"
                }
                setTextColor(if (matchAnyBranch) palette.onPrimaryContainer else palette.onSurface)
                background = OrbitUi.rippleCard(
                    if (matchAnyBranch) palette.primaryContainer else palette.surfaceContainerHighest,
                    host.activity.dp(12).toFloat(),
                    palette
                )
            }
            textSize = 12.5f
            gravity = Gravity.CENTER
            setPadding(host.activity.dp(12), host.activity.dp(10), host.activity.dp(12), host.activity.dp(10))
            renderAnyBranchBtn()
            setOnClickListener {
                matchAnyBranch = !matchAnyBranch
                renderAnyBranchBtn()
            }
        }
        box.addView(findLocBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })
        box.addView(locBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })
        box.addView(radiusBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })
        box.addView(anyBranchBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })

        val qrInput = EditText(activity).apply {
            hint = host.activity.getString(R.string.settings_qr_code_content_e_g_member_id_or_url)
            isSingleLine = true
            visibility = View.GONE
        }
        val targetActionBtn = TextView(activity).apply {
            text = host.activity.getString(R.string.settings_choose_app_to_launch)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, activity.dp(12).toFloat(), palette)
            setPadding(host.activity.dp(12), host.activity.dp(10), host.activity.dp(12), host.activity.dp(10))
        }
        val modeBtn = TextView(activity).apply {
            text = host.activity.getString(R.string.settings_action_open_app_tap_to_switch)
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(palette.onSurface)
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, activity.dp(12).toFloat(), palette)
            setPadding(host.activity.dp(12), host.activity.dp(10), host.activity.dp(12), host.activity.dp(10))
            setOnClickListener {
                selectedType = when (selectedType) {
                    PlaceCardActionType.APP -> PlaceCardActionType.QR_TEXT
                    PlaceCardActionType.QR_TEXT -> PlaceCardActionType.PASS_IMAGE
                    PlaceCardActionType.PASS_IMAGE -> PlaceCardActionType.APP
                }
                when (selectedType) {
                    PlaceCardActionType.APP -> {
                        text = host.activity.getString(R.string.settings_action_open_app_tap_to_switch)
                        qrInput.visibility = View.GONE
                        targetActionBtn.visibility = View.VISIBLE
                        targetActionBtn.text = if (selectedPackage.isNotBlank()) "App: $selectedPackage" else "Choose App to Launch…"
                    }
                    PlaceCardActionType.QR_TEXT -> {
                        text = host.activity.getString(R.string.settings_action_offline_qr_code_tap_to_switch)
                        qrInput.visibility = View.VISIBLE
                        targetActionBtn.visibility = View.GONE
                    }
                    PlaceCardActionType.PASS_IMAGE -> {
                        text = host.activity.getString(R.string.settings_action_pass_image_tap_to_switch)
                        qrInput.visibility = View.GONE
                        targetActionBtn.visibility = View.VISIBLE
                        targetActionBtn.text = if (pickedImageUri != null) "Pass Image Selected" else "Pick Pass / QR Image…"
                    }
                }
            }
        }
        targetActionBtn.setOnClickListener {
            when (selectedType) {
                PlaceCardActionType.APP -> {
                    val allApps = graph.catalog.snapshot.value.apps
                    AppPickerSheet.show(
                        context = activity,
                        title = host.activity.getString(R.string.settings_choose_app_for_place_card),
                        actionLabel = "Select",
                        apps = allApps,
                        iconPipeline = graph.iconPipeline,
                        showTitleInput = false,
                        preselectedKeys = emptySet(),
                        allowEmptyConfirm = false,
                        singleSelect = true
                    ) { _, picked ->
                        val pkg = picked.firstOrNull()?.packageName ?: return@show
                        selectedPackage = pkg
                        targetActionBtn.text = "App: ${host.resolveAppLabel(picked.first())}"
                    }
                }
                PlaceCardActionType.PASS_IMAGE -> {
                    host.pickPlacePassImage { uri ->
                        pickedImageUri = uri
                        targetActionBtn.text = host.activity.getString(R.string.settings_pass_image_selected)
                    }
                }
                PlaceCardActionType.QR_TEXT -> Unit
            }
        }
        box.addView(modeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(8)
        })
        box.addView(targetActionBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })
        box.addView(qrInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })

        val scrollWrapper = ScrollView(activity).apply {
            addView(box)
        }

        AlertDialog.Builder(activity)
            .setTitle("New Instant Place Card")
            .setView(scrollWrapper)
            .setPositiveButton("Save") { _, _ ->
                val cleanName = nameInput.text?.toString()?.trim().orEmpty()
                if (cleanName.isEmpty()) {
                    Toast.makeText(activity, R.string.settings_enter_a_place_name, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val keywords = keywordsInput.text?.toString().orEmpty()
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val cardId = UUID.randomUUID().toString()
                val baseCard = InstantPlaceCard(
                    id = cardId,
                    name = cleanName,
                    subtitle = subtitleInput.text?.toString()?.trim().orEmpty(),
                    latitude = capturedLat,
                    longitude = capturedLon,
                    radiusMeters = radiusMeters,
                    calendarKeywords = keywords,
                    actionType = selectedType,
                    targetPackage = if (selectedType == PlaceCardActionType.APP) selectedPackage else "",
                    qrContent = if (selectedType == PlaceCardActionType.QR_TEXT) qrInput.text?.toString()?.trim().orEmpty() else "",
                    matchAnyBranchOnline = matchAnyBranch
                )
                val imgUri = pickedImageUri
                if (selectedType == PlaceCardActionType.PASS_IMAGE && imgUri != null) {
                    host.scope.launch {
                        val savedName = withContext(Dispatchers.IO) {
                            PlacePassStore.savePassImageFromUri(activity, cardId, imgUri)
                        }
                        graph.store.upsertPlaceCard(baseCard.copy(passImageFileName = savedName))
                        graph.smartspace.refreshPassiveLocation()
                        host.rebuildUi()
                        Toast.makeText(activity, "Saved $cleanName", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    graph.store.upsertPlaceCard(baseCard)
                    graph.smartspace.refreshPassiveLocation()
                    host.rebuildUi()
                    Toast.makeText(activity, "Saved $cleanName", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun showAddBranchDialog(card: InstantPlaceCard) {
        val activity = host.activity
        val palette = host.palette
        val graph = host.graph
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(20), activity.dp(10), activity.dp(20), activity.dp(4))
        }
        val labelInput = EditText(activity).apply {
            hint = host.activity.getString(R.string.settings_branch_label_optional_e_g_cedar_park)
            isSingleLine = true
        }
        val lookupInput = EditText(activity).apply {
            hint = host.activity.getString(R.string.settings_paste_google_maps_link_address_or_city)
            isSingleLine = true
        }
        box.addView(labelInput)
        box.addView(lookupInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })

        var branchLat: Double? = null
        var branchLon: Double? = null

        val statusBtn = TextView(activity).apply {
            text = host.activity.getString(R.string.settings_find_location_from_link_address)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, activity.dp(12).toFloat(), palette)
            setPadding(host.activity.dp(12), host.activity.dp(10), host.activity.dp(12), host.activity.dp(10))
        }
        val passiveBtn = TextView(activity).apply {
            text = host.activity.getString(R.string.settings_use_current_passive_location)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.onSurface)
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, activity.dp(12).toFloat(), palette)
            setPadding(host.activity.dp(12), host.activity.dp(10), host.activity.dp(12), host.activity.dp(10))
        }
        statusBtn.setOnClickListener {
            val q = lookupInput.text?.toString()?.trim().orEmpty()
            if (q.isEmpty()) {
                Toast.makeText(activity, R.string.settings_enter_a_google_maps_link_or_address, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            statusBtn.text = host.activity.getString(R.string.settings_finding)
            statusBtn.isEnabled = false
            host.scope.launch {
                val res = InstantPlaceCardEngine.resolveLocationInput(activity, q)
                statusBtn.text = host.activity.getString(R.string.settings_find_location_from_link_address)
                statusBtn.isEnabled = true
                if (res != null) {
                    branchLat = res.latitude
                    branchLon = res.longitude
                    statusBtn.text = "Found (${String.format(Locale.US, "%.4f, %.4f", res.latitude, res.longitude)})"
                    if (labelInput.text?.toString()?.trim().isNullOrEmpty() && !res.label.isNullOrBlank()) {
                        labelInput.setText(res.label)
                    }
                } else {
                    Toast.makeText(activity, R.string.settings_location_not_found, Toast.LENGTH_SHORT).show()
                }
            }
        }
        passiveBtn.setOnClickListener {
            if (!InstantPlaceCardEngine.hasFineLocationPermission(activity) &&
                !InstantPlaceCardEngine.hasCoarseLocationPermission(activity)
            ) {
                PermissionDisclosureSheet.show(
                    context = activity,
                    palette = palette,
                    spec = PermissionDisclosureSpec(
                        iconRes = R.drawable.ic_pin,
                        title = host.activity.getString(R.string.settings_location_for_place_branch_pin),
                        whatItEnables = host.activity.getString(R.string.settings_saves_this_branch_s_coordinates_so_your_card),
                        privacyGuarantee = host.activity.getString(R.string.settings_coordinates_stay_stored_locally_in_your_orbi),
                        ifDeclined = host.activity.getString(R.string.settings_you_can_still_type_an_address_above_to_geoco)
                    )
                ) {
                    host.requestLocationPermissions()
                }
                return@setOnClickListener
            }
            val fix = InstantPlaceCardEngine.readPassiveLocation(activity)
            if (fix != null) {
                branchLat = fix.latitude
                branchLon = fix.longitude
                passiveBtn.text = "Saved (${String.format(Locale.US, "%.4f, %.4f", fix.latitude, fix.longitude)})"
            } else {
                Toast.makeText(activity, R.string.settings_no_passive_fix_yet, Toast.LENGTH_SHORT).show()
            }
        }
        box.addView(statusBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(8)
        })
        box.addView(passiveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })

        AlertDialog.Builder(activity)
            .setTitle("Add Branch to ${card.name}")
            .setView(box)
            .setPositiveButton("Add") { _, _ ->
                val lat = branchLat
                val lon = branchLon
                if (lat == null || lon == null) {
                    Toast.makeText(activity, R.string.settings_select_or_find_a_location_first, Toast.LENGTH_SHORT).show()
                    showPlaceCardsManagerSheet()
                    return@setPositiveButton
                }
                val newPin = PlaceBranchPin(
                    latitude = lat,
                    longitude = lon,
                    label = labelInput.text?.toString()?.trim().orEmpty()
                )
                graph.store.upsertPlaceCard(card.copy(extraPins = card.extraPins + newPin))
                graph.smartspace.refreshPassiveLocation()
                Toast.makeText(activity, "Branch added to ${card.name}", Toast.LENGTH_SHORT).show()
                host.rebuildUi()
                showPlaceCardsManagerSheet()
            }
            .setNegativeButton("Cancel") { _, _ ->
                showPlaceCardsManagerSheet()
            }
            .show()
    }

    fun showManualCitySheet(prefs: OrbitPrefs) {
        val activity = host.activity
        val palette = host.palette
        val graph = host.graph
        val sheet = OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = host.activity.getString(R.string.settings_manual_weather_city),
            subtitle = host.activity.getString(R.string.settings_resolved_once_via_open_meteo_works_with_zero)
        ) { dialog, col ->
            val input = EditText(activity).apply {
                hint = host.activity.getString(R.string.settings_city_name_e_g_seattle_london_tokyo)
                setText(prefs.manualWeatherCity)
                textSize = 15f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(host.activity.dp(14), host.activity.dp(12), host.activity.dp(14), host.activity.dp(12))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = host.activity.dp(14).toFloat()
                    setColor(palette.surfaceContainerHighest)
                    setStroke(host.activity.dp(1), (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
                }
            }
            val saveBtn = TextView(activity).apply {
                text = host.activity.getString(R.string.settings_save_refresh_weather)
                textSize = 14f
                gravity = Gravity.CENTER
                minHeight = host.activity.dp(48)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(palette.primaryContainer, host.activity.dp(16).toFloat(), palette)
                setPadding(host.activity.dp(16), host.activity.dp(12), host.activity.dp(16), host.activity.dp(12))
                setOnClickListener {
                    val city = input.text?.toString()?.trim().orEmpty()
                    if (city.isEmpty()) {
                        graph.store.updatePrefs {
                            it.copy(manualWeatherCity = "", manualWeatherLat = null, manualWeatherLon = null)
                        }
                        dialog.dismiss()
                        host.rebuildUi()
                        return@setOnClickListener
                    }
                    if (!graph.store.prefs.value.onlineFeaturesEnabled) {
                        Toast.makeText(activity, R.string.settings_enable_online_features_above_first, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    text = "Looking up $city…"
                    isEnabled = false
                    host.scope.launch {
                        val geo = graph.onlineFeaturesEngine.geocodeCity(city)
                        if (geo != null) {
                            graph.store.updatePrefs {
                                it.copy(
                                    onlineWeatherEnabled = true,
                                    manualWeatherCity = geo.displayName,
                                    manualWeatherLat = geo.latitude,
                                    manualWeatherLon = geo.longitude
                                )
                            }
                            graph.onlineFeaturesEngine.clearWeatherFailureBackoff()
                            graph.onlineFeaturesEngine.requestWeatherRefreshAsync(graph.processScope, force = true)
                            Toast.makeText(activity, "Saved ${geo.displayName}", Toast.LENGTH_SHORT).show()
                            dialog.dismiss()
                            host.rebuildUi()
                        } else {
                            text = host.activity.getString(R.string.settings_save_refresh_weather)
                            isEnabled = true
                            Toast.makeText(activity, R.string.settings_city_not_found_or_offline, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            col.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = activity.dp(12)
            })
            col.addView(saveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        sheet.show()
    }
}

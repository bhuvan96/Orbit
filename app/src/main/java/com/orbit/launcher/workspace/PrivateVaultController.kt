package com.orbit.launcher.workspace

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.PersistableBundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.ui.OrbitUi
import kotlin.math.roundToInt

/**
 * Biometric-gated Private Vault for hidden apps ([OrbitPrefs.hiddenApps]) and private notes
 * ([QuickNote.isPrivate]).
 *
 * Security & power posture:
 * - Uses Android's native framework [BiometricPrompt] (no extra dependency, zero background work).
 * - Applies [WindowManager.LayoutParams.FLAG_SECURE] on the unlocked vault sheet so Recents /
 *   screenshots never leak private apps or notes.
 * - Immediately dismisses & re-locks when [lock] is called (wired to Activity `onStop`).
 */
class PrivateVaultController(
    private val activity: Activity,
    private val store: OrbitStore,
    private val iconPipeline: IconPipeline,
    private val paletteProvider: () -> OrbitPalette,
    private val appsProvider: () -> List<AppEntry>,
    private val onLaunchApp: (AppEntry, View?) -> Unit
) {

    private var activeDialog: Dialog? = null
    private var activePickerDialog: Dialog? = null
    private var authCancelSignal: CancellationSignal? = null

    val isUnlocked: Boolean get() = activeDialog?.isShowing == true

    /** Prompts biometric / device-credential unlock before revealing the Private Vault. */
    fun requestUnlock() {
        if (activity.isFinishing || activity.isDestroyed) return
        if (isUnlocked) return

        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

        val manager = activity.getSystemService(BiometricManager::class.java)
        val status = runCatching { manager?.canAuthenticate(authenticators) }.getOrNull()
        if (status != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(
                activity,
                "Set up a screen lock or biometric in Android Settings to use Private Vault",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        authCancelSignal?.cancel()
        val signal = CancellationSignal()
        authCancelSignal = signal

        val prompt = BiometricPrompt.Builder(activity)
            .setTitle("Orbit Private Vault")
            .setSubtitle("Unlock hidden apps and private notes")
            .setAllowedAuthenticators(authenticators)
            .build()

        prompt.authenticate(
            signal,
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    if (authCancelSignal !== signal) return
                    authCancelSignal = null
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        showUnlockedVault()
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    if (authCancelSignal !== signal) return
                    authCancelSignal = null
                    if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                    ) {
                        Toast.makeText(
                            activity,
                            errString?.toString().orEmpty().ifEmpty { "Authentication failed" },
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }

                override fun onAuthenticationFailed() {
                    // System BiometricPrompt handles retry feedback natively.
                }
            }
        )
    }

    /** Immediately re-locks the vault and cancels any in-flight authentication dialog. */
    fun lock() {
        authCancelSignal?.cancel()
        authCancelSignal = null
        activePickerDialog?.dismiss()
        activePickerDialog = null
        activeDialog?.dismiss()
        activeDialog = null
    }

    private fun showUnlockedVault() {
        activeDialog?.dismiss()
        val palette = paletteProvider()
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        lateinit var hiddenAppsContainer: LinearLayout
        lateinit var privateNotesContainer: LinearLayout

        val sheet = OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = activity.getString(R.string.ws_private_vault),
            subtitle = activity.getString(R.string.ws_auto_locks_when_you_leave_orbit)
        ) { dialog, col ->
            // ---- Section 1: Hidden Apps ----
            val appsHeaderRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val appsHeader = TextView(activity).apply {
                text = activity.getString(R.string.ws_hidden_apps)
                textSize = 11.5f
                letterSpacing = 0.08f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.primary)
            }
            appsHeaderRow.addView(appsHeader, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            lateinit var renderVault: () -> Unit

            val hideAppWrap = makePillButton(
                context = activity,
                palette = palette,
                label = "+ Hide App",
                bgColor = palette.primaryContainer,
                textColor = palette.onPrimaryContainer,
                contentDesc = "Add an app to Private Vault"
            ) {
                showHideAppPicker(palette) { renderVault() }
            }
            appsHeaderRow.addView(hideAppWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)))
            col.addView(
                appsHeaderRow,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                }
            )

            hiddenAppsContainer = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            col.addView(
                hiddenAppsContainer,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(16)
                }
            )

            // ---- Section 2: Private Notes ----
            val notesHeader = TextView(activity).apply {
                text = activity.getString(R.string.ws_private_notes)
                textSize = 11.5f
                letterSpacing = 0.08f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.primary)
            }
            col.addView(
                notesHeader,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            )

            val composerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val noteInput = EditText(activity).apply {
                hint = activity.getString(R.string.ws_add_private_note_hidden_from_feed_search)
                textSize = 13.5f
                maxLines = 3
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                filters = arrayOf(InputFilter.LengthFilter(OrbitStore.MAX_NOTE_TEXT_CHARS))
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(palette.surfaceContainerHighest)
                    setStroke(dp(1), (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
                }
            }
            val addNoteBtn = makePillButton(
                context = activity,
                palette = palette,
                label = "Save",
                bgColor = palette.primaryContainer,
                textColor = palette.onPrimaryContainer,
                contentDesc = "Save private note"
            ) {
                val text = noteInput.text?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    store.addQuickNote(text = text, isTask = false, isPrivate = true)
                    noteInput.setText("")
                    renderVault()
                }
            }
            composerRow.addView(noteInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            })
            composerRow.addView(addNoteBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)))
            col.addView(
                composerRow,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                }
            )

            privateNotesContainer = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            col.addView(
                privateNotesContainer,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )

            renderVault = {
                // Hidden apps list
                hiddenAppsContainer.removeAllViews()
                val hiddenKeys = store.prefs.value.hiddenApps
                val allApps = appsProvider()
                val hiddenEntries = allApps
                    .filter { it.key.storageKey in hiddenKeys }
                    .sortedBy { it.label.lowercase() }

                if (hiddenEntries.isEmpty()) {
                    hiddenAppsContainer.addView(TextView(activity).apply {
                        text = "No hidden apps yet. Tap \"+ Hide App\" or hide any app from its menu."
                        textSize = 13f
                        setTextColor(palette.onSurfaceVariant)
                        setPadding(dp(4), dp(4), dp(4), dp(4))
                    })
                } else {
                    for (entry in hiddenEntries) {
                        val row = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(10), dp(6), dp(6), dp(6))
                            background = OrbitUi.rippleCard(palette.surface, dp(16).toFloat(), palette)
                            setOnClickListener {
                                OrbitUi.haptic(it, HapticPreset.TAP)
                                dialog.dismiss()
                                onLaunchApp(entry, it)
                            }
                        }
                        val icon = ImageView(activity).apply {
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            contentDescription = entry.label
                        }
                        iconPipeline.bind(icon, entry, dp(34))
                        val label = TextView(activity).apply {
                            text = entry.label
                            textSize = 14f
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                            setTextColor(palette.onSurface)
                        }
                        val unhideBtn = makePillButton(
                            context = activity,
                            palette = palette,
                            label = "Unhide",
                            bgColor = palette.surfaceContainerHighest,
                            textColor = palette.onSurfaceVariant,
                            contentDesc = "Unhide ${entry.label}"
                        ) {
                            store.updatePrefs { p -> p.copy(hiddenApps = p.hiddenApps - entry.key.storageKey) }
                            renderVault()
                        }
                        row.addView(icon, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(12) })
                        row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        row.addView(unhideBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)))
                        hiddenAppsContainer.addView(
                            row,
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(6) }
                        )
                    }
                }

                // Private notes list
                privateNotesContainer.removeAllViews()
                val privateNotes = store.notes.value.filter { it.isPrivate }
                if (privateNotes.isEmpty()) {
                    privateNotesContainer.addView(TextView(activity).apply {
                        text = activity.getString(R.string.ws_no_private_notes_yet_notes_saved_here_never)
                        textSize = 13f
                        setTextColor(palette.onSurfaceVariant)
                        setPadding(dp(4), dp(4), dp(4), dp(4))
                    })
                } else {
                    for (note in privateNotes) {
                        val row = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(12), dp(8), dp(4), dp(8))
                            background = OrbitUi.rippleCard(palette.surface, dp(16).toFloat(), palette)
                            setOnClickListener {
                                OrbitUi.haptic(it, HapticPreset.TAP)
                                val clip = ClipData.newPlainText("Private note", note.text).apply {
                                    description.extras = PersistableBundle().apply {
                                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                    }
                                }
                                activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                                Toast.makeText(activity, R.string.ws_copied_privately, Toast.LENGTH_SHORT).show()
                            }
                        }
                        val baseBody = note.text.ifBlank {
                            if (note.attachmentPaths.size == 1) "Photo" else "${note.attachmentPaths.size} photos"
                        }
                        val photoSuffix = if (note.text.isNotBlank() && note.attachmentPaths.isNotEmpty()) {
                            if (note.attachmentPaths.size == 1) " · 1 photo" else " · ${note.attachmentPaths.size} photos"
                        } else {
                            ""
                        }
                        val taskPrefix = when {
                            note.isTask && note.done -> "☑ "
                            note.isTask -> "☐ "
                            else -> ""
                        }
                        val textView = TextView(activity).apply {
                            text = "$taskPrefix$baseBody$photoSuffix"
                            textSize = 13.5f
                            maxLines = 4
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(palette.onSurface)
                        }
                        val moveOutBtn = makePillButton(
                            context = activity,
                            palette = palette,
                            label = "Public",
                            bgColor = palette.surfaceContainerHighest,
                            textColor = palette.onSurfaceVariant,
                            contentDesc = "Move note out of Private Vault"
                        ) {
                            store.setNotePrivate(note.id, false)
                            Toast.makeText(activity, R.string.ws_moved_to_feed_notes, Toast.LENGTH_SHORT).show()
                            renderVault()
                        }
                        val delWrap = FrameLayout(activity).apply {
                            minimumWidth = dp(48)
                            minimumHeight = dp(48)
                            isClickable = true
                            isFocusable = true
                            contentDescription = activity.getString(R.string.ws_delete_private_note)
                            setOnClickListener {
                                OrbitUi.haptic(it, HapticPreset.TICK)
                                store.deleteNote(note.id)
                                renderVault()
                            }
                        }
                        val delIcon = ImageView(activity).apply {
                            setImageDrawable(ContextCompat.getDrawable(activity, R.drawable.ic_delete))
                            setColorFilter(palette.onSurfaceVariant)
                            isDuplicateParentStateEnabled = true
                        }
                        delWrap.addView(delIcon, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))

                        row.addView(textView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginEnd = dp(6)
                        })
                        row.addView(moveOutBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)))
                        row.addView(delWrap, LinearLayout.LayoutParams(dp(48), dp(48)))
                        privateNotesContainer.addView(
                            row,
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(6) }
                        )
                    }
                }
            }

            renderVault()
        }

        sheet.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        sheet.setOnDismissListener {
            if (activeDialog === sheet) activeDialog = null
        }
        activeDialog = sheet
        sheet.show()
    }

    private fun showHideAppPicker(palette: OrbitPalette, onChanged: () -> Unit) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val hidden = store.prefs.value.hiddenApps
        val candidates = appsProvider()
            .filter { it.key.storageKey !in hidden }
            .sortedBy { it.label.lowercase() }

        if (candidates.isEmpty()) {
            Toast.makeText(activity, R.string.ws_all_apps_are_already_hidden, Toast.LENGTH_SHORT).show()
            return
        }

        activePickerDialog?.dismiss()
        val picker = OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = activity.getString(R.string.ws_hide_app_in_vault),
            subtitle = activity.getString(R.string.ws_hidden_apps_are_removed_from_drawer_and_sear)
        ) { dialog, col ->
            for (entry in candidates) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48)
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    background = OrbitUi.rippleCard(palette.surface, dp(14).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(it, HapticPreset.CONFIRM)
                        store.updatePrefs { p -> p.copy(hiddenApps = p.hiddenApps + entry.key.storageKey) }
                        dialog.dismiss()
                        onChanged()
                    }
                }
                val icon = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = entry.label
                }
                iconPipeline.bind(icon, entry, dp(30))
                val name = TextView(activity).apply {
                    text = entry.label
                    textSize = 14f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(palette.onSurface)
                }
                row.addView(icon, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(12) })
                row.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                col.addView(
                    row,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) }
                )
            }
        }
        picker.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        picker.setOnDismissListener {
            if (activePickerDialog === picker) activePickerDialog = null
        }
        activePickerDialog = picker
        picker.show()
    }

    private fun makePillButton(
        context: Context,
        palette: OrbitPalette,
        label: String,
        bgColor: Int,
        textColor: Int,
        contentDesc: String,
        onClick: () -> Unit
    ): FrameLayout {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val pill = TextView(context).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(textColor)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = OrbitUi.rippleCard(bgColor, dp(16).toFloat(), palette)
            isDuplicateParentStateEnabled = true
        }
        return FrameLayout(context).apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            contentDescription = contentDesc
            addView(
                pill,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
            setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TAP)
                onClick()
            }
        }
    }
}

package com.orbit.launcher.settings

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.core.BackupCrypto
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

/**
 * Material 3 bottom sheets for backup export format/encryption selection and passphrase entry
 * during encrypted `.orbit.json` restore.
 */
internal object SettingsBackupDialogs {

    fun showExportOptionsSheet(
        activity: Activity,
        palette: OrbitPalette,
        hasPrivateVaultData: Boolean,
        onStandardExport: () -> Unit,
        onEncryptedExport: (passphrase: CharArray, includePrivateVault: Boolean) -> Unit
    ) {
        lateinit var passphraseInput: EditText
        lateinit var confirmInput: EditText
        var includeVaultSwitch: MaterialSwitch? = null

        val sheet = OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = "Export Orbit Backup",
            subtitle = "Choose standard plaintext JSON or password-protected AES-256 encryption."
        ) { dialog, col ->
            fun inputBg(): GradientDrawable = GradientDrawable().apply {
                cornerRadius = activity.dp(14).toFloat()
                setColor(palette.surfaceContainerHighest)
                setStroke(activity.dp(1), (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
            }

            // Standard plaintext option
            val standardBtn = TextView(activity).apply {
                text = "Standard Backup (.orbit.json)"
                textSize = 14.5f
                gravity = Gravity.CENTER
                minHeight = activity.dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, activity.dp(OrbitRadii.CARD_INNER).toFloat(), palette)
                setPadding(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(12))
                setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TAP)
                    dialog.dismiss()
                    onStandardExport()
                }
            }
            col.addView(
                standardBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(4) }
            )
            col.addView(
                TextView(activity).apply {
                    text = "Portable plaintext layout, settings & snippets. Private Vault notes are always excluded."
                    textSize = 12f
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(activity.dp(4), 0, activity.dp(4), activity.dp(14))
                }
            )

            // Encrypted AES-256 section
            col.addView(
                TextView(activity).apply {
                    text = "Encrypted Backup (AES-256)"
                    textSize = 14f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.primary)
                    setPadding(activity.dp(2), 0, activity.dp(2), activity.dp(6))
                }
            )

            passphraseInput = EditText(activity).apply {
                hint = "Passphrase (min ${BackupCrypto.MIN_PASSPHRASE_LENGTH} chars)"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSingleLine = true
                textSize = 14f
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
                background = inputBg()
            }
            col.addView(
                passphraseInput,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(8) }
            )

            confirmInput = EditText(activity).apply {
                hint = "Confirm passphrase"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSingleLine = true
                textSize = 14f
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
                background = inputBg()
            }
            col.addView(
                confirmInput,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(8) }
            )

            if (hasPrivateVaultData) {
                val vaultRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(activity.dp(4), activity.dp(4), activity.dp(4), activity.dp(10))
                }
                val vaultTextCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                vaultTextCol.addView(TextView(activity).apply {
                    text = "Include Private Vault"
                    textSize = 13.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                })
                vaultTextCol.addView(TextView(activity).apply {
                    text = "Hidden apps & private notes encrypted with this passphrase"
                    textSize = 11.5f
                    setTextColor(palette.onSurfaceVariant)
                })
                val sw = MaterialSwitch(activity).apply { isChecked = false }
                includeVaultSwitch = sw
                vaultRow.addView(vaultTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                vaultRow.addView(sw)
                col.addView(vaultRow)
            }

            val encryptedBtn = TextView(activity).apply {
                text = "Export Encrypted Backup"
                textSize = 14.5f
                gravity = Gravity.CENTER
                minHeight = activity.dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(palette.primaryContainer, activity.dp(OrbitRadii.PILL).toFloat(), palette)
                setPadding(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(12))
                setOnClickListener {
                    val p1 = passphraseInput.text
                    val p2 = confirmInput.text
                    val p1Chars = if (p1 != null) CharArray(p1.length) { i -> p1[i] } else CharArray(0)
                    val p2Chars = if (p2 != null) CharArray(p2.length) { i -> p2[i] } else CharArray(0)
                    if (p1Chars.size < BackupCrypto.MIN_PASSPHRASE_LENGTH) {
                        p1Chars.fill('\u0000')
                        p2Chars.fill('\u0000')
                        Toast.makeText(
                            activity,
                            "Passphrase must be at least ${BackupCrypto.MIN_PASSPHRASE_LENGTH} characters",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnClickListener
                    }
                    if (!p1Chars.contentEquals(p2Chars)) {
                        p1Chars.fill('\u0000')
                        p2Chars.fill('\u0000')
                        Toast.makeText(activity, "Passphrases do not match", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    p2Chars.fill('\u0000')
                    p1?.clear()
                    p2?.clear()
                    val includeVault = includeVaultSwitch?.isChecked == true
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    dialog.dismiss()
                    onEncryptedExport(p1Chars, includeVault)
                }
            }
            col.addView(
                encryptedBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        sheet.show()
    }

    fun showDecryptPassphraseSheet(
        activity: Activity,
        palette: OrbitPalette,
        onPassphraseEntered: (CharArray) -> Unit
    ) {
        val sheet = OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = "Unlock Encrypted Backup",
            subtitle = "Enter the passphrase used when this AES-256 backup was exported."
        ) { dialog, col ->
            val passphraseInput = EditText(activity).apply {
                hint = "Backup passphrase"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSingleLine = true
                textSize = 14.5f
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = activity.dp(14).toFloat()
                    setColor(palette.surfaceContainerHighest)
                    setStroke(activity.dp(1), (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
                }
            }
            col.addView(
                passphraseInput,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(12) }
            )

            val unlockBtn = TextView(activity).apply {
                text = "Decrypt & Restore"
                textSize = 14.5f
                gravity = Gravity.CENTER
                minHeight = activity.dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(palette.primaryContainer, activity.dp(OrbitRadii.PILL).toFloat(), palette)
                setPadding(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(12))
                setOnClickListener {
                    val editable = passphraseInput.text
                    if (editable.isNullOrEmpty()) {
                        Toast.makeText(activity, "Enter your backup passphrase", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val chars = CharArray(editable.length) { i -> editable[i] }
                    editable.clear()
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    dialog.dismiss()
                    onPassphraseEntered(chars)
                }
            }
            col.addView(
                unlockBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        sheet.show()
    }
}

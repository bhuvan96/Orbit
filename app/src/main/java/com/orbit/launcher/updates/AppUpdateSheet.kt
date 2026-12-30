package com.orbit.launcher.updates

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Material 3 Expressive bottom sheet and Home banner helpers for Orbit's in-app GitHub Releases
 * updater.
 */
object AppUpdateSheet {

    fun show(
        activity: AppCompatActivity,
        palette: OrbitPalette,
        store: OrbitStore,
        engine: AppUpdateEngine,
        onInstallApk: (String) -> Unit,
        onExportBackupFirst: () -> Unit,
        onConfigChanged: () -> Unit
    ) {
        lateinit var statusContainer: LinearLayout
        lateinit var tokenRowSubtitle: TextView
        lateinit var tokenClearBtn: TextView
        lateinit var repoRowSubtitle: TextView
        var lastRenderedKey = ""

        val dialog = OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = activity.getString(R.string.updates_title),
            subtitle = activity.getString(
                R.string.updates_subtitle_format,
                engine.currentVersionName,
                engine.currentVersionCode,
                engine.repoSlug()
            )
        ) { sheet, col ->
            statusContainer = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            col.addView(
                statusContainer,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(12) }
            )

            // Compact settings section
            val autoRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(activity.dp(14), activity.dp(10), activity.dp(12), activity.dp(10))
                background = OrbitUi.segmentedCard(
                    fillColor = palette.surfaceContainerHigh,
                    pos = OrbitUi.SegmentPos.TOP,
                    largePx = activity.dp(OrbitRadii.CARD_OUTER).toFloat(),
                    smallPx = activity.dp(OrbitRadii.CARD_INNER).toFloat(),
                    palette = palette
                )
            }
            val autoText = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            autoText.addView(TextView(activity).apply {
                text = activity.getString(R.string.updates_auto_check_title)
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
            })
            autoText.addView(TextView(activity).apply {
                text = activity.getString(R.string.updates_auto_check_subtitle)
                textSize = 11.5f
                setTextColor(palette.onSurfaceVariant)
            })
            val autoSwitch = MaterialSwitch(activity).apply {
                isChecked = store.prefs.value.autoCheckUpdatesEnabled
                setOnCheckedChangeListener { _, checked ->
                    store.updatePrefs { it.copy(autoCheckUpdatesEnabled = checked) }
                    onConfigChanged()
                }
            }
            autoRow.addView(autoText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            autoRow.addView(autoSwitch)
            col.addView(
                autoRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(2) }
            )

            // GitHub Token row
            val tokenRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(activity.dp(14), activity.dp(10), activity.dp(12), activity.dp(10))
                background = OrbitUi.segmentedCard(
                    fillColor = palette.surfaceContainerHigh,
                    pos = OrbitUi.SegmentPos.MIDDLE,
                    largePx = activity.dp(OrbitRadii.CARD_OUTER).toFloat(),
                    smallPx = activity.dp(OrbitRadii.CARD_INNER).toFloat(),
                    palette = palette
                )
            }
            val tokenText = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            tokenText.addView(TextView(activity).apply {
                text = activity.getString(R.string.updates_token_title)
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
            })
            tokenRowSubtitle = TextView(activity).apply {
                text = engine.tokenStore.maskedTokenPreview() ?: activity.getString(R.string.updates_token_unset)
                textSize = 11.5f
                setTextColor(palette.onSurfaceVariant)
            }
            tokenText.addView(tokenRowSubtitle)
            tokenClearBtn = smallChipButton(activity, palette, "Clear", accent = false) {
                engine.tokenStore.clearToken()
                tokenRowSubtitle.text = activity.getString(R.string.updates_token_unset)
                tokenClearBtn.visibility = View.GONE
                Toast.makeText(activity, "GitHub token cleared", Toast.LENGTH_SHORT).show()
                onConfigChanged()
            }.apply {
                visibility = if (engine.tokenStore.hasToken()) View.VISIBLE else View.GONE
            }
            val tokenSetBtn = smallChipButton(
                activity,
                palette,
                if (engine.tokenStore.hasToken()) "Update" else "Set",
                accent = !engine.tokenStore.hasToken()
            ) {
                showTokenEditorDialog(activity, palette, engine) {
                    tokenRowSubtitle.text = engine.tokenStore.maskedTokenPreview()
                        ?: activity.getString(R.string.updates_token_unset)
                    tokenClearBtn.visibility = if (engine.tokenStore.hasToken()) View.VISIBLE else View.GONE
                    onConfigChanged()
                    activity.lifecycleScope.launch { engine.checkForUpdates(force = true) }
                }
            }
            tokenRow.addView(tokenText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tokenRow.addView(tokenClearBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = activity.dp(6)
            })
            tokenRow.addView(tokenSetBtn)
            col.addView(
                tokenRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(2) }
            )

            // Repository slug row
            val repoRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(activity.dp(14), activity.dp(10), activity.dp(12), activity.dp(10))
                background = OrbitUi.segmentedCard(
                    fillColor = palette.surfaceContainerHigh,
                    pos = OrbitUi.SegmentPos.BOTTOM,
                    largePx = activity.dp(OrbitRadii.CARD_OUTER).toFloat(),
                    smallPx = activity.dp(OrbitRadii.CARD_INNER).toFloat(),
                    palette = palette
                )
            }
            val repoText = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            repoText.addView(TextView(activity).apply {
                text = activity.getString(R.string.updates_repo_title)
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
            })
            repoRowSubtitle = TextView(activity).apply {
                text = engine.repoSlug()
                textSize = 11.5f
                setTextColor(palette.onSurfaceVariant)
            }
            repoText.addView(repoRowSubtitle)
            val repoEditBtn = smallChipButton(activity, palette, "Edit", accent = false) {
                showRepoEditorDialog(activity, palette, engine) {
                    repoRowSubtitle.text = engine.repoSlug()
                    onConfigChanged()
                    activity.lifecycleScope.launch { engine.checkForUpdates(force = true) }
                }
            }
            repoRow.addView(repoText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            repoRow.addView(repoEditBtn)
            col.addView(repoRow)
        }

        val collectJob = activity.lifecycleScope.launch {
            engine.state.collect { state ->
                tokenRowSubtitle.text = engine.tokenStore.maskedTokenPreview()
                    ?: activity.getString(R.string.updates_token_unset)
                tokenClearBtn.visibility = if (engine.tokenStore.hasToken()) View.VISIBLE else View.GONE
                val stateKey = when (state) {
                    is AppUpdateState.NeedsToken -> "needs_token:${state.repo}:${state.message}"
                    else -> state.toString()
                }
                if (stateKey == lastRenderedKey && state is AppUpdateState.NeedsToken) {
                    return@collect
                }
                lastRenderedKey = stateKey
                renderStatusCard(
                    activity = activity,
                    container = statusContainer,
                    palette = palette,
                    engine = engine,
                    state = state,
                    onInstallApk = onInstallApk,
                    onExportBackupFirst = {
                        dialog.dismiss()
                        onExportBackupFirst()
                    },
                    onTokenSaved = {
                        tokenRowSubtitle.text = engine.tokenStore.maskedTokenPreview()
                            ?: activity.getString(R.string.updates_token_unset)
                        tokenClearBtn.visibility = if (engine.tokenStore.hasToken()) View.VISIBLE else View.GONE
                        onConfigChanged()
                    }
                )
            }
        }
        dialog.setOnDismissListener { collectJob.cancel() }
        dialog.show()

        if (engine.state.value is AppUpdateState.Idle) {
            activity.lifecycleScope.launch { engine.checkForUpdates(force = true) }
        }
    }

    fun buildHomeUpdateBanner(
        context: Context,
        palette: OrbitPalette,
        release: AppUpdateRelease,
        onDismiss: () -> Unit,
        onUpdateClick: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(14), context.dp(8), context.dp(10), context.dp(8))
        elevation = context.dp(6).toFloat()
        background = OrbitUi.frostedCard(palette, context.dp(20).toFloat(), context.dp(1), elevated = true)
        val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(context).apply {
            text = context.getString(R.string.updates_banner_title, release.versionName)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        textCol.addView(TextView(context).apply {
            text = context.getString(R.string.updates_banner_subtitle)
            textSize = 11.5f
            setTextColor(palette.onSurfaceVariant)
        })
        addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(context).apply {
            text = context.getString(R.string.ws_later)
            textSize = 12.5f
            minHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
            minWidth = context.dp(OrbitSpacing.MIN_TOUCH_DP)
            gravity = Gravity.CENTER
            setPadding(context.dp(10), context.dp(6), context.dp(10), context.dp(6))
            setTextColor(palette.onSurfaceVariant)
            background = OrbitUi.rippleCard(0x00000000, context.dp(16).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                onDismiss()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = context.dp(4)
        })
        addView(TextView(context).apply {
            text = context.getString(R.string.updates_banner_action)
            textSize = 12.5f
            minHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
            minWidth = context.dp(OrbitSpacing.MIN_TOUCH_DP)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(14), context.dp(6), context.dp(14), context.dp(6))
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(18).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                onUpdateClick()
            }
        })
    }

    private fun renderStatusCard(
        activity: AppCompatActivity,
        container: LinearLayout,
        palette: OrbitPalette,
        engine: AppUpdateEngine,
        state: AppUpdateState,
        onInstallApk: (String) -> Unit,
        onExportBackupFirst: () -> Unit,
        onTokenSaved: () -> Unit
    ) {
        if (state is AppUpdateState.Downloading) {
            val existingCard = container.getChildAt(0) as? LinearLayout
            val existingTitle = existingCard?.getTag(R.id.orbit_update_title_tag) as? TextView
            val existingBody = existingCard?.getTag(R.id.orbit_update_body_tag) as? TextView
            val existingBar = existingCard?.getTag(R.id.orbit_update_bar_tag) as? ProgressBar
            val total = state.totalBytes
            val pct = if (total > 0L) ((state.downloadedBytes * 100L) / total).toInt().coerceIn(0, 100) else 0
            val progressText = if (total > 0L) {
                "${formatMb(state.downloadedBytes)} / ${formatMb(total)} ($pct%)"
            } else {
                formatMb(state.downloadedBytes)
            }
            if (existingTitle != null && existingBody != null && existingBar != null) {
                existingTitle.text = "Downloading ${state.release.tagName}…"
                existingBody.text = progressText
                existingBar.isIndeterminate = total <= 0L
                existingBar.progress = pct
                return
            }
        }
        container.removeAllViews()
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(14), activity.dp(14), activity.dp(14), activity.dp(14))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = OrbitUi.SegmentPos.SINGLE,
                largePx = activity.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = activity.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
        }

        when (state) {
            AppUpdateState.Idle -> {
                card.addView(statusTitle(activity, palette, "Ready to check for updates"))
                card.addView(primaryButton(activity, palette, activity.getString(R.string.updates_check)) {
                    activity.lifecycleScope.launch { engine.checkForUpdates(force = true) }
                })
            }

            AppUpdateState.Checking -> {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(
                    ProgressBar(activity).apply { isIndeterminate = true },
                    LinearLayout.LayoutParams(activity.dp(24), activity.dp(24)).apply {
                        marginEnd = activity.dp(12)
                    }
                )
                row.addView(TextView(activity).apply {
                    text = activity.getString(R.string.updates_checking)
                    textSize = 14f
                    setTextColor(palette.onSurface)
                })
                card.addView(row)
            }

            is AppUpdateState.UpToDate -> {
                card.addView(statusTitle(activity, palette, activity.getString(R.string.updates_up_to_date)))
                card.addView(statusBody(activity, palette, "You're running the latest release (v${state.currentVersion})."))
                card.addView(secondaryButton(activity, palette, activity.getString(R.string.updates_check)) {
                    activity.lifecycleScope.launch { engine.checkForUpdates(force = true) }
                })
            }

            is AppUpdateState.Available -> {
                val rel = state.release
                val sizeLabel = if (rel.assetSizeBytes > 0L) " • ${formatMb(rel.assetSizeBytes)}" else ""
                val kindLabel = if (rel.isReleaseSignedApk) "Release APK" else "Debug APK"
                card.addView(statusTitle(activity, palette, "${rel.title} available"))
                card.addView(statusBody(activity, palette, "$kindLabel$sizeLabel • Replaces v${state.currentVersion}"))
                if (rel.releaseNotes.isNotBlank()) {
                    val notesScroll = ScrollView(activity).apply {
                        addView(TextView(activity).apply {
                            text = rel.releaseNotes
                            textSize = 12f
                            setTextColor(palette.onSurfaceVariant)
                            setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(8))
                        })
                        background = GradientDrawable().apply {
                            cornerRadius = activity.dp(12).toFloat()
                            setColor(palette.surfaceContainerHighest)
                        }
                    }
                    card.addView(
                        notesScroll,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            activity.dp(120)
                        ).apply { bottomMargin = activity.dp(10) }
                    )
                }
                card.addView(primaryButton(activity, palette, activity.getString(R.string.updates_download)) {
                    engine.startDownload(activity.lifecycleScope, rel)
                })
                if (rel.htmlUrl.isNotBlank()) {
                    card.addView(
                        secondaryButton(activity, palette, activity.getString(R.string.updates_view_github)) {
                            runCatching {
                                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rel.htmlUrl)))
                            }
                        },
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = activity.dp(6) }
                    )
                }
            }

            is AppUpdateState.Downloading -> {
                val total = state.totalBytes
                val pct = if (total > 0L) ((state.downloadedBytes * 100L) / total).toInt().coerceIn(0, 100) else 0
                val titleView = statusTitle(activity, palette, "Downloading ${state.release.tagName}…")
                val progressText = if (total > 0L) {
                    "${formatMb(state.downloadedBytes)} / ${formatMb(total)} ($pct%)"
                } else {
                    formatMb(state.downloadedBytes)
                }
                val bodyView = statusBody(activity, palette, progressText)
                val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                    isIndeterminate = total <= 0L
                    max = 100
                    progress = pct
                }
                card.setTag(R.id.orbit_update_title_tag, titleView)
                card.setTag(R.id.orbit_update_body_tag, bodyView)
                card.setTag(R.id.orbit_update_bar_tag, bar)
                card.addView(titleView)
                card.addView(bodyView)
                card.addView(
                    bar,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        activity.dp(8)
                    ).apply { bottomMargin = activity.dp(12) }
                )
                card.addView(secondaryButton(activity, palette, activity.getString(R.string.updates_cancel)) {
                    engine.cancelDownload()
                })
            }

            is AppUpdateState.ReadyToInstall -> {
                card.addView(statusTitle(activity, palette, "${state.release.title} ready to install"))
                card.addView(
                    TextView(activity).apply {
                        val resId = if (state.sha256MatchedExpected) {
                            R.string.updates_sha_verified
                        } else {
                            R.string.updates_sha_computed
                        }
                        text = activity.getString(resId, state.verifiedSha256.take(12))
                        textSize = 12f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(if (state.sha256MatchedExpected) palette.primary else palette.onSurfaceVariant)
                        setPadding(0, 0, 0, activity.dp(8))
                    }
                )
                if (!state.signatureMatchesInstalled) {
                    val warnBox = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(activity.dp(10), activity.dp(10), activity.dp(10), activity.dp(10))
                        background = GradientDrawable().apply {
                            cornerRadius = activity.dp(12).toFloat()
                            setColor(palette.errorContainer)
                        }
                    }
                    warnBox.addView(TextView(activity).apply {
                        text = activity.getString(R.string.updates_sig_mismatch_title)
                        textSize = 12.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(palette.onErrorContainer)
                    })
                    warnBox.addView(TextView(activity).apply {
                        text = activity.getString(R.string.updates_sig_mismatch_body)
                        textSize = 11.5f
                        setTextColor(palette.onErrorContainer)
                        setPadding(0, activity.dp(3), 0, activity.dp(8))
                    })
                    warnBox.addView(secondaryButton(activity, palette, activity.getString(R.string.updates_export_backup_first)) {
                        onExportBackupFirst()
                    })
                    card.addView(
                        warnBox,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = activity.dp(10) }
                    )
                }
                card.addView(primaryButton(activity, palette, activity.getString(R.string.updates_install)) {
                    onInstallApk(state.apkFilePath)
                })
            }

            is AppUpdateState.NeedsToken -> {
                card.addView(statusTitle(activity, palette, "Private repository access"))
                card.addView(statusBody(activity, palette, state.message))
                card.addView(statusBody(activity, palette, activity.getString(R.string.updates_token_guide, state.repo)))
                val input = passwordInput(activity, palette, activity.getString(R.string.updates_token_hint))
                card.addView(
                    input,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = activity.dp(10) }
                )
                card.addView(primaryButton(activity, palette, activity.getString(R.string.updates_token_save_check)) {
                    val saved = engine.tokenStore.saveToken(input.text?.toString().orEmpty())
                    input.text?.clear()
                    if (!saved) {
                        Toast.makeText(activity, "Paste a valid GitHub access token", Toast.LENGTH_SHORT).show()
                        return@primaryButton
                    }
                    onTokenSaved()
                    activity.lifecycleScope.launch { engine.checkForUpdates(force = true) }
                })
            }

            is AppUpdateState.Error -> {
                card.addView(statusTitle(activity, palette, "Update check failed"))
                card.addView(statusBody(activity, palette, state.message))
                if (state.canRetry) {
                    card.addView(primaryButton(activity, palette, activity.getString(R.string.updates_retry)) {
                        activity.lifecycleScope.launch { engine.checkForUpdates(force = true) }
                    })
                }
            }
        }
        container.addView(card)
    }

    private fun showTokenEditorDialog(
        activity: AppCompatActivity,
        palette: OrbitPalette,
        engine: AppUpdateEngine,
        onSaved: () -> Unit
    ) {
        OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = activity.getString(R.string.updates_token_title),
            subtitle = activity.getString(R.string.updates_token_guide, engine.repoSlug())
        ) { sheet, col ->
            val input = passwordInput(activity, palette, activity.getString(R.string.updates_token_hint))
            col.addView(
                input,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(10) }
            )
            col.addView(primaryButton(activity, palette, activity.getString(R.string.updates_token_save_check)) {
                val ok = engine.tokenStore.saveToken(input.text?.toString().orEmpty())
                input.text?.clear()
                if (!ok) {
                    Toast.makeText(activity, "Paste a valid GitHub access token", Toast.LENGTH_SHORT).show()
                    return@primaryButton
                }
                sheet.dismiss()
                onSaved()
            })
        }.show()
    }

    private fun showRepoEditorDialog(
        activity: AppCompatActivity,
        palette: OrbitPalette,
        engine: AppUpdateEngine,
        onSaved: () -> Unit
    ) {
        OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = activity.getString(R.string.updates_repo_title),
            subtitle = "Use owner/repo format (for example, bhuvan96/Orbit)."
        ) { sheet, col ->
            val input = EditText(activity).apply {
                setText(engine.repoSlug())
                hint = "owner/repo"
                isSingleLine = true
                textSize = 14f
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
                background = inputBg(activity, palette)
            }
            col.addView(
                input,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(10) }
            )
            col.addView(primaryButton(activity, palette, "Save & Check") {
                val ok = engine.tokenStore.saveRepoSlug(input.text?.toString().orEmpty())
                if (!ok) {
                    Toast.makeText(activity, "Enter a valid owner/repo slug", Toast.LENGTH_SHORT).show()
                    return@primaryButton
                }
                sheet.dismiss()
                onSaved()
            })
        }.show()
    }

    private fun statusTitle(context: Context, palette: OrbitPalette, text: String): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
            setPadding(0, 0, 0, context.dp(4))
        }

    private fun statusBody(context: Context, palette: OrbitPalette, text: String): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
            setPadding(0, 0, 0, context.dp(10))
        }

    private fun passwordInput(context: Context, palette: OrbitPalette, hintText: String): EditText =
        EditText(context).apply {
            hint = hintText
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
            textSize = 14f
            setTextColor(palette.onSurface)
            setHintTextColor(palette.onSurfaceVariant)
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
            background = inputBg(context, palette)
        }

    private fun inputBg(context: Context, palette: OrbitPalette): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = context.dp(14).toFloat()
            setColor(palette.surfaceContainerHighest)
            setStroke(context.dp(1), (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }

    private fun primaryButton(
        context: Context,
        palette: OrbitPalette,
        label: String,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(palette.onPrimaryContainer)
        background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(OrbitRadii.PILL).toFloat(), palette)
        setPadding(context.dp(16), context.dp(11), context.dp(16), context.dp(11))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener {
            OrbitUi.haptic(it, HapticPreset.TAP)
            onClick()
        }
    }

    private fun secondaryButton(
        context: Context,
        palette: OrbitPalette,
        label: String,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        textSize = 13.5f
        gravity = Gravity.CENTER
        minHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(palette.onSurface)
        background = OrbitUi.rippleCard(palette.surfaceContainerHighest, context.dp(OrbitRadii.PILL).toFloat(), palette)
        setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener {
            OrbitUi.haptic(it, HapticPreset.TAP)
            onClick()
        }
    }

    private fun smallChipButton(
        context: Context,
        palette: OrbitPalette,
        label: String,
        accent: Boolean,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        textSize = 12.5f
        gravity = Gravity.CENTER
        minHeight = context.dp(36)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (accent) palette.onPrimaryContainer else palette.onSurface)
        background = OrbitUi.rippleCard(
            if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
            context.dp(OrbitRadii.CHIP).toFloat(),
            palette
        )
        setPadding(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
        setOnClickListener {
            OrbitUi.haptic(it, HapticPreset.TAP)
            onClick()
        }
    }

    private fun formatMb(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", (bytes / (1024.0 * 1024.0)).coerceAtLeast(0.1))
}

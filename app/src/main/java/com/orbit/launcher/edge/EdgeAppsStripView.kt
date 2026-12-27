package com.orbit.launcher.edge

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.AppGraph
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.SmartAppPredictor
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import com.orbit.launcher.smartspace.hasExternalMediaAudioConnected
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

internal object EdgeAppsStripView {

    fun buildOtpCard(
        ctx: Context,
        palette: OrbitPalette,
        code: String,
        appLabel: String,
        onCopyOtp: (anchor: View, rawCode: String) -> Unit
    ): View {
        val spaced = EdgeFlickPolicy.formatOtpCodeSpaced(code)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(10))
            background = OrbitUi.rippleCard(palette.primaryContainer, ctx.dp(18).toFloat(), palette)
            setOnClickListener {
                onCopyOtp(this, code)
            }
        }

        val icon = ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_lock))
            setColorFilter(palette.onPrimaryContainer)
        }
        card.addView(icon, LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20)).apply {
            marginEnd = ctx.dp(10)
        })

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        textCol.addView(TextView(ctx).apply {
            text = spaced
            textSize = 16.5f
            typeface = Typeface.MONOSPACE
            setTextColor(palette.onPrimaryContainer)
        })
        if (appLabel.isNotBlank()) {
            textCol.addView(TextView(ctx).apply {
                text = "Code from $appLabel"
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor((0xCC shl 24) or (palette.onPrimaryContainer and 0x00FFFFFF))
            })
        }
        card.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val copyChip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(10), ctx.dp(6), ctx.dp(10), ctx.dp(6))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(12).toFloat()
                setColor((0x24 shl 24) or (palette.onPrimaryContainer and 0x00FFFFFF))
            }
            addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_copy))
                setColorFilter(palette.onPrimaryContainer)
            }, LinearLayout.LayoutParams(ctx.dp(14), ctx.dp(14)).apply { marginEnd = ctx.dp(4) })
            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.ws_copy)
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
            })
        }
        card.addView(copyChip)
        return card
    }

    fun buildQuickAppsSection(
        ctx: Context,
        graph: AppGraph,
        palette: OrbitPalette,
        currentForegroundPackage: String?,
        onLaunchApp: (AppEntry) -> Unit
    ): View {
        val prefs = graph.store.prefs.value
        val allApps = graph.catalog.snapshot.value.apps
        val visibleApps = allApps.filter { it.key.storageKey !in prefs.hiddenApps }
        val predCtx = SmartAppPredictor.resolveContext(
            nowMs = System.currentTimeMillis(),
            audioConnected = graph.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
        )
        val predResult = SmartAppPredictor.predict(
            candidates = visibleApps,
            launchCounts = graph.store.launchCounts.value,
            recentLaunches = graph.store.recentLaunches.value,
            routineStats = graph.store.routineStats.value,
            context = predCtx,
            limit = 8
        )
        val resolved = EdgeFlickPolicy.resolveQuickApps(
            allApps = allApps,
            pinnedKeys = prefs.edgeFlickPinnedApps,
            predicted = predResult.apps,
            hiddenApps = prefs.hiddenApps,
            currentForegroundPackage = currentForegroundPackage,
            limit = EdgeFlickPolicy.MAX_PINNED_APPS
        )

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val header = TextView(ctx).apply {
            text = if (predResult.isContextual) "Apps • ${predResult.contextLabel}" else "Quick Apps"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
            setPadding(ctx.dp(2), 0, ctx.dp(2), ctx.dp(6))
        }
        container.addView(header)

        if (resolved.isEmpty()) {
            container.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.ws_apps_loading)
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
            })
            return container
        }

        graph.iconPipeline.updateStyle(IconRenderStyle.from(prefs, palette))

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        resolved.forEachIndexed { index, app ->
            val tile = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(ctx.dp(2), ctx.dp(6), ctx.dp(2), ctx.dp(6))
                background = OrbitUi.rippleCard(0x00000000, ctx.dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    onLaunchApp(app)
                }
            }
            val iconView = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = app.label
            }
            graph.iconPipeline.bind(iconView, app, ctx.dp(44))
            val labelView = TextView(ctx).apply {
                text = app.label
                textSize = 10.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setTextColor(palette.onSurface)
                setPadding(0, ctx.dp(4), 0, 0)
            }
            tile.addView(iconView, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)))
            tile.addView(labelView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            row.addView(
                tile,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index < resolved.lastIndex) marginEnd = ctx.dp(4)
                }
            )
        }
        container.addView(row)
        return container
    }

    fun buildSplitNudgeBanner(
        ctx: Context,
        graph: AppGraph,
        palette: OrbitPalette,
        suggestion: SplitPairSuggestion,
        hiddenApps: Set<String>,
        onLaunchSplitPair: (String, String) -> Unit,
        onDismissSplitPair: (String, String) -> Unit
    ): View? {
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        if (suggestion.appAPackage in hiddenPkgs || suggestion.appBPackage in hiddenPkgs) {
            return null
        }
        val apps = graph.catalog.snapshot.value.apps
        val entryA = apps.firstOrNull {
            it.key.packageName == suggestion.appAPackage && it.key.storageKey !in hiddenApps
        } ?: return null
        val entryB = apps.firstOrNull {
            it.key.packageName == suggestion.appBPackage && it.key.storageKey !in hiddenApps
        } ?: return null

        graph.iconPipeline.updateStyle(IconRenderStyle.from(graph.store.prefs.value, palette))

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(10), ctx.dp(8), ctx.dp(8), ctx.dp(8))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(16).toFloat()
                setColor((0x20 shl 24) or (palette.primary and 0x00FFFFFF))
                setStroke(ctx.dp(1), (0x44 shl 24) or (palette.primary and 0x00FFFFFF))
            }
        }

        val iconA = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val iconB = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        graph.iconPipeline.bind(iconA, entryA, ctx.dp(24))
        graph.iconPipeline.bind(iconB, entryB, ctx.dp(24))

        card.addView(iconA, LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)))
        card.addView(iconB, LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)).apply {
            marginStart = ctx.dp(4)
            marginEnd = ctx.dp(8)
        })

        card.addView(TextView(ctx).apply {
            text = "Split: ${entryA.label} + ${entryB.label}"
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        card.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.ws_pair)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onPrimaryContainer)
            setPadding(ctx.dp(10), ctx.dp(5), ctx.dp(10), ctx.dp(5))
            background = OrbitUi.rippleCard(palette.primaryContainer, ctx.dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                onLaunchSplitPair(suggestion.appAPackage, suggestion.appBPackage)
            }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = ctx.dp(6)
        })

        card.addView(ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_close))
            setColorFilter(palette.onSurfaceVariant)
            contentDescription = ctx.getString(R.string.ws_dismiss_split_suggestion)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(5))
            background = OrbitUi.rippleCard(0x00000000, ctx.dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                card.visibility = View.GONE
                onDismissSplitPair(suggestion.appAPackage, suggestion.appBPackage)
            }
        }, LinearLayout.LayoutParams(ctx.dp(26), ctx.dp(26)).apply {
            marginStart = ctx.dp(4)
        })

        return card
    }
}

package com.os4.musiccover.ui.screen.features

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.os4.musiccover.R
import com.os4.musiccover.app.LockShadeBgStorage
import com.os4.musiccover.app.LockShadeStyleActivity
import com.os4.musiccover.app.LockShadeUiConfig
import com.os4.musiccover.app.ModuleBridge
import com.os4.musiccover.app.SettingsStore
import com.os4.musiccover.ui.util.AppCard
import com.os4.musiccover.ui.util.AppDialog
import com.os4.musiccover.ui.util.AppDialogButton
import com.os4.musiccover.ui.util.AppDialogButtonRole
import com.os4.musiccover.ui.util.AppDropdownPreference
import com.os4.musiccover.ui.util.FoldUnder
import com.os4.musiccover.ui.util.LocalOs4Ui
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.ui.util.firstCard
import com.os4.musiccover.ui.util.nextCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/**
 * Main LockShade settings screen: mutually exclusive style selector (Soft Glass vs. Classic
 * Gaussian Blur), each unfolding its dedicated detail sub-page entry, plus the shared
 * background image source settings.
 */
@Composable
internal fun LockShadePageView(
    isBlurEnabled: Boolean,
    refreshKey: Int,
    extraBottomPadding: Dp = 0.dp,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var module by remember { mutableStateOf(ModuleBridge.initialState()) }
    val migrated by SettingsStore.migratedState.collectAsState()
    var asked by remember { mutableStateOf(false) }
    val lost by ModuleBridge.lost.collectAsState()

    LaunchedEffect(lost) {
        if (lost > 0) {
            module = module.copy(alive = false)
            asked = false
        }
    }
    LaunchedEffect(refreshKey, lost) {
        module = ModuleBridge.queryAlive(context)
        asked = true
    }

    var draft by remember(module.lockShadeConfig) {
        mutableStateOf(LockShadeUiConfig.fromJson(module.lockShadeConfig))
    }
    var confirmReset by remember { mutableStateOf(false) }
    var imageTick by remember { mutableIntStateOf(0) }
    var pendingSlot by remember { mutableStateOf(LockShadeBgStorage.SLOT_SHARED) }

    val enabled = module.alive || migrated

    fun persistConfig(updated: LockShadeUiConfig) {
        val clean = updated.normalized()
        draft = clean
        val json = clean.toJson()
        module = module.copy(lockShadeConfig = json)
        ModuleBridge.setLockShadeConfig(context, json)
    }

    val persistErr = stringResource(R.string.lockshade_bg_import_failed)

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val slot = pendingSlot
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                LockShadeBgStorage.importImage(context, uri, slot)
            }
            if (ok) {
                imageTick++
                persistConfig(draft.copy(bgRev = draft.bgRev + 1))
            } else {
                Toast.makeText(
                    context,
                    persistErr,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    val sharedHas = remember(imageTick) {
        LockShadeBgStorage.hasImage(context, LockShadeBgStorage.SLOT_SHARED)
    }
    val portHas = remember(imageTick) {
        LockShadeBgStorage.hasImage(context, LockShadeBgStorage.SLOT_PORTRAIT)
    }
    val landHas = remember(imageTick) {
        LockShadeBgStorage.hasImage(context, LockShadeBgStorage.SLOT_LANDSCAPE)
    }

    val isSoftGlass = draft.shadeStyle == LockShadeUiConfig.STYLE_SOFT_GLASS
    val isClassicBlur = draft.shadeStyle == LockShadeUiConfig.STYLE_CLASSIC_BLUR

    PageScaffold(
        title = stringResource(R.string.lockshade_page_title),
        isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding,
        onBack = onBack,
        actions = {
            ResetActionButton(
                enabled = enabled,
                holdDownState = confirmReset,
                onClick = { confirmReset = true },
            )
        },
        dialogs = {
            ResetConfirmDialog(
                show = confirmReset,
                onDismiss = { confirmReset = false },
                onConfirm = {
                    persistConfig(LockShadeUiConfig.DEFAULT.copy(bgRev = draft.bgRev))
                    confirmReset = false
                },
            )
        },
    ) {
        item(key = "style") {
            AppCard(modifier = Modifier.firstCard()) {
                SmallTitle(stringResource(R.string.lockshade_section_style))
                SwitchPreference(
                    title = stringResource(R.string.lockshade_style_soft_glass),
                    summary = stringResource(R.string.lockshade_style_soft_glass_summary),
                    checked = isSoftGlass,
                    enabled = enabled,
                    onCheckedChange = { checked ->
                        val next = if (checked) {
                            LockShadeUiConfig.STYLE_SOFT_GLASS
                        } else {
                            LockShadeUiConfig.STYLE_CLASSIC_BLUR
                        }
                        persistConfig(draft.copy(shadeStyle = next))
                    },
                )
                FoldUnder(visible = isSoftGlass, settled = asked) {
                    ArrowPreference(
                        title = stringResource(R.string.lockshade_style_soft_glass_entry),
                        summary = stringResource(R.string.lockshade_style_soft_glass_entry_summary),
                        enabled = enabled,
                        onClick = {
                            context.startActivity(
                                LockShadeStyleActivity.createIntent(
                                    context,
                                    LockShadeUiConfig.STYLE_SOFT_GLASS,
                                ),
                            )
                        },
                    )
                }
                SwitchPreference(
                    title = stringResource(R.string.lockshade_style_classic_blur),
                    summary = stringResource(R.string.lockshade_style_classic_blur_summary),
                    checked = isClassicBlur,
                    enabled = enabled,
                    onCheckedChange = { checked ->
                        val next = if (checked) {
                            LockShadeUiConfig.STYLE_CLASSIC_BLUR
                        } else {
                            LockShadeUiConfig.STYLE_SOFT_GLASS
                        }
                        persistConfig(draft.copy(shadeStyle = next))
                    },
                )
                FoldUnder(visible = isClassicBlur, settled = asked) {
                    ArrowPreference(
                        title = stringResource(R.string.lockshade_style_classic_blur_entry),
                        summary = stringResource(R.string.lockshade_style_classic_blur_entry_summary),
                        enabled = enabled,
                        onClick = {
                            context.startActivity(
                                LockShadeStyleActivity.createIntent(
                                    context,
                                    LockShadeUiConfig.STYLE_CLASSIC_BLUR,
                                ),
                            )
                        },
                    )
                }
            }
        }

        item(key = "background") {
            val bgItems = listOf(
                stringResource(R.string.lockshade_bg_source_system),
                stringResource(R.string.lockshade_bg_source_custom),
            )
            val setLabel = stringResource(R.string.lockshade_bg_set)
            val unsetLabel = stringResource(R.string.lockshade_bg_unset)
            AppCard(modifier = Modifier.nextCard()) {
                SmallTitle(stringResource(R.string.lockshade_section_background))
                AppDropdownPreference(
                    title = stringResource(R.string.lockshade_bg_source),
                    items = bgItems,
                    selectedIndex = if (draft.bgSource == LockShadeUiConfig.BG_CUSTOM) 1 else 0,
                    enabled = enabled,
                    onSelectedIndexChange = { idx ->
                        persistConfig(
                            draft.copy(
                                bgSource = if (idx == 1) LockShadeUiConfig.BG_CUSTOM else LockShadeUiConfig.BG_SYSTEM,
                            ),
                        )
                    },
                )
                FoldUnder(visible = draft.bgSource == LockShadeUiConfig.BG_CUSTOM, settled = asked) {
                    Column {
                        SwitchPreference(
                            title = stringResource(R.string.lockshade_bg_split),
                            checked = draft.bgSplit,
                            enabled = enabled,
                            onCheckedChange = {
                                persistConfig(draft.copy(bgSplit = it))
                            },
                        )
                        if (!draft.bgSplit) {
                            ArrowPreference(
                                title = stringResource(R.string.lockshade_bg_pick_shared),
                                summary = if (sharedHas) setLabel else unsetLabel,
                                enabled = enabled,
                                onClick = {
                                    pendingSlot = LockShadeBgStorage.SLOT_SHARED
                                    picker.launch("image/*")
                                },
                            )
                            if (sharedHas) {
                                BasicComponent(
                                    title = stringResource(R.string.lockshade_bg_clear),
                                    enabled = enabled,
                                    onClick = {
                                        if (LockShadeBgStorage.clearImage(context, LockShadeBgStorage.SLOT_SHARED)) {
                                            imageTick++
                                            persistConfig(draft.copy(bgRev = draft.bgRev + 1))
                                        }
                                    },
                                )
                            }
                        } else {
                            ArrowPreference(
                                title = stringResource(R.string.lockshade_bg_pick_portrait),
                                summary = if (portHas) setLabel else unsetLabel,
                                enabled = enabled,
                                onClick = {
                                    pendingSlot = LockShadeBgStorage.SLOT_PORTRAIT
                                    picker.launch("image/*")
                                },
                            )
                            if (portHas) {
                                BasicComponent(
                                    title = stringResource(R.string.lockshade_bg_clear) + " (${stringResource(R.string.lockshade_bg_pick_portrait)})",
                                    enabled = enabled,
                                    onClick = {
                                        if (LockShadeBgStorage.clearImage(context, LockShadeBgStorage.SLOT_PORTRAIT)) {
                                            imageTick++
                                            persistConfig(draft.copy(bgRev = draft.bgRev + 1))
                                        }
                                    },
                                )
                            }
                            ArrowPreference(
                                title = stringResource(R.string.lockshade_bg_pick_landscape),
                                summary = if (landHas) setLabel else unsetLabel,
                                enabled = enabled,
                                onClick = {
                                    pendingSlot = LockShadeBgStorage.SLOT_LANDSCAPE
                                    picker.launch("image/*")
                                },
                            )
                            if (landHas) {
                                BasicComponent(
                                    title = stringResource(R.string.lockshade_bg_clear) + " (${stringResource(R.string.lockshade_bg_pick_landscape)})",
                                    enabled = enabled,
                                    onClick = {
                                        if (LockShadeBgStorage.clearImage(context, LockShadeBgStorage.SLOT_LANDSCAPE)) {
                                            imageTick++
                                            persistConfig(draft.copy(bgRev = draft.bgRev + 1))
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Detail sub-screen for either the Soft Glass style (backdrop blur, curtain material, layout)
 * or the Classic Gaussian Blur style (mask blur, wallpaper transition blur, fade-out progress, layout).
 */
@Composable
internal fun LockShadeStylePageView(
    style: Int,
    isBlurEnabled: Boolean,
    refreshKey: Int,
    extraBottomPadding: Dp = 0.dp,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var module by remember { mutableStateOf(ModuleBridge.initialState()) }
    val migrated by SettingsStore.migratedState.collectAsState()
    var asked by remember { mutableStateOf(false) }
    val lost by ModuleBridge.lost.collectAsState()

    LaunchedEffect(lost) {
        if (lost > 0) {
            module = module.copy(alive = false)
            asked = false
        }
    }
    LaunchedEffect(refreshKey, lost) {
        module = ModuleBridge.queryAlive(context)
        asked = true
    }

    var draft by remember(module.lockShadeConfig) {
        mutableStateOf(LockShadeUiConfig.fromJson(module.lockShadeConfig))
    }
    var confirmReset by remember { mutableStateOf(false) }

    val enabled = module.alive || migrated
    val isClassic = style == LockShadeUiConfig.STYLE_CLASSIC_BLUR

    fun persistConfig(updated: LockShadeUiConfig) {
        val clean = updated.normalized()
        draft = clean
        val json = clean.toJson()
        module = module.copy(lockShadeConfig = json)
        ModuleBridge.setLockShadeConfig(context, json)
    }

    val titleRes = if (isClassic) {
        R.string.lockshade_style_classic_blur_entry
    } else {
        R.string.lockshade_style_soft_glass_entry
    }

    PageScaffold(
        title = stringResource(titleRes),
        isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding,
        onBack = onBack,
        actions = {
            ResetActionButton(
                enabled = enabled,
                holdDownState = confirmReset,
                onClick = { confirmReset = true },
            )
        },
        dialogs = {
            ResetConfirmDialog(
                show = confirmReset,
                onDismiss = { confirmReset = false },
                onConfirm = {
                    val def = LockShadeUiConfig.DEFAULT
                    val reset = if (isClassic) {
                        draft.copy(
                            classicDesktopBlurRadius = def.classicDesktopBlurRadius,
                            classicWallpaperBlurRadius = def.classicWallpaperBlurRadius,
                            classicFadeEndPercent = def.classicFadeEndPercent,
                            noSink = def.noSink,
                            clearAll = def.clearAll,
                        )
                    } else {
                        draft.copy(
                            coverScaleEnabled = def.coverScaleEnabled,
                            coverScaleRatio = def.coverScaleRatio,
                            bgBlurRadius = def.bgBlurRadius,
                            coverMaterial = def.coverMaterial,
                            coverBlurRadius = def.coverBlurRadius,
                            coverGlassBlurRadius = def.coverGlassBlurRadius,
                            coverRefractionRatio = def.coverRefractionRatio,
                            noSink = def.noSink,
                            clearAll = def.clearAll,
                        )
                    }
                    persistConfig(reset)
                    confirmReset = false
                },
            )
        },
    ) {
        if (!isClassic) {
            item(key = "backdrop") {
                AppCard(modifier = Modifier.firstCard()) {
                    SmallTitle(stringResource(R.string.lockshade_section_backdrop))
                    SwitchPreference(
                        title = stringResource(R.string.lockshade_cover_scale_enabled),
                        checked = draft.coverScaleEnabled,
                        enabled = enabled,
                        onCheckedChange = {
                            persistConfig(draft.copy(coverScaleEnabled = it))
                        },
                    )
                    FoldUnder(visible = draft.coverScaleEnabled, settled = asked) {
                        ValueSlider(
                            title = stringResource(R.string.lockshade_cover_scale_ratio),
                            value = draft.coverScaleRatio,
                            valueRange = 0.0f..4.0f,
                            enabled = enabled,
                            detent = 1.2f,
                            label = { v -> "${((v * 100f).roundToInt() / 100f)}x" },
                            onValueChange = { v ->
                                val clamped = ((v * 100f).roundToInt() / 100f).coerceIn(0.0f, 4.0f)
                                draft = draft.copy(coverScaleRatio = clamped)
                            },
                            onValueChangeFinished = { persistConfig(draft) },
                        )
                    }
                    ValueSlider(
                        title = stringResource(R.string.lockshade_bg_blur_radius),
                        value = draft.bgBlurRadius.toFloat(),
                        valueRange = 0f..150f,
                        enabled = enabled,
                        detent = 50f,
                        label = { v -> "${v.roundToInt()} dp" },
                        onValueChange = { v ->
                            draft = draft.copy(bgBlurRadius = v.roundToInt().coerceIn(0, 150))
                        },
                        onValueChangeFinished = { persistConfig(draft) },
                    )
                }
            }

            item(key = "material") {
                val matItems = listOf(
                    stringResource(R.string.lockshade_material_blur),
                    stringResource(R.string.lockshade_material_soft_glass),
                )
                AppCard(modifier = Modifier.nextCard()) {
                    SmallTitle(stringResource(R.string.lockshade_section_material))
                    AppDropdownPreference(
                        title = stringResource(R.string.lockshade_cover_material),
                        items = matItems,
                        selectedIndex = if (draft.coverMaterial == LockShadeUiConfig.MATERIAL_BLUR) 0 else 1,
                        enabled = enabled,
                        onSelectedIndexChange = { idx ->
                            val m = if (idx == 0) {
                                LockShadeUiConfig.MATERIAL_BLUR
                            } else {
                                LockShadeUiConfig.MATERIAL_SOFT_GLASS
                            }
                            persistConfig(draft.copy(coverMaterial = m))
                        },
                    )
                    FoldUnder(
                        visible = draft.coverMaterial == LockShadeUiConfig.MATERIAL_BLUR,
                        settled = asked,
                    ) {
                        ValueSlider(
                            title = stringResource(R.string.lockshade_cover_blur_radius),
                            value = draft.coverBlurRadius.toFloat(),
                            valueRange = 0f..150f,
                            enabled = enabled,
                            detent = 100f,
                            label = { v -> "${v.roundToInt()} dp" },
                            onValueChange = { v ->
                                draft = draft.copy(coverBlurRadius = v.roundToInt().coerceIn(0, 150))
                            },
                            onValueChangeFinished = { persistConfig(draft) },
                        )
                    }
                    FoldUnder(
                        visible = draft.coverMaterial == LockShadeUiConfig.MATERIAL_SOFT_GLASS,
                        settled = asked,
                    ) {
                        Column {
                            ValueSlider(
                                title = stringResource(R.string.lockshade_cover_glass_blur_radius),
                                value = draft.coverGlassBlurRadius.toFloat(),
                                valueRange = 0f..160f,
                                enabled = enabled,
                                detent = 40f,
                                label = { v -> "${v.roundToInt()} dp" },
                                onValueChange = { v ->
                                    draft = draft.copy(
                                        coverGlassBlurRadius = v.roundToInt().coerceIn(0, 160),
                                    )
                                },
                                onValueChangeFinished = { persistConfig(draft) },
                            )
                            ValueSlider(
                                title = stringResource(R.string.lockshade_cover_refraction_ratio),
                                value = draft.coverRefractionRatio,
                                valueRange = 0.0f..4.0f,
                                enabled = enabled,
                                detent = 1.5f,
                                label = { v -> "${((v * 100f).roundToInt() / 100f)}x" },
                                onValueChange = { v ->
                                    val r = ((v * 100f).roundToInt() / 100f).coerceIn(0f, 4f)
                                    draft = draft.copy(coverRefractionRatio = r)
                                },
                                onValueChangeFinished = { persistConfig(draft) },
                            )
                        }
                    }
                }
            }
        } else {
            item(key = "classic_blur") {
                AppCard(modifier = Modifier.firstCard()) {
                    SmallTitle(stringResource(R.string.lockshade_section_classic_blur))
                    ValueSlider(
                        title = stringResource(R.string.lockshade_classic_desktop_blur_radius),
                        value = draft.classicDesktopBlurRadius.toFloat(),
                        valueRange = 0f..150f,
                        enabled = enabled,
                        detent = LockShadeUiConfig.DEFAULT_CLASSIC_DESKTOP_BLUR.toFloat(),
                        label = { v -> "${v.roundToInt()} dp" },
                        onValueChange = { v ->
                            draft = draft.copy(
                                classicDesktopBlurRadius = v.roundToInt().coerceIn(0, 150),
                            )
                        },
                        onValueChangeFinished = { persistConfig(draft) },
                    )
                    ValueSlider(
                        title = stringResource(R.string.lockshade_classic_wallpaper_blur_radius),
                        value = draft.classicWallpaperBlurRadius.toFloat(),
                        valueRange = 0f..100f,
                        enabled = enabled,
                        detent = LockShadeUiConfig.DEFAULT_CLASSIC_WALLPAPER_BLUR.toFloat(),
                        label = { v -> "${v.roundToInt()} px" },
                        onValueChange = { v ->
                            draft = draft.copy(
                                classicWallpaperBlurRadius = v.roundToInt().coerceIn(0, 100),
                            )
                        },
                        onValueChangeFinished = { persistConfig(draft) },
                    )
                    ValueSlider(
                        title = stringResource(R.string.lockshade_classic_fade_end_percent),
                        value = draft.classicFadeEndPercent.toFloat(),
                        valueRange = 30f..100f,
                        enabled = enabled,
                        detent = LockShadeUiConfig.DEFAULT_CLASSIC_FADE_END_PERCENT.toFloat(),
                        label = { v -> "${v.roundToInt()}%" },
                        onValueChange = { v ->
                            draft = draft.copy(
                                classicFadeEndPercent = v.roundToInt().coerceIn(30, 100),
                            )
                        },
                        onValueChangeFinished = { persistConfig(draft) },
                    )
                }
            }
        }

        item(key = "layout") {
            AppCard(modifier = Modifier.nextCard()) {
                SmallTitle(stringResource(R.string.lockshade_section_layout))
                SwitchPreference(
                    title = stringResource(R.string.lockshade_no_sink),
                    summary = stringResource(R.string.lockshade_no_sink_summary),
                    checked = draft.noSink,
                    enabled = enabled,
                    onCheckedChange = {
                        persistConfig(draft.copy(noSink = it))
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.lockshade_clear_all),
                    summary = stringResource(R.string.lockshade_clear_all_summary),
                    checked = draft.clearAll,
                    enabled = enabled,
                    onCheckedChange = {
                        persistConfig(draft.copy(clearAll = it))
                    },
                )
            }
        }
    }
}

@Composable
private fun ResetActionButton(
    enabled: Boolean,
    holdDownState: Boolean,
    onClick: () -> Unit,
) {
    if (LocalOs4Ui.current) {
        GlassIconButton(onClick = { if (enabled) onClick() }) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = stringResource(R.string.lockshade_reset),
                modifier = Modifier.size(24.dp),
                tint = if (enabled) MiuixTheme.colorScheme.onSurface
                else MiuixTheme.colorScheme.disabledOnSecondaryVariant,
            )
        }
    } else {
        IconButton(
            onClick = { if (enabled) onClick() },
            holdDownState = holdDownState,
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = stringResource(R.string.lockshade_reset),
                tint = MiuixTheme.colorScheme.onBackground,
            )
        }
    }
}

@Composable
private fun ResetConfirmDialog(
    show: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AppDialog(
        show = show,
        title = stringResource(R.string.lockshade_reset),
        summary = stringResource(R.string.lockshade_reset_summary),
        onDismissRequest = onDismiss,
    ) {
        Row(Modifier.fillMaxWidth()) {
            AppDialogButton(
                modifier = Modifier.weight(1f),
                text = stringResource(R.string.rules_cancel),
                onClick = onDismiss,
            )
            Spacer(Modifier.width(12.dp))
            AppDialogButton(
                modifier = Modifier.weight(1f),
                text = stringResource(R.string.lockshade_reset),
                role = AppDialogButtonRole.Primary,
                onClick = onConfirm,
            )
        }
    }
}

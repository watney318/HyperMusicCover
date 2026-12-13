package com.os4.musiccover.ui.screen.features

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.os4.musiccover.BuildConfig
import com.os4.musiccover.R
import com.os4.musiccover.app.ModuleBridge
import com.os4.musiccover.app.SettingsStore
import com.os4.musiccover.ui.component.SettingsNotices
import com.os4.musiccover.ui.util.AppCard
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.ui.util.firstCard
import com.os4.musiccover.ui.util.nextCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.SwitchPreference

private data class SfgProbeStatus(
    val checked: Boolean = false,
    val available: Boolean = false,
    val apiVersion: Int = 0,
    val hlVersionCode: Int = 0,
    val revision: Long = 0L,
    val softGlassEnabled: Boolean = false,
    val liquidGlassEnabled: Boolean = false,
)

private val SFG_CALL_URI: Uri = Uri.parse("content://com.kiminonawa.HyperLight.provider.softglass")

private fun probeHyperLightSfg(context: Context): SfgProbeStatus {
    return try {
        val extras = Bundle().apply {
            putString("client_package", BuildConfig.APPLICATION_ID)
            putString("client_name", "HyperMusicCover")
            putString("client_version", BuildConfig.VERSION_NAME)
        }
        val res = context.applicationContext.contentResolver.call(
            SFG_CALL_URI,
            "get_revision",
            null,
            extras,
        )
        if (res == null) {
            SfgProbeStatus(checked = true, available = false)
        } else {
            SfgProbeStatus(
                checked = true,
                available = true,
                apiVersion = res.getInt("api_version", 1),
                hlVersionCode = res.getInt("hl_version_code", 0),
                revision = res.getLong("revision", 0L),
                softGlassEnabled = res.getBoolean("soft_glass_enabled", false),
                liquidGlassEnabled = res.getBoolean("liquid_glass_enabled", false),
            )
        }
    } catch (_: Throwable) {
        SfgProbeStatus(checked = true, available = false)
    }
}

@Composable
internal fun MaterialPageView(
    isBlurEnabled: Boolean,
    refreshKey: Int,
    extraBottomPadding: Dp = 0.dp,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var module by remember { mutableStateOf(ModuleBridge.initialState()) }
    val migrated by SettingsStore.migratedState.collectAsState()
    val lost by ModuleBridge.lost.collectAsState()
    var probeEpoch by remember { mutableIntStateOf(0) }
    var sfgStatus by remember { mutableStateOf(SfgProbeStatus()) }

    LaunchedEffect(lost) {
        if (lost > 0) {
            module = module.copy(alive = false)
        }
    }
    LaunchedEffect(refreshKey, lost) {
        module = ModuleBridge.queryAlive(context)
    }
    LaunchedEffect(refreshKey, probeEpoch) {
        sfgStatus = withContext(Dispatchers.IO) { probeHyperLightSfg(context) }
    }

    val controlsEnabled = module.alive || migrated
    val selectApiMode: (Boolean) -> Unit = { useApi ->
        if (module.hyperLightSfgApi != useApi) {
            module = module.copy(hyperLightSfgApi = useApi)
            ModuleBridge.setHyperLightSfgApi(context, useApi)
            probeEpoch++
        }
    }

    PageScaffold(
        title = stringResource(R.string.features_material_title),
        isBlurEnabled = isBlurEnabled,
        extraBottomPadding = extraBottomPadding,
        onBack = onBack,
    ) {
        item(key = "material_mode") {
            Column {
                SmallTitle(text = stringResource(R.string.material_section_mode))
                AppCard(modifier = Modifier.firstCard()) {
                    Column {
                        SettingsNotices(alive = module.alive)
                        SwitchPreference(
                            title = stringResource(R.string.material_mode_compat),
                            summary = stringResource(R.string.material_mode_compat_summary),
                            checked = !module.hyperLightSfgApi,
                            enabled = controlsEnabled,
                            // Mandatory 2-choose-1: turning compat off switches to API mode.
                            onCheckedChange = { on -> selectApiMode(!on) },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.material_mode_sfg_api),
                            summary = stringResource(R.string.material_mode_sfg_api_summary),
                            checked = module.hyperLightSfgApi,
                            enabled = controlsEnabled,
                            // Mandatory 2-choose-1: turning API off switches back to compat mode.
                            onCheckedChange = { on -> selectApiMode(on) },
                        )
                    }
                }

                SmallTitle(text = stringResource(R.string.material_section_status))
                AppCard(modifier = Modifier.nextCard()) {
                    val statusTitle = when {
                        !sfgStatus.checked -> stringResource(R.string.material_status_checking)
                        !sfgStatus.available -> stringResource(R.string.material_status_unavailable)
                        sfgStatus.softGlassEnabled -> stringResource(R.string.material_status_soft_on)
                        sfgStatus.liquidGlassEnabled -> stringResource(R.string.material_status_liquid_on)
                        else -> stringResource(R.string.material_status_soft_off)
                    }
                    val statusSummary = when {
                        !sfgStatus.checked -> null
                        !sfgStatus.available -> stringResource(R.string.material_status_unavailable_summary)
                        else -> stringResource(
                            R.string.material_status_detail,
                            sfgStatus.apiVersion,
                            sfgStatus.hlVersionCode,
                            sfgStatus.revision,
                        )
                    }
                    BasicComponent(
                        title = statusTitle,
                        summary = statusSummary,
                        onClick = { probeEpoch++ },
                    )
                }
            }
        }
    }
}

package com.os4.musiccover.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.os4.musiccover.ui.screen.features.LockShadeStylePageView
import com.os4.musiccover.ui.theme.AppTheme
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

/**
 * Detail customisation sub-screen for either the Soft Glass (iOS 27-like) or
 * Classic Gaussian Blur (iOS 18-like) LockShade style, opened from [LockShadeActivity].
 */
class LockShadeStyleActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        val language = LocaleHelper.getSavedLanguage(newBase)
        super.attachBaseContext(LocaleHelper.wrapContext(newBase, language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val style = intent.getIntExtra(EXTRA_STYLE, LockShadeUiConfig.STYLE_SOFT_GLASS)
        val savedSettings = AppSettings.load(this)
        val themeMode = try {
            ColorSchemeMode.valueOf(savedSettings.themeMode)
        } catch (_: Exception) {
            ColorSchemeMode.System
        }
        val isBlurEnabled = savedSettings.isBlurEnabled

        setContent {
            AppTheme(
                themeMode = themeMode,
                useOs4Ui = savedSettings.useOs4Ui,
                cardGlass = savedSettings.cardGlass,
            ) {
                LockShadeStylePageView(
                    style = style,
                    isBlurEnabled = isBlurEnabled,
                    refreshKey = resumes,
                    onBack = { finish() },
                )
            }
        }
    }

    private var resumes by mutableIntStateOf(0)
    private var resumedOnce = false

    override fun onResume() {
        super.onResume()
        if (resumedOnce) resumes++ else resumedOnce = true
    }

    companion object {
        const val EXTRA_STYLE = "lockshade_style"

        fun createIntent(context: Context, style: Int): Intent =
            Intent(context, LockShadeStyleActivity::class.java).putExtra(EXTRA_STYLE, style)
    }
}

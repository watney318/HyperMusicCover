package com.os4.musiccover

import com.os4.musiccover.app.LockShadeBgProvider
import com.os4.musiccover.app.LockShadeBgStorage
import com.os4.musiccover.app.LockShadeUiConfig
import com.os4.musiccover.shade.LockShadeConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException

class LockShadeUiProviderTest {

    @Test
    fun uiConfigMatchesHookConfigSchemaAndClamps() {
        val uiDef = LockShadeUiConfig.DEFAULT
        val hookFromUi = LockShadeConfig.parse(uiDef.toJson())
        val uiRoundTrip = LockShadeUiConfig.fromJson(LockShadeConfig.DEFAULT.toJson())

        assertEquals(LockShadeConfig.DEFAULT.coverScaleEnabled, hookFromUi.coverScaleEnabled)
        assertEquals(LockShadeConfig.DEFAULT.coverScaleRatio, hookFromUi.coverScaleRatio, 0.001f)
        assertEquals(LockShadeConfig.DEFAULT.bgBlurRadius, hookFromUi.bgBlurRadius)
        assertEquals(LockShadeConfig.DEFAULT.coverMaterial, hookFromUi.coverMaterial)
        assertEquals(LockShadeConfig.DEFAULT.coverBlurRadius, hookFromUi.coverBlurRadius)
        assertEquals(LockShadeConfig.DEFAULT.coverGlassBlurRadius, hookFromUi.coverGlassBlurRadius)
        assertEquals(LockShadeConfig.DEFAULT.coverRefractionRatio, hookFromUi.coverRefractionRatio, 0.001f)
        assertEquals(LockShadeConfig.DEFAULT.bgSource, hookFromUi.bgSource)
        assertEquals(LockShadeConfig.DEFAULT.bgSplit, hookFromUi.bgSplit)
        assertEquals(LockShadeConfig.DEFAULT.bgRev, hookFromUi.bgRev)
        assertEquals(LockShadeConfig.DEFAULT.noSink, hookFromUi.noSink)
        assertEquals(false, LockShadeConfig.DEFAULT.clearAll)
        assertEquals(LockShadeConfig.DEFAULT.clearAll, hookFromUi.clearAll)
        assertEquals(LockShadeConfig.DEFAULT.shadeStyle, hookFromUi.shadeStyle)
        assertEquals(LockShadeConfig.DEFAULT.classicDesktopBlurRadius, hookFromUi.classicDesktopBlurRadius)
        assertEquals(LockShadeConfig.DEFAULT.classicWallpaperBlurRadius, hookFromUi.classicWallpaperBlurRadius)
        assertEquals(LockShadeConfig.DEFAULT.classicFadeEndPercent, hookFromUi.classicFadeEndPercent)
        assertEquals(false, LockShadeConfig.DEFAULT.phoneLandscapeEnabled)
        assertEquals(LockShadeConfig.DEFAULT.phoneLandscapeEnabled, hookFromUi.phoneLandscapeEnabled)
        assertEquals(uiDef, uiRoundTrip)

        val phoneLandOnJson = uiDef.copy(phoneLandscapeEnabled = true).toJson()
        assertTrue(LockShadeConfig.parse(phoneLandOnJson).phoneLandscapeEnabled)
        assertTrue(LockShadeUiConfig.fromJson(phoneLandOnJson).phoneLandscapeEnabled)

        val classicJson = uiDef.copy(
            shadeStyle = LockShadeUiConfig.STYLE_CLASSIC_BLUR,
            classicDesktopBlurRadius = 110,
            classicWallpaperBlurRadius = 42,
            classicFadeEndPercent = 65,
        ).toJson()
        val parsedClassic = LockShadeConfig.parse(classicJson)
        assertEquals(LockShadeConfig.STYLE_CLASSIC_BLUR, parsedClassic.shadeStyle)
        assertTrue(parsedClassic.usesClassicBlurStyle())
        assertEquals(110, parsedClassic.classicDesktopBlurRadius)
        assertEquals(42, parsedClassic.classicWallpaperBlurRadius)
        assertEquals(65, parsedClassic.classicFadeEndPercent)

        val blurJson = uiDef.copy(coverMaterial = LockShadeUiConfig.MATERIAL_BLUR).toJson()
        assertEquals(
            LockShadeConfig.MATERIAL_BLUR,
            LockShadeConfig.parse(blurJson).coverMaterial,
        )
        val softGlassJson = uiDef.copy(coverMaterial = LockShadeUiConfig.MATERIAL_SOFT_GLASS).toJson()
        assertEquals(
            LockShadeConfig.MATERIAL_SOFT_GLASS,
            LockShadeConfig.parse(softGlassJson).coverMaterial,
        )

        val clamped = LockShadeUiConfig(
            coverScaleEnabled = true,
            coverScaleRatio = -0.5f,
            bgBlurRadius = 999,
            coverMaterial = 99,
            coverBlurRadius = -5,
            coverGlassBlurRadius = 500,
            coverRefractionRatio = 9f,
            bgSource = 5,
            bgRev = -3,
            clearAll = true,
            shadeStyle = 99,
            classicDesktopBlurRadius = 999,
            classicWallpaperBlurRadius = -10,
            classicFadeEndPercent = 10,
        ).normalized()
        assertEquals(false, clamped.coverScaleEnabled)
        assertEquals(false, LockShadeUiConfig.fromJson("{\"coverScaleEnabled\":true}").coverScaleEnabled)
        assertEquals(0.0f, clamped.coverScaleRatio, 0.001f)
        assertEquals(0, clamped.bgBlurRadius)
        assertEquals(0, LockShadeUiConfig.fromJson("{\"bgBlurRadius\":80}").bgBlurRadius)
        assertEquals(LockShadeUiConfig.MATERIAL_BLUR, clamped.coverMaterial)
        assertEquals(0, clamped.coverBlurRadius)
        assertEquals(160, clamped.coverGlassBlurRadius)
        assertEquals(4.0f, clamped.coverRefractionRatio, 0.001f)
        assertEquals(LockShadeUiConfig.BG_SYSTEM, clamped.bgSource)
        assertEquals(0, clamped.bgRev)
        assertEquals(false, clamped.clearAll)
        assertEquals(false, LockShadeUiConfig.fromJson("{\"clearAll\":true}").clearAll)
        assertEquals(LockShadeUiConfig.STYLE_SOFT_GLASS, clamped.shadeStyle)
        assertEquals(150, clamped.classicDesktopBlurRadius)
        assertEquals(0, clamped.classicWallpaperBlurRadius)
        assertEquals(30, clamped.classicFadeEndPercent)
    }

    @Test
    fun bgProviderAcceptsOnlyFixedSlotsAndRejectsTraversalOrWrites() {
        val auth = LockShadeBgProvider.AUTHORITY
        assertEquals(
            LockShadeBgStorage.SLOT_SHARED,
            LockShadeBgProvider.extractValidSlot(auth, listOf("image", "shared")),
        )
        assertEquals(
            LockShadeBgStorage.SLOT_PORTRAIT,
            LockShadeBgProvider.extractValidSlot(auth, listOf("image", "portrait")),
        )
        assertEquals(
            LockShadeBgStorage.SLOT_LANDSCAPE,
            LockShadeBgProvider.extractValidSlot(auth, listOf("image", "landscape")),
        )

        assertNull(LockShadeBgProvider.extractValidSlot(null, listOf("image", "shared")))
        assertNull(LockShadeBgProvider.extractValidSlot("com.example.other", listOf("image", "shared")))
        assertNull(LockShadeBgProvider.extractValidSlot(auth, null))
        assertNull(LockShadeBgProvider.extractValidSlot(auth, listOf("image", "other")))
        assertNull(LockShadeBgProvider.extractValidSlot(auth, listOf("image", "../shared")))
        assertNull(LockShadeBgProvider.extractValidSlot(auth, listOf("image", "shared", "extra")))
        assertNull(LockShadeBgProvider.extractValidSlot(auth, listOf("shared")))

        val tmpFilesDir = kotlin.io.path.createTempDirectory("lockshade-bg-test").toFile()
        try {
            val bgDir = File(tmpFilesDir, "lockshade_bg").apply { mkdirs() }
            val sharedFile = File(bgDir, "shared.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }

            val resolved = LockShadeBgProvider.validateOpenRequest(
                tmpFilesDir,
                auth,
                listOf("image", "shared"),
                "r",
            )
            assertEquals(sharedFile.canonicalFile, resolved)

            var rejectedWrite = false
            try {
                LockShadeBgProvider.validateOpenRequest(tmpFilesDir, auth, listOf("image", "shared"), "rw")
            } catch (_: SecurityException) {
                rejectedWrite = true
            }
            assertTrue(rejectedWrite)

            var rejectedMissing = false
            try {
                LockShadeBgProvider.validateOpenRequest(tmpFilesDir, auth, listOf("image", "portrait"), "r")
            } catch (_: FileNotFoundException) {
                rejectedMissing = true
            }
            assertTrue(rejectedMissing)
        } finally {
            tmpFilesDir.deleteRecursively()
        }
    }
}

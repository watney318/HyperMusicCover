package com.os4.musiccover.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * UI/app-layer mirror of [com.os4.musiccover.shade.LockShadeConfig] so UI screens never depend
 * directly on the hook-side `shade` package, preserving clean module boundaries.
 */
data class LockShadeUiConfig(
    val coverScaleEnabled: Boolean = false,
    val coverScaleRatio: Float = 1.2f,
    val bgBlurRadius: Int = 0,
    val coverMaterial: Int = MATERIAL_SOFT_GLASS,
    val coverBlurRadius: Int = 100,
    val coverGlassBlurRadius: Int = 40,
    val coverRefractionRatio: Float = 1.5f,
    val bgSource: Int = BG_SYSTEM,
    val bgSplit: Boolean = false,
    val bgRev: Int = 0,
    val noSink: Boolean = false,
    val clearAll: Boolean = false,
    val shadeStyle: Int = STYLE_SOFT_GLASS,
    val classicDesktopBlurRadius: Int = DEFAULT_CLASSIC_DESKTOP_BLUR,
    val classicWallpaperBlurRadius: Int = DEFAULT_CLASSIC_WALLPAPER_BLUR,
    val classicFadeEndPercent: Int = DEFAULT_CLASSIC_FADE_END_PERCENT,
    val topRightCcPull: Boolean = false,
    val phoneLandscapeEnabled: Boolean = false,
) {
    fun normalized(): LockShadeUiConfig = copy(
        coverScaleEnabled = false,
        coverScaleRatio = coverScaleRatio.coerceIn(0.0f, 4.0f),
        bgBlurRadius = 0,
        coverMaterial = if (coverMaterial == MATERIAL_SOFT_GLASS) MATERIAL_SOFT_GLASS else MATERIAL_BLUR,
        coverBlurRadius = coverBlurRadius.coerceIn(0, 150),
        coverGlassBlurRadius = coverGlassBlurRadius.coerceIn(0, 160),
        coverRefractionRatio = coverRefractionRatio.coerceIn(0.0f, 4.0f),
        bgSource = if (bgSource == BG_CUSTOM) BG_CUSTOM else BG_SYSTEM,
        bgRev = bgRev.coerceAtLeast(0),
        clearAll = false,
        shadeStyle = if (shadeStyle == STYLE_CLASSIC_BLUR) STYLE_CLASSIC_BLUR else STYLE_SOFT_GLASS,
        classicDesktopBlurRadius = classicDesktopBlurRadius.coerceIn(0, 150),
        classicWallpaperBlurRadius = classicWallpaperBlurRadius.coerceIn(0, 100),
        classicFadeEndPercent = classicFadeEndPercent.coerceIn(30, 100),
    )

    fun toJson(): String {
        val c = normalized()
        val obj = JSONObject()
        obj.put("coverScaleEnabled", c.coverScaleEnabled)
        obj.put("coverScaleRatio", (c.coverScaleRatio * 1000f).roundToInt() / 1000.0)
        obj.put("bgBlurRadius", c.bgBlurRadius)
        obj.put("coverMaterial", c.coverMaterial)
        obj.put("coverBlurRadius", c.coverBlurRadius)
        obj.put("coverGlassBlurRadius", c.coverGlassBlurRadius)
        obj.put("coverRefractionRatio", (c.coverRefractionRatio * 100f).roundToInt() / 100.0)
        obj.put("bgSource", c.bgSource)
        obj.put("bgSplit", c.bgSplit)
        obj.put("bgRev", c.bgRev)
        obj.put("noSink", c.noSink)
        obj.put("clearAll", c.clearAll)
        obj.put("shadeStyle", c.shadeStyle)
        obj.put("classicDesktopBlurRadius", c.classicDesktopBlurRadius)
        obj.put("classicWallpaperBlurRadius", c.classicWallpaperBlurRadius)
        obj.put("classicFadeEndPercent", c.classicFadeEndPercent)
        obj.put("topRightCcPull", c.topRightCcPull)
        obj.put("phoneLandscapeEnabled", c.phoneLandscapeEnabled)
        return obj.toString()
    }

    companion object {
        const val STYLE_SOFT_GLASS = 0
        const val STYLE_CLASSIC_BLUR = 1

        const val MATERIAL_BLUR = 0
        const val MATERIAL_SOFT_GLASS = 1

        const val BG_SYSTEM = 0
        const val BG_CUSTOM = 1

        const val DEFAULT_CLASSIC_DESKTOP_BLUR = 90
        const val DEFAULT_CLASSIC_WALLPAPER_BLUR = 36
        const val DEFAULT_CLASSIC_FADE_END_PERCENT = 70

        val DEFAULT = LockShadeUiConfig()

        fun fromJson(raw: String?): LockShadeUiConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            return try {
                val obj = JSONObject(raw)
                LockShadeUiConfig(
                    coverScaleEnabled = obj.optBoolean("coverScaleEnabled", DEFAULT.coverScaleEnabled),
                    coverScaleRatio = obj.optDouble("coverScaleRatio", DEFAULT.coverScaleRatio.toDouble()).toFloat(),
                    bgBlurRadius = obj.optInt("bgBlurRadius", DEFAULT.bgBlurRadius),
                    coverMaterial = obj.optInt("coverMaterial", DEFAULT.coverMaterial),
                    coverBlurRadius = obj.optInt("coverBlurRadius", DEFAULT.coverBlurRadius),
                    coverGlassBlurRadius = obj.optInt("coverGlassBlurRadius", DEFAULT.coverGlassBlurRadius),
                    coverRefractionRatio = obj.optDouble("coverRefractionRatio", DEFAULT.coverRefractionRatio.toDouble()).toFloat(),
                    bgSource = obj.optInt("bgSource", DEFAULT.bgSource),
                    bgSplit = obj.optBoolean("bgSplit", DEFAULT.bgSplit),
                    bgRev = obj.optInt("bgRev", DEFAULT.bgRev),
                    noSink = obj.optBoolean("noSink", DEFAULT.noSink),
                    clearAll = obj.optBoolean("clearAll", DEFAULT.clearAll),
                    shadeStyle = obj.optInt("shadeStyle", DEFAULT.shadeStyle),
                    classicDesktopBlurRadius = obj.optInt("classicDesktopBlurRadius", DEFAULT.classicDesktopBlurRadius),
                    classicWallpaperBlurRadius = obj.optInt("classicWallpaperBlurRadius", DEFAULT.classicWallpaperBlurRadius),
                    classicFadeEndPercent = obj.optInt("classicFadeEndPercent", DEFAULT.classicFadeEndPercent),
                    topRightCcPull = obj.optBoolean("topRightCcPull", DEFAULT.topRightCcPull),
                    phoneLandscapeEnabled = obj.optBoolean("phoneLandscapeEnabled", DEFAULT.phoneLandscapeEnabled),
                ).normalized()
            } catch (_: Throwable) {
                DEFAULT
            }
        }
    }
}

/** Manages normalized JPEG copies for custom LockShade wallpapers served by [LockShadeBgProvider]. */
object LockShadeBgStorage {
    const val SLOT_SHARED = "shared"
    const val SLOT_PORTRAIT = "portrait"
    const val SLOT_LANDSCAPE = "landscape"

    private const val DIR_NAME = "lockshade_bg"
    private const val MAX_DIM_PX = 2560

    fun resolveSlot(rawSlot: String?): String? = when (rawSlot) {
        SLOT_SHARED, SLOT_PORTRAIT, SLOT_LANDSCAPE -> rawSlot
        else -> null
    }

    fun slotDir(context: Context): File = File(context.filesDir, DIR_NAME)

    fun slotFile(context: Context, slot: String): File? {
        val valid = resolveSlot(slot) ?: return null
        return File(slotDir(context), "$valid.jpg")
    }

    fun hasImage(context: Context, slot: String): Boolean {
        val f = slotFile(context, slot) ?: return false
        return f.isFile && f.length() > 0L
    }

    fun importImage(context: Context, uri: Uri, slot: String): Boolean {
        val target = slotFile(context, slot) ?: return false
        val parent = target.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) return false
        val tmp = File(parent, "$slot.tmp")
        var bmp: Bitmap? = null
        return try {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val size = info.size
                val maxSide = max(size.width, size.height)
                if (maxSide > MAX_DIM_PX) {
                    val scale = MAX_DIM_PX.toFloat() / maxSide
                    decoder.setTargetSize(
                        (size.width * scale).roundToInt().coerceAtLeast(1),
                        (size.height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
            }
            FileOutputStream(tmp).use { out ->
                if (!bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)) {
                    return false
                }
                out.flush()
            }
            if (target.exists() && !target.delete()) return false
            tmp.renameTo(target)
        } catch (_: Throwable) {
            tmp.delete()
            false
        } finally {
            bmp?.recycle()
        }
    }

    fun clearImage(context: Context, slot: String): Boolean {
        val target = slotFile(context, slot) ?: return false
        return !target.exists() || target.delete()
    }
}

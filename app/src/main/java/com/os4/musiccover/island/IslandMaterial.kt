package com.os4.musiccover.island

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import com.os4.musiccover.Gen
import com.os4.musiccover.Settings
import com.os4.musiccover.Xp
import com.os4.musiccover.material.HyperLightSfgBridge
import com.os4.musiccover.material.HyperLightSoftGlassClient
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * What the lock screen islands and the shortcut discs are dressed in, and the colour of their
 * words: decided the way SystemUI decides it for its own lock screen rows, not guessed from the
 * calls it happens to make.
 *
 * SystemUI keeps the material as state (NotificationMaterialStateInteractor: the material type,
 * BLUR / GLASS, and the view state - its NotificationStyleType, light wallpaper, keyguard
 * notifications shown - plus the full AOD). Each row's binder
 * (ExpandableNotificationRowViewBinder.bindInternal$updateEffect) turns that into one effect
 * type, keys it, and only when the key changes clears the old effect and applies the new one
 * with a Context fixed to the style (getFixUiModeContext). The effects read nothing but
 * resources from that Context. The media card's words come from MiuiMediaViewControllerImpl
 * .updateForegroundColors: a dark Context in the full AOD or on glass, its own otherwise.
 *
 * The islands follow the same: the key is the effect an ordinary lock screen row wears now.
 * Instead of replaying a cached media-card recipe (which adds a dark #99000000 layer when no
 * ordinary row has bound yet), the island element - named IslandNotificationBackgroundView so
 * HyperLight's notification material hooks match it cleanly - applies SystemUI's notification
 * row resources and MiBlurCompat/MiGlassCompat calls directly using the style-fixed Context.
 * Row-apply hooks still run to detect live row recipe changes and track lastRow/lastSdf.
 */
internal object IslandMaterial {

    class Recorded(val method: Method, val args: Array<Any?>, val viewAt: Int)

    class Recipe(val calls: List<Recorded>, val background: Drawable.ConstantState?, val signature: Any)

    /** The effect a lock screen row wears now, and the style its Context is fixed to. */
    class State(val type: Any, val typeName: String, val effect: Any, val style: Any, val styleName: String) {
        val key: String get() = "${effect.javaClass.simpleName}/$styleName"
    }

    // ---- the OEM's state

    @Volatile var shadeGlass: Boolean = false
        private set

    fun setShadeGlass(on: Boolean): Boolean {
        if (shadeGlass == on) return false
        shadeGlass = on
        stateAt = 0L
        return true
    }

    private var interactor: WeakReference<Any>? = null
    private var viewStateLazy: Field? = null
    private var materialTypeField: Field? = null
    private var fullAodMethod: Method? = null
    private var fixContextMethod: Method? = null
    private var glassMethod: Method? = null
    private val getValue = HashMap<Class<*>, Method>()
    private val stateFields = HashMap<String, Field>()
    private var rowEffects: Map<*, *>? = null
    private var typeForMaterial: Map<*, *>? = null
    private var effectTypes: Array<Any>? = null
    private var fullAodFlag: Field? = null
    private var fullAodControllerField: Field? = null
    private var willAnimField: Field? = null
    private var darkContextMethod: Method? = null
    private var backgroundNormal: Method? = null
    private var injector: Method? = null

    /** Told when a recipe arrives or changes, with its key. */
    private var onRecipe: ((String) -> Unit)? = null

    fun install(classLoader: ClassLoader, recipeChanged: (String) -> Unit) {
        onRecipe = recipeChanged
        val base = "com.android.systemui.statusbar.notification.style"
        runCatching {
            val cls = Xp.findClass("$base.domain.NotificationMaterialStateInteractor", classLoader)
            viewStateLazy = cls.getDeclaredField("materialViewState\$delegate").apply { isAccessible = true }
            materialTypeField = cls.getDeclaredField("materialType").apply { isAccessible = true }
            fullAodMethod = cls.getDeclaredMethod("shouldApplyFullAodEffect").apply { isAccessible = true }
            glassMethod = cls.getDeclaredMethod("isGlassMaterialType").apply { isAccessible = true }
            fixContextMethod = cls.declaredMethods.first {
                it.name == "getFixUiModeContext" && it.parameterTypes.size == 2
            }.apply { isAccessible = true }
            // The interactor is a dagger singleton nothing hands out; every binder asks it
            // isGlassMaterialType, so the first ask - cold start or a hot reload alike - gives it.
            Xp.hookAll("sysui.mini.material_state", cls, "isGlassMaterialType") { chain ->
                if (interactor?.get() !== chain.thisObject) interactor = WeakReference(chain.thisObject)
                chain.proceed()
            }
        }.onFailure { Xp.w("MCMini: material state unavailable, islands keep their last material: $it") }
        runCatching {
            val helper = Xp.findClass("$base.vieweffect.NotificationViewEffectHelper", classLoader)
            fun map(name: String) = helper.getDeclaredField(name).apply { isAccessible = true }.get(null) as Map<*, *>
            rowEffects = map("notificationRowEffectsMap")
            typeForMaterial = map("mapMaterialTypeToNotifEffectType")
            @Suppress("UNCHECKED_CAST")
            effectTypes = Xp.findClass("$base.data.NotifEffectType", classLoader).enumConstants as Array<Any>
        }.onFailure { Xp.w("MCMini: effect maps unavailable: $it") }
        runCatching {
            fullAodFlag = Xp.findClass("com.android.systemui.statusbar.notification.fullaod.NotifiFullAodController",
                classLoader).getDeclaredField("mEnableFullAod").apply { isAccessible = true }
        }.onFailure { Xp.w("MCMini: full-AOD flag unavailable for the ink: $it") }
        runCatching {
            fullAodControllerField = Xp.findClass("$base.domain.NotificationMaterialStateInteractor", classLoader)
                .getDeclaredField("notifiFullAodController").apply { isAccessible = true }
            willAnimField = Xp.findClass("com.android.systemui.statusbar.notification.fullaod.NotifiFullAodController",
                classLoader).getDeclaredField("mWillDoAodAnim").apply { isAccessible = true }
        }.onFailure { Xp.w("MCMini: full-AOD run flag unavailable, the islands change at once into the AOD: $it") }
        runCatching {
            darkContextMethod = Xp.findClass("$base.domain.NotificationContextRepository\$Companion", classLoader)
                .getDeclaredMethod("createDarkContext", Context::class.java).apply { isAccessible = true }
        }.onFailure { Xp.w("MCMini: dark context unavailable for the ink: $it") }
        runCatching {
            val row = Xp.findClass("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow", classLoader)
            injector = row.getMethod("getInjector").apply { isAccessible = true }
            backgroundNormal = injector!!.returnType.getMethod("getBackgroundNormal").apply { isAccessible = true }
        }.onFailure { Xp.w("MCMini: row background unavailable, rows are not recorded: $it") }
        installRecorder(classLoader)
        rowEffects?.values?.filterNotNull()?.map { it.javaClass }?.distinct()?.forEach { cls ->
            runCatching { Xp.hookAll("sysui.mini.row_apply", cls, "apply") { chain -> recordRow(chain, cls, clear = false) } }
                .onFailure { Xp.w("MCMini: ${cls.simpleName}.apply not recorded: $it") }
            runCatching { Xp.hookAll("sysui.mini.row_clear", cls, "clear") { chain -> recordRow(chain, cls, clear = true) } }
        }
    }

    fun invalidateStateCache() {
        stateAt = 0L
        stateCached = null
    }

    internal fun isLightWallpaper(): Boolean = runCatching {
        val owner = interactor?.get() ?: return false
        val lazy = viewStateLazy?.get(owner) ?: return false
        val flow = method(lazy, "getValue").invoke(lazy) ?: return false
        val vs = method(flow, "getValue").invoke(flow) ?: return false
        stateField(vs, "isLightWallPaper") as? Boolean ?: false
    }.getOrDefault(false)

    private fun method(o: Any, name: String): Method = getValue.getOrPut(o.javaClass) {
        var c: Class<*>? = o.javaClass
        var m: Method? = null
        while (c != null && m == null) {
            m = runCatching { c!!.getDeclaredMethod(name) }.getOrNull()
            c = c.superclass
        }
        (m ?: o.javaClass.getMethod(name)).apply { isAccessible = true }
    }

    private fun stateField(o: Any, name: String): Any? =
        stateFields.getOrPut(name) { o.javaClass.getDeclaredField(name).apply { isAccessible = true } }.get(o)

    private var stateAt = 0L
    private var stateCached: State? = null

    /**
     * The effect an ordinary lock screen row wears now, as the row binder picks it: on the
     * keyguard, BLUR -> BLUR_ROW_ON_KEYGUARD; GLASS -> GLASS_ROW_FULL_AOD in the full AOD,
     * GLASS_ROW_ON_KEYGUARD_LIGHT_WALL_PAPER on a light wallpaper, GLASS_ROW_ON_KEYGUARD
     * otherwise; anything else the material type's own. The islands are only ever on the
     * keyguard, so the keyguard branch is taken whether or not the stack shows rows. Read at
     * most once a frame's time: it is asked on every frame the discs follow their buttons.
     */
    fun state(): State? {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - stateAt < STATE_MS) return stateCached
        stateAt = now
        stateCached = runCatching { readState() }.getOrNull()
        return stateCached
    }

    private fun readState(): State? {
        val owner = interactor?.get() ?: return null
        // The full AOD's colour run is about to take the rows across: the binder leaves their
        // effect as it is until the run is through (updateEffect returns early while
        // mWillDoAodAnim), and so do the islands. Changed at once, they went to the dark plate,
        // then the run took them back to the light one and down again - black, white, black on
        // the light frost into the AOD (the user, 2026-11-10).
        val held = stateCached
        if (held != null && willAnimField != null) {
            val controller = fullAodControllerField?.get(owner)
            if (controller != null && willAnimField!!.getBoolean(controller)) return held
        }
        val lazy = viewStateLazy?.get(owner) ?: return null
        val flow = method(lazy, "getValue").invoke(lazy) ?: return null
        val vs = method(flow, "getValue").invoke(flow) ?: return null
        val style = stateField(vs, "notifStyle") ?: return null
        val light = stateField(vs, "isLightWallPaper") as? Boolean ?: false
        val material = materialTypeField?.get(owner) ?: return null
        val fullAod = fullAodMethod?.invoke(owner) as? Boolean ?: false
        val typeName = when ((material as Enum<*>).name) {
            "BLUR" -> "BLUR_ROW_ON_KEYGUARD"
            "GLASS" -> when {
                fullAod -> "GLASS_ROW_FULL_AOD"
                shadeGlass -> (typeForMaterial?.get(material) as? Enum<*>)?.name ?: "GLASS"
                light -> "GLASS_ROW_ON_KEYGUARD_LIGHT_WALL_PAPER"
                else -> "GLASS_ROW_ON_KEYGUARD"
            }
            else -> (typeForMaterial?.get(material) as? Enum<*>)?.name ?: return null
        }
        val type = effectTypes?.firstOrNull { (it as Enum<*>).name == typeName } ?: return null
        val effect = rowEffects?.get(type) ?: return null
        return State(type, typeName, effect, style, (style as Enum<*>).name)
    }

    // ---- recording

    private val recipes = HashMap<String, Recipe>()
    private val clears = HashMap<String, Recipe>()
    private var effectDepth = 0
    private var recording: ArrayList<Recorded>? = null
    private var recordTarget: View? = null
    private var recordDepth = 0
    /** The glass's maximum size comes with a row's size, outside any effect: the last one seen. */
    @Volatile private var lastSdf: Recorded? = null
    /** The last row an effect was recorded from, for the container's blur (matchRowContainer). */
    @Volatile var lastRow: WeakReference<View>? = null
        private set

    /** What the effects call on a row's background or the card's media_bg: the outermost of them. */
    private fun installRecorder(classLoader: ClassLoader) {
        listOf(
            "com.android.systemui.statusbar.notification.utils.NotificationUtil" to
                setOf("applyElementViewBlend"),
            "com.miui.systemui.util.MiGlassCompat" to setOf("setMiGlassBlurRadius",
                "setMiGlassCompat", "setMiGlassSdfMaxSizeCompat", "setMiViewMaterialTypeCompat"),
            "com.miui.systemui.util.MiBlurCompat" to setOf("addMiBackgroundBlendColorCompat",
                "clearMiBackgroundBlendColorCompat", "setBlurOutlineEnable", "setGlassOutlineEnable",
                "setMiBackgroundBlendColors", "setMiBackgroundBlendColors\$default",
                "setMiBackgroundBlendColorsNew\$default", "setMiBackgroundBlurModeCompat",
                "setMiBackgroundBlurRadiusCompat", "setMiBackgroundBlurScaleRatioCompat",
                "setMiSelfBlurTypeCompat", "setMiViewBlurModeCompat", "setPassWindowBlurEnabledCompat"),
        ).forEach { (className, names) ->
            runCatching {
                val cls = Xp.findClass(className, classLoader)
                cls.declaredMethods.filter {
                    it.name in names && java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                        it.parameterTypes.any { p -> View::class.java.isAssignableFrom(p) }
                }.forEach { m ->
                    m.isAccessible = true
                    Xp.hook("sysui.mini.glass." + Xp.slug(className.substringAfterLast('.')) + "." + Xp.slug(m.name), m) { chain ->
                        val list = recording
                        val bg = recordTarget
                        val args = chain.args.toTypedArray()
                        if (list == null || bg == null || recordDepth > 0) {
                            if (list == null && m.name == "setMiGlassSdfMaxSizeCompat") {
                                val at = args.indexOfFirst { it is View }
                                val v = args.getOrNull(at) as? View
                                if (v != null && v !is IslandNotificationBackgroundView && v.javaClass.name.contains("NotificationBackgroundView"))
                                    lastSdf = Recorded(m, Array(args.size) { i -> copyArray(args[i]) }, at)
                            }
                            return@hook chain.proceed()
                        }
                        val at = args.indexOfFirst { it === bg }
                        if (at < 0) return@hook chain.proceed()
                        recordDepth++
                        try {
                            chain.proceed()
                        } finally {
                            recordDepth--
                            val afterArgs = chain.args.toTypedArray()
                            list.add(Recorded(m, Array(afterArgs.size) { i -> copyArray(afterArgs[i]) }, at))
                        }
                    }
                }
            }.onFailure { Xp.w("MCMini: material recorder on $className unavailable: $it") }
        }
    }

    private fun copyArray(value: Any?): Any? = when (value) {
        is IntArray -> value.copyOf()
        is FloatArray -> value.copyOf()
        else -> value
    }

    private fun rowBackground(row: Any?): View? = runCatching {
        backgroundNormal?.invoke(injector?.invoke(row ?: return null)) as? View
    }.getOrNull()

    private fun styleName(): String? = runCatching {
        val owner = interactor?.get() ?: return null
        val lazy = viewStateLazy?.get(owner) ?: return null
        val flow = method(lazy, "getValue").invoke(lazy) ?: return null
        val vs = method(flow, "getValue").invoke(flow) ?: return null
        (stateField(vs, "notifStyle") as? Enum<*>)?.name
    }.getOrNull()

    /** One row effect's apply or clear, recorded off the row's background when it is the outermost. */
    private fun recordRow(chain: io.github.libxposed.api.XposedInterface.Chain, cls: Class<*>, clear: Boolean): Any? {
        val row = chain.args.firstOrNull() as? View
        val bg = if (effectDepth == 0 && recording == null) rowBackground(row) else null
        if (bg != null) {
            recordTarget = bg
            recording = ArrayList()
        }
        effectDepth++
        val result = try {
            chain.proceed()
        } finally {
            effectDepth--
        }
        if (bg != null) {
            val list = recording.orEmpty()
            recording = null
            recordTarget = null
            if (list.isNotEmpty()) {
                if (!clear) lastRow = WeakReference(row)
                val style = styleName() ?: "?"
                if (clear) clears[cls.simpleName] = Recipe(list, null, signature(cls.name, list, null))
                else keep("${cls.simpleName}/$style", list, bg.background)
            }
        }
        return result
    }

    private fun keep(key: String, list: List<Recorded>, bg: Drawable?) {
        val sig = signature(key, list, bg)
        if (recipes[key]?.signature == sig) return
        recipes[key] = Recipe(list, bg?.constantState, sig)
        MiniPlayerRuntime.matNoteFor("recipe <- $key: " + list.joinToString(" ; ") { it.method.name })
        onRecipe?.invoke(key)
    }

    /** A recipe's values: the effect, the background, and every call with its arguments. */
    private fun signature(effect: String, calls: List<Recorded>, bg: Drawable?): Any {
        val background: Any? = when (bg) {
            null -> null
            is GradientDrawable -> listOf(bg.javaClass.name, bg.color?.defaultColor, bg.color?.isStateful,
                bg.cornerRadius, MiniPlayerMaterialState.snapshot(bg.cornerRadii), bg.shape,
                bg.gradientType, bg.orientation, MiniPlayerMaterialState.snapshot(bg.colors))
            is android.graphics.drawable.ColorDrawable -> listOf(bg.javaClass.name, bg.color)
            else -> bg.javaClass.name
        }
        return listOf(effect, background, calls.map { call ->
            listOf(call.method, call.viewAt, call.args.mapIndexed { i, arg ->
                if (i == call.viewAt || arg is Context) null else MiniPlayerMaterialState.snapshot(arg)
            })
        })
    }

    // ---- choosing and replaying

    /** Whether a recipe with [key] is what the islands would wear now: worth dressing them again. */
    fun wouldWear(key: String): Boolean = state()?.key == key

    /** The key the islands are dressed by; falls back to system material_style before interactor binds. */
    fun islandKey(context: Context?): String? {
        val k = state()?.key
        if (k != null) {
            lastKnownKey = k
            return k
        }
        if (context == null) return lastKnownKey
        val glass = android.provider.Settings.Secure.getInt(context.contentResolver, "material_style", 1) == 1
        return when {
            glass && shadeGlass -> "NotificationRowGlassEffect/FALLBACK"
            glass -> "NotificationRowGlassOnKeyguardEffect/FALLBACK"
            else -> "NotificationRowBlurOnKeyguardEffect/FALLBACK"
        }
    }

    private var lastKnownKey: String? = null
    private val dressedAs = java.util.WeakHashMap<View, String>()

    /**
     * Dresses [view] directly with SystemUI's notification row blend and soft glass parameters,
     * falling back to a live recorded row recipe only if direct resource application throws.
     */
    fun replay(view: ImageView, classLoader: ClassLoader): String {
        val ctx = view.context
        val key = islandKey(ctx) ?: error("no material state yet")
        val s = state()
        val direct = runCatching { applyDirect(view, classLoader, s, key) }
        if (direct.isSuccess) return direct.getOrThrow()
        val recorded = recipes[key]
        if (recorded != null) {
            val before = dressedAs[view]
            if (before != null && before != key) {
                clears[before.substringBefore('/')]?.let { c -> play(view, c) }
            }
            view.setImageDrawable(null)
            view.background = recorded.background?.newDrawable(ctx.resources)?.mutate()
            play(view, recorded)
            applySdf(view, classLoader, isGlassKey(s, key))
            dressedAs[view] = key
            return key
        }
        throw direct.exceptionOrNull()!!
    }

    private fun isGlassKey(s: State?, key: String): Boolean =
        s?.typeName?.startsWith("GLASS") == true || key.contains("Glass")

    private fun applyDirect(view: ImageView, classLoader: ClassLoader, s: State?, key: String): String {
        val sysuiCtx = view.context
        val fixCtx = run {
            val owner = interactor?.get()
            if (s != null && owner != null && fixContextMethod != null) {
                fixContextMethod!!.invoke(owner, s.style, false) as Context
            } else if (isGlassKey(s, key)) {
                darkContext(sysuiCtx)
            } else {
                sysuiCtx
            }
        }
        val miBlurCls = Class.forName("com.miui.systemui.util.MiBlurCompat", false, classLoader)
        val miGlassCls = Class.forName("com.miui.systemui.util.MiGlassCompat", false, classLoader)
        val utilCls = Class.forName("com.android.systemui.statusbar.notification.utils.NotificationUtil", false, classLoader)
        val blurOpened = miBlurCls.getDeclaredMethod("getBackgroundBlurOpened", Context::class.java)
            .apply { isAccessible = true }.invoke(null, fixCtx) as? Boolean ?: true
        if (!blurOpened) error("background blur closed")

        val isGlass = isGlassKey(s, key)
        val before = dressedAs[view]
        if (before != null && before != key) {
            miBlurCls.getDeclaredMethod("setMiViewBlurModeCompat", Int::class.javaPrimitiveType, View::class.java)
                .apply { isAccessible = true }.invoke(null, 0, view)
            miBlurCls.getDeclaredMethod("clearMiBackgroundBlendColorCompat", View::class.java)
                .apply { isAccessible = true }.invoke(null, view)
            miGlassCls.getDeclaredMethod("setMiGlassCompat", View::class.java, FloatArray::class.java)
                .apply { isAccessible = true }.invoke(null, view, FloatArray(42))
            miGlassCls.getDeclaredMethod("setMiViewMaterialTypeCompat", Int::class.javaPrimitiveType, View::class.java)
                .apply { isAccessible = true }.invoke(null, 0, view)
        }

        view.setImageDrawable(null)
        view.background = null

        val res = fixCtx.resources
        fun resId(type: String, name: String): Int =
            res.getIdentifier(name, type, "com.android.systemui").also { require(it != 0) { "no $type/$name" } }

        val isKeyguardBlur = s?.typeName == "BLUR_ROW_ON_KEYGUARD" ||
            key.startsWith("NotificationRowBlurOnKeyguardEffect")
        val prefix = if (isKeyguardBlur) "notification_element_blend_keyguard" else "notification_element_blend_shade"
        val rawC1 = res.getColor(resId("color", "${prefix}_color_1"), fixCtx.theme)
        val m1 = res.getInteger(resId("integer", "${prefix}_mode_1"))
        val rawC2 = res.getColor(resId("color", "${prefix}_color_2"), fixCtx.theme)
        val m2 = res.getInteger(resId("integer", "${prefix}_mode_2"))

        val useSfgApi = isGlass && HyperLightSfgBridge.isApiMaterialActive()
        if (useSfgApi) {
            HyperLightSfgBridge.markManaged(view)
        } else {
            HyperLightSfgBridge.clearManaged(view)
        }
        val c1 = if (useSfgApi) {
            HyperLightSfgBridge.tuneBlendColor(rawC1, HyperLightSoftGlassClient.Tint.NOTIFICATION)
        } else rawC1
        val c2 = if (useSfgApi) {
            HyperLightSfgBridge.tuneBlendColor(rawC2, HyperLightSoftGlassClient.Tint.NOTIFICATION)
        } else rawC2

        miGlassCls.getDeclaredMethod("setMiViewMaterialTypeCompat", Int::class.javaPrimitiveType, View::class.java)
            .apply { isAccessible = true }.invoke(null, 0, view)
        utilCls.getDeclaredMethod("applyElementViewBlend", Context::class.java, View::class.java,
            Boolean::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(null, fixCtx, view, true, c1, m1, c2, m2, false)

        if (isGlass) {
            val arrayName = when {
                s?.typeName == "GLASS_ROW_FULL_AOD" -> "notification_glass_params_full_aod"
                shadeGlass || s?.typeName == "GLASS" ||
                    key.startsWith("NotificationRowGlassEffect/") ->
                    "notification_glass_params_normal"
                else -> "notification_glass_params_on_keyguard"
            }
            val rawParams = res.getStringArray(resId("array", arrayName))
            val baseParams = FloatArray(rawParams.size) { rawParams[it].toFloat() }
            val params = if (useSfgApi) {
                val scene = when {
                    s?.typeName == "GLASS_ROW_FULL_AOD" -> HyperLightSoftGlassClient.Scene.AOD
                    shadeGlass || s?.typeName == "GLASS" ||
                        key.startsWith("NotificationRowGlassEffect/") ->
                        HyperLightSoftGlassClient.Scene.NOTIFICATION
                    else -> HyperLightSoftGlassClient.Scene.LOCKSCREEN
                }
                HyperLightSfgBridge.tuneGlassParams(
                    baseParams,
                    scene,
                    HyperLightSoftGlassClient.Tint.NOTIFICATION,
                    MiniPlayerRuntime.aodDimFraction,
                    isLightWallpaper(),
                    true,
                )
            } else {
                baseParams
            }
            miGlassCls.getDeclaredMethod("setMiGlassCompat", View::class.java, FloatArray::class.java)
                .apply { isAccessible = true }.invoke(null, view, params)
            miGlassCls.getDeclaredMethod("setMiViewMaterialTypeCompat", Int::class.javaPrimitiveType, View::class.java)
                .apply { isAccessible = true }.invoke(null, 1, view)
        }
        applySdf(view, classLoader, isGlass)
        dressedAs[view] = key
        return (if (useSfgApi) "sfg:" else "direct:") + key
    }

    private fun applySdf(view: View, classLoader: ClassLoader, isGlass: Boolean) {
        val sdf = lastSdf
        if (sdf != null) {
            val args = sdf.args.copyOf()
            args[sdf.viewAt] = view
            runCatching { sdf.method.invoke(null, *args) }
            return
        }
        if (!isGlass) return
        runCatching {
            val dm = view.resources.displayMetrics
            val maxW = maxOf(view.width, dm.widthPixels).toFloat()
            val maxH = maxOf(view.height, (200f * dm.density).toInt()).toFloat()
            Class.forName("com.miui.systemui.util.MiGlassCompat", false, classLoader)
                .getDeclaredMethod("setMiGlassSdfMaxSizeCompat", View::class.java,
                    Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(null, view, maxW, maxH)
        }
    }

    private fun play(view: View, recipe: Recipe) {
        for (call in recipe.calls) {
            val args = call.args.copyOf()
            args[call.viewAt] = view
            call.method.invoke(null, *args)
        }
    }

    // ---- the words

    private var inkAt = 0L
    private var inkCached = intArrayOf(android.graphics.Color.WHITE, android.graphics.Color.WHITE)
    private var darkFor: WeakReference<Context>? = null
    /** The uiMode the kept dark Context was made under. */
    private var darkNight = false
    private var dark: Context? = null

    /**
     * The card's words as MiuiMediaViewControllerImpl.updateForegroundColors colours them: from a
     * dark Context in the full AOD or on glass, from SystemUI's own otherwise (light or dark as
     * the phone is) - media_primary_text, and notification_media_action_button_color for the
     * buttons. [0] the title, [1] the buttons. Asked on every disc frame, so held for a moment.
     */
    fun ink(context: Context): IntArray {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - inkAt < STATE_MS) return inkCached
        inkAt = now
        runCatching {
            val fullAod = fullAodFlag?.getBoolean(null) ?: false
            val glass = interactor?.get()?.let { glassMethod?.invoke(it) as? Boolean }
                ?: (android.provider.Settings.Secure.getInt(context.contentResolver, "material_style", 1) == 1)
            val from = if (fullAod || glass) darkContext(context) else context
            val ids = inkIds ?: context.resources.let { res ->
                intArrayOf(res.getIdentifier("media_primary_text", "color", "com.android.systemui"),
                    res.getIdentifier("notification_media_action_button_color", "color", "com.android.systemui"))
            }.also { require(it[0] != 0 && it[1] != 0) { "no media text colours" }; inkIds = it }
            inkCached = intArrayOf(from.getColor(ids[0]), from.getColor(ids[1]))
        }.onFailure { if (!inkFailed) { inkFailed = true; Xp.w("MCMini: ink unavailable, white: $it") } }
        return inkCached
    }

    private var inkFailed = false
    /** media_primary_text, notification_media_action_button_color: looked up once. */
    private var inkIds: IntArray? = null

    private fun darkContext(context: Context): Context {
        // createDarkContext hands the live Context back when the system is already in the night
        // mode instead of copying it (it does not have to for its own callers, which ask afresh
        // every time). That one follows the system into day: kept, it read the light colours and
        // the words turned black on glass, whose own words stayed white until SystemUI restarted
        // in the day (2026-11-30). The copy made in the day is fixed, so the keep is only good
        // for the mode it was made under.
        val night = (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (darkFor?.get() === context && darkNight == night) dark?.let { return it }
        val made = darkContextMethod?.invoke(null, context) as? Context ?: run {
            val config = android.content.res.Configuration(context.resources.configuration)
            config.uiMode = (config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            context.createConfigurationContext(config)
        }
        darkFor = WeakReference(context)
        darkNight = night
        dark = made
        return made
    }

    // ---- probe

    fun describe(): String {
        val s = state()
        return "imat=[state=${s?.let { "${it.typeName}/${it.styleName}" } ?: "none"} key=${s?.key ?: lastKnownKey} " +
            "interactor=${interactor?.get() != null} recipes={" +
            recipes.entries.joinToString(",") { (k, r) -> "$k:${r.calls.size}" } +
            "} clears={${clears.keys.joinToString(",")}} sdf=${lastSdf != null} row=${lastRow?.get() != null} " +
            "ink=${inkCached.joinToString("/") { Integer.toHexString(it) }}]"
    }

    /** Retirement: the views and the row it held. The hooks are the ledger's. */
    fun retire() {
        dressedAs.clear()
        lastRow = null
        recording = null
        recordTarget = null
        effectDepth = 0
        recordDepth = 0
        darkFor = null
        dark = null
    }
}

/** The OEM's state and the ink are read at most this often: about a frame. */
private const val STATE_MS = 32L

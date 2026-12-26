package com.os4.musiccover.shade;

import android.content.Context;
import android.content.res.Configuration;
import android.view.MotionEvent;
import android.view.View;
import android.widget.OverScroller;

import com.os4.musiccover.HyperLightCompat;
import com.os4.musiccover.Main;
import com.os4.musiccover.Settings;
import com.os4.musiccover.Xp;
import com.os4.musiccover.material.HyperLightSfgBridge;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * Installs all SystemUI/Keyguard hooks needed by {@link LockShadeController}.
 *
 * <p>Each hook sits in its own try/catch so missing or renamed OEM methods degrade gracefully
 * without taking down SystemUI. Every hook ID uses a compile-time literal registered in
 * {@code app/src/test/resources/hook-ids.txt}.
 */
public final class LockShadeHooks {
    private static final String TAG = "[MCLockShade] ";

    private LockShadeHooks() {}

    static boolean install(ClassLoader cl) {
        if (cl == null) return false;
        LockShadeBackdrop.initCompat(cl);
        LockShadeMaterial.initCompat(cl);
        int installed = 0;

        installed += hookKeyguardPanel(cl);
        installed += hookStatusBarAndShade(cl);
        installed += hookNotificationStack(cl);
        installed += hookKeyguardRepository(cl);
        installed += hookViewMediatorAndBars(cl);
        installed += hookWallpaperAndMaterial(cl);
        installed += hookTouchGestureAndModal(cl);
        installed += hookNoSinkAndLayout(cl);
        LockShadeController.registerTaskStackListener(cl);

        return installed > 0;
    }

    private static int hookKeyguardPanel(ClassLoader cl) {
        int count = 0;
        Class<?> kpvc = LockShadeReflection.keyguard(cl, "panel.KeyguardPanelViewController");
        if (kpvc == null) {
            Xp.w(TAG + "KeyguardPanelViewController not found");
            return 0;
        }
        try {
            Xp.hookAllConstructors("sysui.lockshade.kpvc_ctor", kpvc, chain -> {
                Object result = chain.proceed();
                LockShadeController.noteKeyguardPanel(chain.getThisObject());
                return result;
            });
            count++;
        } catch (Throwable t) {
            Xp.w(TAG + "kpvc ctor hook failed: " + t);
        }

        try {
            Xp.hookAll("sysui.lockshade.kpvc_update_vis", kpvc, "updateVisibility", chain -> {
                Object self = chain.getThisObject();
                LockShadeController.noteKeyguardPanel(self);
                if (LockShadeController.isSpoofingKeyguard() && !Main.realKeyguardLocked() && !Main.bouncerShown()) {
                    return null;
                }
                return chain.proceed();
            });
            count++;
        } catch (Throwable t) {
            Xp.w(TAG + "kpvc updateVisibility hook failed: " + t);
        }

        try {
            Xp.hookAll("sysui.lockshade.kpvc_update_elem", kpvc, "updateKeyguardElementsVisibility", chain -> {
                Object self = chain.getThisObject();
                LockShadeController.noteKeyguardPanel(self);
                if (LockShadeController.isSpoofingKeyguard() && !Main.realKeyguardLocked() && !Main.bouncerShown()) {
                    return null;
                }
                return chain.proceed();
            });
            count++;
        } catch (Throwable t) {
            Xp.w(TAG + "kpvc updateKeyguardElementsVisibility hook failed: " + t);
        }
        return count;
    }

    private static int hookStatusBarAndShade(ClassLoader cl) {
        int count = 0;
        try {
            Class<?> touchHandler = LockShadeReflection.sysui(cl, "statusbar.phone.MiuiStatusBarTouchHandler");
            if (touchHandler != null) {
                Xp.hookAll("sysui.lockshade.sb_touch", touchHandler, "onTouchEvent",
                        XposedInterface.PRIORITY_HIGHEST, chain -> {
                            MotionEvent ev = chain.getArgs().size() > 0 && chain.getArgs().get(0) instanceof MotionEvent
                                    ? (MotionEvent) chain.getArgs().get(0) : null;
                            if (LockShadeController.onStatusBarTouchEvent(chain.getThisObject(), ev)) {
                                return Boolean.TRUE;
                            }
                            return chain.proceed();
                        });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "MiuiStatusBarTouchHandler hook failed: " + t);
        }

        try {
            Class<?> npvc = LockShadeReflection.sysui(cl, "shade.NotificationPanelViewController");
            if (npvc != null) {
                Xp.hookAll("sysui.lockshade.npvc_exp_height", npvc, "setExpandedHeight", chain -> {
                    float h = firstFloatArg(chain);
                    LockShadeController.onOemPanelExpansionAttempt(h);
                    if (LockShadeController.isSpoofingKeyguard() && h > 0f && !Main.realKeyguardLocked()
                            && !Main.bouncerShown()
                            && (!LockShadeController.isControlCenterAppearing() || LockShadeController.isControlCenterSwitching())) {
                        Object[] args = chain.getArgs().toArray();
                        if (args.length > 0 && args[0] instanceof Float) {
                            args[0] = 0f;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.npvc_exp_frac", npvc, "setExpandedFraction", chain -> {
                    float f = firstFloatArg(chain);
                    LockShadeController.onOemPanelExpansionAttempt(f);
                    if (LockShadeController.isSpoofingKeyguard() && f > 0f && !Main.realKeyguardLocked()
                            && !Main.bouncerShown()
                            && (!LockShadeController.isControlCenterAppearing() || LockShadeController.isControlCenterSwitching())) {
                        Object[] args = chain.getArgs().toArray();
                        if (args.length > 0 && args[0] instanceof Float) {
                            args[0] = 0f;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.npvc_expand_notif", npvc, "expandToNotifications", chain -> {
                    if (LockShadeController.isActive()
                            || LockShadeController.onAnimateExpandNotificationsPanel()) {
                        return null;
                    }
                    return chain.proceed();
                });
                count += 3;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NPVC hook failed: " + t);
        }

        try {
            Class<?> npvci = LockShadeReflection.sysui(cl, "shade.NotificationPanelViewControllerInjector");
            if (npvci != null) {
                Xp.hookAll("sysui.lockshade.npvci_exp_height", npvci, "setExpandedHeightInternal$1", chain -> {
                    float h = firstFloatArg(chain);
                    LockShadeController.onOemPanelExpansionAttempt(h);
                    if (LockShadeController.isSpoofingKeyguard() && !Main.realKeyguardLocked()
                            && !Main.bouncerShown()
                            && (!LockShadeController.isControlCenterAppearing() || LockShadeController.isControlCenterSwitching())) {
                        // Short-circuit completely (matching HyperLight 1.2.5) so OEM panel
                        // expansion/empty-shade text logic never runs during LockShade.
                        return null;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.npvci_ext_touch", npvci, "handleExternalTouch", chain -> {
                    MotionEvent ev = chain.getArgs().size() > 0 && chain.getArgs().get(0) instanceof MotionEvent
                            ? (MotionEvent) chain.getArgs().get(0) : null;
                    if (LockShadeController.onExternalTouchEvent(ev)) {
                        return Boolean.TRUE;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.npvci_appear_changed", npvci, "onNotificationAppearChanged", chain -> {
                    if (LockShadeController.isActive()) {
                        java.util.List<Object> args = chain.getArgs();
                        if (args.size() >= 2 && Boolean.TRUE.equals(args.get(0)) && Boolean.TRUE.equals(args.get(1))) {
                            LockShadeController.onNativeSwitchSlideComplete();
                        }
                        return null;
                    }
                    return chain.proceed();
                });
                count += 3;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NPVCInjector hook failed: " + t);
        }

        try {
            Class<?> expInteractor = LockShadeReflection.sysui(cl, "shade.ShadeExpansionInteractor");
            if (expInteractor != null) {
                Xp.hookAll("sysui.lockshade.expand_notif_panel", expInteractor,
                        "animateExpandNotificationsPanel", chain -> {
                            if (LockShadeController.onAnimateExpandNotificationsPanel()) {
                                return null;
                            }
                            return chain.proceed();
                        });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "ShadeExpansionInteractor hook failed: " + t);
        }

        try {
            Class<?> expandCtrl = LockShadeReflection.sysui(cl, "shade.NotificationPanelExpandController");
            if (expandCtrl != null) {
                Xp.hookAll("sysui.lockshade.npec_visible", expandCtrl, "setVisible$2", chain -> {
                    LockShadeController.noteExpandController(chain.getThisObject());
                    if (!LockShadeController.isRestoringHost()
                            && LockShadeController.isSpoofingKeyguard()
                            && LockShadeController.isOpenOrDismissing()
                            && !Main.realKeyguardLocked() && !Main.bouncerShown()) {
                        java.util.List<Object> a = chain.getArgs();
                        if (!a.isEmpty() && Boolean.FALSE.equals(a.get(0))) {
                            Object[] args = a.toArray();
                            args[0] = Boolean.TRUE;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.npec_appearance", expandCtrl, "setAppearance", chain -> {
                    LockShadeController.noteExpandController(chain.getThisObject());
                    if (!LockShadeController.isRestoringHost()
                            && LockShadeController.isSpoofingKeyguard()
                            && LockShadeController.isOpenOrDismissing()
                            && !Main.realKeyguardLocked() && !Main.bouncerShown()) {
                        java.util.List<Object> a = chain.getArgs();
                        if (!a.isEmpty() && Boolean.FALSE.equals(a.get(0))) {
                            Object[] args = a.toArray();
                            args[0] = Boolean.TRUE;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.npec_show", expandCtrl, "show", chain -> {
                    LockShadeController.noteExpandController(chain.getThisObject());
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        return null;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.npec_hide", expandCtrl, "hide", chain -> {
                    LockShadeController.noteExpandController(chain.getThisObject());
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        return null;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.npec_expand_finish", expandCtrl, "onExpandFinish", chain -> {
                    LockShadeController.noteExpandController(chain.getThisObject());
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        return null;
                    }
                    return chain.proceed();
                });
                count += 5;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NotificationPanelExpandController hook failed: " + t);
        }

        try {
            Class<?> qsCtrl = LockShadeReflection.sysui(cl, "shade.QuickSettingsControllerImpl");
            if (qsCtrl != null) {
                Xp.hookAll("sysui.lockshade.qs_fling", qsCtrl, "flingQs", chain -> {
                    if (LockShadeController.isSpoofingKeyguard() && !Main.realKeyguardLocked()
                            && !Main.bouncerShown()
                            && (!LockShadeController.isControlCenterAppearing() || LockShadeController.isControlCenterSwitching())) {
                        return null;
                    }
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "QuickSettingsControllerImpl hook failed: " + t);
        }

        try {
            Class<?> scrimCls = LockShadeReflection.sysui(cl, "scrim.ScrimView");
            if (scrimCls != null) {
                Xp.hookAll("sysui.lockshade.scrim_alpha", scrimCls, "setViewAlpha", chain -> {
                    if (LockShadeController.isSpoofingKeyguard() && !Main.realKeyguardLocked()
                            && !Main.bouncerShown()
                            && (!LockShadeController.isControlCenterAppearing() || LockShadeController.isControlCenterSwitching())) {
                        java.util.List<Object> a = chain.getArgs();
                        if (!a.isEmpty()) {
                            Object a0 = a.get(0);
                            if (a0 instanceof Float && ((Float) a0) > 0f) {
                                Object[] args = a.toArray();
                                args[0] = 0f;
                                return chain.proceed(args);
                            }
                        }
                    }
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "ScrimView hook failed: " + t);
        }

        try {
            Class<?> nswc = LockShadeReflection.sysui(cl, "shade.NotificationShadeWindowControllerImpl");
            if (nswc != null) {
                Xp.hookAll("sysui.lockshade.nswc_apply", nswc, "apply", chain -> {
                    LockShadeController.noteWindowController(chain.getThisObject());
                    if (LockShadeController.isSpoofingKeyguard() && chain.getArgs().size() > 0) {
                        Object state = chain.getArgs().get(0);
                        if (state != null && !Main.realKeyguardLocked()
                                && !Main.bouncerShown()
                                && (!LockShadeController.isControlCenterAppearing() || LockShadeController.isControlCenterSwitching())) {
                            LockShadeReflection.setInt(state, "scrimsVisibility", 0);
                        }
                    }
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NotificationShadeWindowControllerImpl hook failed: " + t);
        }

        try {
            Class<?> animObj = LockShadeReflection.sysui(cl, "shade.MiuiPanelAnimValueObjectImpl");
            if (animObj != null) {
                Xp.hookAll("sysui.lockshade.panel_anim_visible", animObj, "changeVisible", chain -> {
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        java.util.List<Object> a = chain.getArgs();
                        if (a.size() >= 4 && a.get(2) instanceof Boolean && a.get(3) instanceof Boolean) {
                            boolean show = (Boolean) a.get(2);
                            boolean animate = (Boolean) a.get(3);
                            if (!show || animate) {
                                Object targetView = LockShadeReflection.getObj(chain.getThisObject(), "view");
                                if (targetView instanceof View
                                        && LockShadeController.isNsslOrAncestor((View) targetView)) {
                                    Object[] args = a.toArray();
                                    args[2] = Boolean.TRUE;
                                    args[3] = Boolean.FALSE;
                                    return chain.proceed(args);
                                }
                            }
                        }
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.panel_anim_expand", animObj, "changeExpand", chain -> {
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        return null;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.panel_anim_reset", animObj, "resetAnimValue", chain -> {
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        Object self = chain.getThisObject();
                        LockShadeReflection.setBool(self, "isVisibleAnimRunning", false);
                        LockShadeReflection.setBool(self, "isExpandAnimRunning", false);
                    }
                    return chain.proceed();
                });
                count += 3;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "MiuiPanelAnimValueObjectImpl hook failed: " + t);
        }

        try {
            Class<?> panelAnimCtrl = LockShadeReflection.sysui(
                    cl, "shade.MiuiNotificationPanelAnimControllerImpl");
            if (panelAnimCtrl != null) {
                Xp.hookAll("sysui.lockshade.panel_anim_begin", panelAnimCtrl,
                        "beginPanelExpandAnimation", chain -> {
                            if (LockShadeController.shouldSuppressStockPanelAnim()) {
                                return null;
                            }
                            return chain.proceed();
                        });
                Xp.hookAll("sysui.lockshade.panel_anim_start_vis", panelAnimCtrl,
                        "startPanelVisibleAnimation", chain -> {
                            if (LockShadeController.shouldSuppressStockPanelAnim()) {
                                return null;
                            }
                            return chain.proceed();
                        });
                String expAnimMethod = findMethodNameByPrefix(panelAnimCtrl, "startPanelExpandAnimation");
                if (expAnimMethod != null) {
                    Xp.hookAll("sysui.lockshade.panel_anim_start_exp", panelAnimCtrl,
                            expAnimMethod, chain -> {
                                if (LockShadeController.shouldSuppressStockPanelAnim()) {
                                    return null;
                                }
                                return chain.proceed();
                            });
                    count++;
                }
                count += 2;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "MiuiNotificationPanelAnimControllerImpl hook failed: " + t);
        }

        try {
            Class<?> expAnim = LockShadeReflection.sysui(cl, "shade.NotificationPanelExpansionAnimator");
            String expMethod = findMethodNameByPrefix(expAnim, "updateExpansion");
            if (expAnim != null && expMethod != null) {
                Xp.hookAll("sysui.lockshade.panel_exp_anim", expAnim, expMethod, chain -> {
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        return null;
                    }
                    return chain.proceed();
                });
                count++;
            }
            Class<?> stretchAnim = LockShadeReflection.sysui(cl, "shade.NotificationPanelStretchAnimator");
            String stretchMethod = findMethodNameByPrefix(stretchAnim, "updateStretch");
            if (stretchAnim != null && stretchMethod != null) {
                Xp.hookAll("sysui.lockshade.panel_stretch_anim", stretchAnim, stretchMethod, chain -> {
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        return null;
                    }
                    return chain.proceed();
                });
                count++;
            }
            Class<?> blurAnim = LockShadeReflection.sysui(cl, "shade.NotificationPanelBlurAnimator");
            String blurMethod = findMethodNameByPrefix(blurAnim, "updateBlurRatio");
            if (blurAnim != null && blurMethod != null) {
                Xp.hookAll("sysui.lockshade.panel_blur_anim", blurAnim, blurMethod, chain -> {
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        return null;
                    }
                    return chain.proceed();
                });
                count++;
            }
            Class<?> headerCb = LockShadeReflection.sysui(
                    cl, "controlcenter.shade.NotificationHeaderExpandController$notificationCallback$1");
            if (headerCb != null) {
                Xp.hookAll("sysui.lockshade.header_cb_appear", headerCb, "onAppearanceChanged", chain -> {
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        return null;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.header_cb_expand", headerCb, "onExpansionChanged", chain -> {
                    if (LockShadeController.shouldSuppressStockPanelAnim()) {
                        return null;
                    }
                    return chain.proceed();
                });
                count += 2;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "Panel expansion/stretch/blur/header animator hooks failed: " + t);
        }

        try {
            Class<?> dismissCtrl = LockShadeReflection.sysui(cl, "shade.NotificationDismissViewController");
            if (dismissCtrl != null) {
                Xp.hookAllConstructors("sysui.lockshade.dismiss_ctrl_ctor", dismissCtrl, chain -> {
                    Object res = chain.proceed();
                    LockShadeController.noteDismissViewController(chain.getThisObject());
                    return res;
                });
                Xp.hookAll("sysui.lockshade.dismiss_update_show", dismissCtrl, "updateShow", chain -> {
                    Object self = chain.getThisObject();
                    LockShadeController.noteDismissViewController(self);
                    if (LockShadeController.isActive()) {
                        LockShadeController.suppressOemDismissView(self);
                        return null;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.dismiss_update_appear", dismissCtrl, "updateAppearance$1", chain -> {
                    Object self = chain.getThisObject();
                    LockShadeController.noteDismissViewController(self);
                    if (LockShadeController.isActive()) {
                        LockShadeController.suppressOemDismissView(self);
                        return null;
                    }
                    return chain.proceed();
                });
                count += 3;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NotificationDismissViewController hooks failed: " + t);
        }
        return count;
    }

    private static int hookNotificationStack(ClassLoader cl) {
        int count = 0;
        Class<?> nssl = LockShadeReflection.sysui(cl, "statusbar.notification.stack.NotificationStackScrollLayout");
        if (nssl != null) {
            try {
                Xp.hookAll("sysui.lockshade.nssl_state", nssl, "setStatusBarState", chain -> {
                    LockShadeController.noteNssl(chain.getThisObject());
                    if (!LockShadeController.isRestoringHost() && LockShadeController.isSpoofingKeyguard()) {
                        java.util.List<Object> a = chain.getArgs();
                        if (!a.isEmpty() && a.get(0) instanceof Integer && ((Integer) a.get(0)) != 1) {
                            Object[] args = a.toArray();
                            args[0] = 1;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.nssl_scrolling", nssl, "setScrollingEnabled", chain -> {
                    LockShadeController.noteNssl(chain.getThisObject());
                    if (!LockShadeController.isRestoringHost() && LockShadeController.isSpoofingKeyguard()) {
                        java.util.List<Object> a = chain.getArgs();
                        if (!a.isEmpty() && Boolean.FALSE.equals(a.get(0))) {
                            Object[] args = a.toArray();
                            args[0] = Boolean.TRUE;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.nssl_expanded", nssl, "setIsExpanded", chain -> {
                    LockShadeController.noteNssl(chain.getThisObject());
                    if (!LockShadeController.isRestoringHost() && LockShadeController.isSpoofingKeyguard()) {
                        java.util.List<Object> a = chain.getArgs();
                        if (!a.isEmpty() && Boolean.FALSE.equals(a.get(0))) {
                            Object[] args = a.toArray();
                            args[0] = Boolean.TRUE;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.nssl_empty_click", nssl, "handleEmptySpaceClick", chain -> {
                    if (LockShadeController.isActive()) {
                        return Boolean.TRUE;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.nssl_clear_done", nssl, "finalizeClearAllAnimation", chain -> {
                    Object res = chain.proceed();
                    if (LockShadeController.isActive()) {
                        LockShadeController.noteNssl(chain.getThisObject());
                    }
                    return res;
                });
                Xp.hookAll("sysui.lockshade.nssl_scrollable_region", nssl, "isInScrollableRegion", chain -> {
                    if (LockShadeController.isActive()) {
                        MotionEvent ev = chain.getArgs().size() > 0 && chain.getArgs().get(0) instanceof MotionEvent
                                ? (MotionEvent) chain.getArgs().get(0) : null;
                        View stack = chain.getThisObject() instanceof View ? (View) chain.getThisObject() : null;
                        Boolean allow = LockShadeTouch.isInScrollableRegion(stack, ev);
                        if (allow != null) return allow;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.nssl_top_padding", nssl, "updateTopPadding", chain -> {
                    if (LockShadeController.isSuppressingStackEntryAnim()) {
                        LockShadeReflection.setBool(chain.getThisObject(), "mAnimateNextTopPaddingChange", false);
                        java.util.List<Object> a = chain.getArgs();
                        if (a.size() >= 2 && Boolean.TRUE.equals(a.get(1))) {
                            Object[] modified = a.toArray();
                            modified[1] = Boolean.FALSE;
                            return chain.proceed(modified);
                        }
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.nssl_update_children", nssl, "updateChildren", chain -> {
                    if (LockShadeController.isSuppressingStackEntryAnim()) {
                        LockShadeController.suppressNsslChildrenAnimation(chain.getThisObject());
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.nssl_start_anim_state", nssl, "startAnimationToState", chain -> {
                    if (LockShadeController.isSuppressingStackEntryAnim()) {
                        Object self = chain.getThisObject();
                        LockShadeController.suppressNsslChildrenAnimation(self);
                        LockShadeReflection.callOrNull(self, "applyCurrentState");
                        return null;
                    }
                    return chain.proceed();
                });
                count += 9;
            } catch (Throwable t) {
                Xp.w(TAG + "NSSL hooks failed: " + t);
            }
        }

        try {
            Class<?> nsslc = LockShadeReflection.sysui(
                    cl, "statusbar.notification.stack.NotificationStackScrollLayoutController");
            if (nsslc != null) {
                Xp.hookAll("sysui.lockshade.nsslc_update_alpha", nsslc, "updateAlpha", chain -> {
                    LockShadeController.noteNsslController(chain.getThisObject());
                    Object res = chain.proceed();
                    if (LockShadeController.isSpoofingKeyguard()) {
                        View v = LockShadeController.currentNssl();
                        if (v != null && v.getAlpha() < 0.99f) v.setAlpha(1f);
                    }
                    return res;
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NSSLController hook failed: " + t);
        }

        try {
            Class<?> nssli = LockShadeReflection.sysui(
                    cl, "statusbar.notification.stack.NotificationStackScrollLayoutInjector");
            if (nssli != null) {
                Xp.hookAll("sysui.lockshade.nssli_should_visible", nssli, "getShouldBeVisible", chain -> {
                    if (LockShadeController.isSpoofingKeyguard()) {
                        return Boolean.TRUE;
                    }
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NSSLInjector getShouldBeVisible hook failed: " + t);
        }

        try {
            Class<?> calcInj = LockShadeReflection.sysui(
                    cl, "statusbar.notification.stack.NotificationStackSizeCalculatorInjector");
            if (calcInj != null) {
                Xp.hookAll("sysui.lockshade.size_calc_lockscreen", calcInj, "onLockscreen", chain -> {
                    if (LockShadeController.isSpoofingKeyguard()) {
                        return Boolean.TRUE;
                    }
                    return chain.proceed();
                });
                count++;
            }
            Class<?> calc = LockShadeReflection.sysui(
                    cl, "statusbar.notification.stack.NotificationStackSizeCalculator");
            if (calc != null) {
                Xp.hookAllConstructors("sysui.lockshade.size_calc_ctor", calc, chain -> chain.proceed());
                Xp.hookAll("sysui.lockshade.size_calc_showable", calc, "isShowable", chain -> {
                    if (LockShadeController.isSpoofingKeyguard()) {
                        Object arg0 = chain.getArgs().size() > 0 ? chain.getArgs().get(0) : null;
                        if (arg0 instanceof View
                                && ((View) arg0).getVisibility() != View.GONE
                                && !isRowRemovedCached(arg0)
                                && isExpandableRowClassCached(arg0.getClass())) {
                            return Boolean.TRUE;
                        }
                    }
                    return chain.proceed();
                });
                count += 2;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "SizeCalculator hooks failed: " + t);
        }

        try {
            Class<?> ssa = LockShadeReflection.sysui(
                    cl, "statusbar.notification.stack.StackScrollAlgorithm");
            if (ssa != null) {
                Xp.hookAll("sysui.lockshade.stack_reset_states", ssa, "resetViewStates", chain -> {
                    Object res = chain.proceed();
                    if (LockShadeController.isActive()) {
                        Object self = chain.getThisObject();
                        View host = LockShadeController.currentNssl();
                        if (self != null && host != null && readAlgoHostView(self) == host) {
                            syncLayoutIndices(readAlgoTempState(self));
                        }
                    }
                    return res;
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "StackScrollAlgorithm hook failed: " + t);
        }

        try {
            Class<?> ssaInj = LockShadeReflection.sysui(
                    cl, "statusbar.notification.stack.StackStateAnimatorInjector");
            if (ssaInj != null && hasMethod(ssaInj, "applyWithoutAnimation")) {
                Xp.hookAll("sysui.lockshade.ssa_apply_no_anim", ssaInj,
                        "applyWithoutAnimation", chain -> {
                            if (LockShadeController.isSuppressingStackEntryAnim()) {
                                java.util.List<Object> a = chain.getArgs();
                                if (a.size() >= 2 && a.get(0) instanceof View && a.get(1) != null) {
                                    LockShadeReflection.callOrNull(a.get(1), "applyToView", a.get(0));
                                    return Boolean.TRUE;
                                }
                            }
                            return chain.proceed();
                        });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "StackStateAnimatorInjector hook failed: " + t);
        }

        return count;
    }

    private static int hookKeyguardRepository(ClassLoader cl) {
        int count = 0;
        try {
            Class<?> repo = LockShadeReflection.miuiSysui(
                    cl, "keyguard.data.repository.MiuiKeyguardRepositoryImpl");
            if (repo != null) {
                Xp.hookAllConstructors("sysui.lockshade.kg_repo_ctor", repo, chain -> {
                    Object res = chain.proceed();
                    LockShadeController.noteKeyguardRepository(chain.getThisObject());
                    return res;
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "MiuiKeyguardRepositoryImpl ctor hook failed: " + t);
        }

        try {
            Class<?> combineLambda = LockShadeReflection.miuiSysui(
                    cl, "keyguard.data.repository.MiuiKeyguardRepositoryImpl$isShowingKeyguardNotification$2$1");
            if (combineLambda == null) {
                combineLambda = LockShadeReflection.miuiSysui(
                        cl, "keyguard.data.repository.MiuiKeyguardRepositoryImpl$isShowingKeyguardNotification$1$1");
            }
            if (combineLambda != null) {
                Xp.hookAll("sysui.lockshade.kg_repo_notif", combineLambda, "invoke", chain -> {
                    if (LockShadeController.isSpoofingKeyguard()
                            && !Main.realKeyguardLocked() && !Main.bouncerShown()) {
                        return Boolean.TRUE;
                    }
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "MiuiKeyguardRepositoryImpl combine hook failed: " + t);
        }
        return count;
    }

    private static int hookViewMediatorAndBars(ClassLoader cl) {
        int count = 0;
        try {
            Class<?> kvm = LockShadeReflection.sysui(cl, "keyguard.KeyguardViewMediator");
            if (kvm != null) {
                Xp.hookAll("sysui.lockshade.kg_view_mediator_show", kvm, "showKeyguard", chain -> {
                    LockShadeController.onRealKeyguardShown("showKeyguard");
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "KeyguardViewMediator hook failed: " + t);
        }

        try {
            Class<?> bt = LockShadeReflection.sysui(cl, "shared.statusbar.phone.BarTransitions");
            if (bt != null) {
                Xp.hookAllConstructors("sysui.lockshade.bar_transitions_ctor", bt, chain -> {
                    Object res = chain.proceed();
                    LockShadeController.noteBarTransitions(chain.getThisObject());
                    return res;
                });
                Xp.hookAll("sysui.lockshade.bar_transitions_apply", bt, "applyModeBackground", chain -> {
                    Object self = chain.getThisObject();
                    LockShadeController.noteBarTransitions(self);
                    Object res = chain.proceed();
                    if (LockShadeController.isActive()) {
                        Object drawable = LockShadeReflection.getObj(self, "mBarBackground");
                        if (drawable != null) {
                            LockShadeReflection.setFloat(drawable, "mOverrideAlpha", 1f);
                            LockShadeReflection.setFloat(drawable, "mGradientAlpha", 0f);
                        }
                    }
                    return res;
                });
                count += 2;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "BarTransitions hooks failed: " + t);
        }
        return count;
    }

    private static int hookWallpaperAndMaterial(ClassLoader cl) {
        int count = 0;
        try {
            Class<?> wpMgr = LockShadeReflection.keyguard(cl, "wallpaper.MiuiKeyguardWallPaperManager");
            if (wpMgr != null) {
                Xp.hookAllConstructors("sysui.lockshade.wp_manager_ctor", wpMgr, chain -> {
                    Object res = chain.proceed();
                    LockShadeWallpaper.noteKeyguardWallpaperManager(chain.getThisObject());
                    return res;
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "MiuiKeyguardWallPaperManager ctor hook failed: " + t);
        }

        try {
            Class<?> wpCb = LockShadeReflection.keyguard(cl, "wallpaper.MiuiKeyguardWallPaperManager$4");
            if (wpCb != null) {
                Xp.hookAll("sysui.lockshade.wp_changed", wpCb, "onWallpaperChanged", chain -> {
                    LockShadeWallpaper.onSystemWallpaperChanged();
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "MiuiKeyguardWallPaperManager$4 hook failed: " + t);
        }

        try {
            Class<?> matInt = LockShadeReflection.sysui(
                    cl, "statusbar.notification.style.domain.NotificationMaterialStateInteractor");
            if (matInt != null) {
                Xp.hookAllConstructors("sysui.lockshade.mat_interactor_ctor", matInt, chain -> {
                    Object res = chain.proceed();
                    LockShadeMaterial.noteMaterialInteractor(chain.getThisObject());
                    return res;
                });
                Xp.hookAll("sysui.lockshade.mat_interactor_fix_ctx", matInt, "getFixUiModeContext", chain -> {
                    LockShadeMaterial.noteMaterialInteractor(chain.getThisObject());
                    java.util.List<Object> args = chain.getArgs();
                    if (args != null && args.size() >= 2
                            && LockShadeMaterial.shouldForceKeyguardFixContext(
                                    LockShadeController.isActive(),
                                    Main.realKeyguardLocked(),
                                    false,
                                    args.get(1))) {
                        Object[] copy = args.toArray();
                        copy[1] = Boolean.TRUE;
                        return chain.proceed(copy);
                    }
                    return chain.proceed();
                });
                count += 2;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NotificationMaterialStateInteractor hook failed: " + t);
        }

        try {
            Class<?> binder = LockShadeReflection.sysui(
                    cl, "statusbar.notification.style.view.ExpandableNotificationRowViewBinder");
            if (binder != null) {
                Xp.hookAll("sysui.lockshade.row_bind_effect", binder, "bindInternal$updateEffect", chain -> {
                    Object res = chain.proceed();
                    if (LockShadeController.isActive()) {
                        for (Object a : chain.getArgs()) {
                            if (a instanceof View) {
                                LockShadeMaterial.onViewEffectMutated((View) a, null, false);
                                break;
                            }
                        }
                    }
                    return res;
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "ExpandableNotificationRowViewBinder hook failed: " + t);
        }

        try {
            Class<?> miGlass = LockShadeReflection.miuiSysui(cl, "util.MiGlassCompat");
            if (miGlass != null) {
                Xp.hookAll("sysui.lockshade.miglass_set", miGlass, "setMiGlassCompat",
                        XposedInterface.PRIORITY_HIGHEST, chain -> {
                    if (LockShadeController.isActive() && !Main.realKeyguardLocked()) {
                        View v = null;
                        for (Object a : chain.getArgs()) {
                            if (a instanceof View) {
                                v = (View) a;
                                break;
                            }
                        }
                        boolean modified = false;
                        Object[] args = null;
                        if (!LockShadeMaterial.isApplyingOwnMaterial()
                                && LockShadeMaterial.shouldCheckMiGlassCompatOverride(v)) {
                            args = chain.getArgs().toArray();
                            modified = LockShadeMaterial.onMiGlassCompatBefore(v, args);
                        }
                        if (LockShadeMaterial.shouldTagForHyperLightLockscreenGlass(v)) {
                            Object prevTag = v.getTag();
                            boolean setTag = !LockShadeMaterial.HYPERLIGHT_LOCKSCREEN_GLASS_TAG.equals(prevTag);
                            if (setTag) {
                                v.setTag(LockShadeMaterial.HYPERLIGHT_LOCKSCREEN_GLASS_TAG);
                            }
                            try {
                                return modified ? chain.proceed(args) : chain.proceed();
                            } finally {
                                if (setTag) {
                                    v.setTag(prevTag);
                                }
                            }
                        }
                        if (modified) {
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                count++;
            }

            Class<?> miBlur = LockShadeReflection.miuiSysui(cl, "util.MiBlurCompat");
            if (miBlur != null) {
                Xp.hookAll("sysui.lockshade.miblur_view_mode", miBlur, "setMiViewBlurModeCompat", chain -> {
                    Object res = chain.proceed();
                    if (!LockShadeMaterial.isApplyingOwnMaterial()) {
                        View target = firstViewArg(chain.getArgs());
                        if (LockShadeMaterial.isNotificationMaterialTarget(target)) {
                            for (Object a : chain.getArgs()) {
                                if (a instanceof Integer) {
                                    LockShadeMaterial.onSystemBlurViewModeObserved((Integer) a);
                                    break;
                                }
                            }
                        }
                    }
                    return res;
                });
                count++;
            }

            Class<?> notifUtil = LockShadeReflection.sysui(
                    cl, "statusbar.notification.utils.NotificationUtil");
            if (notifUtil != null) {
                Xp.hookAll("sysui.lockshade.notif_element_blend", notifUtil, "applyElementViewBlend",
                        XposedInterface.PRIORITY_HIGHEST, chain -> {
                            if (LockShadeController.isActive()
                                    && !Main.realKeyguardLocked()
                                    && !LockShadeMaterial.isApplyingOwnMaterial()
                                    && HyperLightSfgBridge.isApiMaterialActive()) {
                                Object[] args = chain.getArgs().toArray();
                                if (LockShadeMaterial.onApplyElementViewBlendBefore(args)) {
                                    return chain.proceed(args);
                                }
                            }
                            return chain.proceed();
                        });
                count++;
            }

            try {
                Xp.hookAll("sysui.lockshade.view_miglass_tag", View.class, "setMiGlass",
                        XposedInterface.PRIORITY_HIGHEST, chain -> {
                            if (LockShadeController.isActive() && !Main.realKeyguardLocked()) {
                                Object self = chain.getThisObject();
                                if (self instanceof View) {
                                    View v = (View) self;
                                    if (HyperLightSfgBridge.isApiMaterialActive()) {
                                        if (!LockShadeMaterial.isApplyingOwnMaterial()
                                                && LockShadeMaterial.isNotificationMaterialTarget(v)) {
                                            Object[] args = chain.getArgs().toArray();
                                            int action = LockShadeMaterial.onSfgViewSetMiGlassBefore(v, args);
                                            if (action == LockShadeMaterial.SFG_VIEW_GLASS_BLOCK_STALE) {
                                                return null;
                                            }
                                            if (action == LockShadeMaterial.SFG_VIEW_GLASS_TUNE_DIRECT) {
                                                return chain.proceed(args);
                                            }
                                        }
                                    } else if (HyperLightSfgBridge.isLegacyCompatActive()
                                            && LockShadeMaterial.shouldTagForHyperLightLockscreenGlass(v)) {
                                        float[] inParams = null;
                                        java.util.List<Object> args = chain.getArgs();
                                        if (args != null) {
                                            for (int i = 0, n = args.size(); i < n; i++) {
                                                Object a = args.get(i);
                                                if (a instanceof float[]) {
                                                    inParams = (float[]) a;
                                                    break;
                                                }
                                            }
                                        }
                                        Object prevTag = v.getTag();
                                        boolean setTag = !LockShadeMaterial.HYPERLIGHT_LOCKSCREEN_GLASS_TAG.equals(prevTag);
                                        if (setTag) {
                                            v.setTag(LockShadeMaterial.HYPERLIGHT_LOCKSCREEN_GLASS_TAG);
                                        }
                                        LockShadeMaterial.beginViewSetMiGlass(v, inParams);
                                        try {
                                            return chain.proceed();
                                        } finally {
                                            LockShadeMaterial.endViewSetMiGlass();
                                            if (setTag) {
                                                v.setTag(prevTag);
                                            }
                                        }
                                    }
                                }
                            }
                            return chain.proceed();
                        });
                count++;
            } catch (Throwable t) {
                Xp.w(TAG + "View.setMiGlass tag hook failed: " + t);
            }

            try {
                Xp.hookAll("sysui.lockshade.view_miglass_guard", View.class, "setMiGlass",
                        XposedInterface.PRIORITY_LOWEST, chain -> {
                            if (LockShadeController.isActive() && !Main.realKeyguardLocked()) {
                                Object self = chain.getThisObject();
                                if (self instanceof View
                                        && LockShadeMaterial.isNotificationMaterialTarget((View) self)) {
                                    if (HyperLightSfgBridge.isApiMaterialActive()) {
                                        if (LockShadeMaterial.shouldBlockPostSfgViewSetMiGlass(
                                                (View) self, chain.getArgs())) {
                                            return null;
                                        }
                                    } else if (HyperLightSfgBridge.isLegacyCompatActive()) {
                                        if (LockShadeMaterial.shouldBlockPostHyperLightViewSetMiGlass(
                                                (View) self, chain.getArgs())) {
                                            return null;
                                        }
                                    }
                                }
                            }
                            return chain.proceed();
                        });
                count++;
            } catch (Throwable t) {
                Xp.w(TAG + "View.setMiGlass guard hook failed: " + t);
            }

            count += hookViewEffects(cl);
        } catch (Throwable t) {
            Xp.w(TAG + "MiGlassCompat/MiBlurCompat/ViewEffect hooks failed: " + t);
        }
        return count;
    }

    private static final class ResolvedEffect {
        final Object instance;
        final Method applyMethod;

        ResolvedEffect(Object instance, Method applyMethod) {
            this.instance = instance;
            this.applyMethod = applyMethod;
        }
    }

    private static final ThreadLocal<Integer> sEffectRedirectDepth = new ThreadLocal<>();
    private static final ConcurrentHashMap<String, ResolvedEffect> EFFECT_CACHE = new ConcurrentHashMap<>();

    private static int effectRedirectDepth() {
        Integer d = sEffectRedirectDepth.get();
        return d != null ? d : 0;
    }

    private static void setEffectRedirectDepth(int d) {
        if (d <= 0) sEffectRedirectDepth.remove();
        else sEffectRedirectDepth.set(d);
    }

    private static ResolvedEffect resolveEffect(ClassLoader cl, String simpleName) {
        if (cl == null || simpleName == null) return null;
        ResolvedEffect cached = EFFECT_CACHE.get(simpleName);
        if (cached != null) return cached;
        try {
            Class<?> cls = LockShadeReflection.sysui(
                    cl, "statusbar.notification.style.vieweffect." + simpleName);
            if (cls == null) return null;
            Field f = cls.getDeclaredField("INSTANCE");
            if (!Modifier.isStatic(f.getModifiers())) return null;
            f.setAccessible(true);
            Object inst = f.get(null);
            if (inst == null) return null;
            Method apply = null;
            for (Method m : cls.getDeclaredMethods()) {
                if (!"apply".equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 2 && Context.class.isAssignableFrom(pt[1])) {
                    m.setAccessible(true);
                    if (pt[0] == Object.class) {
                        apply = m;
                        break;
                    }
                    if (apply == null) apply = m;
                }
            }
            if (apply == null) return null;
            ResolvedEffect resolved = new ResolvedEffect(inst, apply);
            EFFECT_CACHE.putIfAbsent(simpleName, resolved);
            return resolved;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int hookViewEffects(ClassLoader cl) {
        String[] effectNames = {
                "NotificationRowBlurEffect",
                "NotificationRowBlurOnKeyguardEffect",
                "NotificationRowGlassEffect",
                "NotificationRowGlassFullAodEffect",
                "NotificationRowGlassOnKeyguardEffect",
                "NotificationRowGlassOnKeyguardLightWallPaperEffect",
                "NotificationRowNormalEffect",
                "HeadsUpNotificationBlurEffect",
                "HeadsUpNotificationGlassEffect",
                "HeadsUpNotificationGlassDarkEffect",
                "FocusNotificationBlurEffect",
                "FocusNotificationBlurOnKeyguardEffect",
                "FocusNotificationGlassCustomBgEffect",
                "FocusNotificationGlassEffect",
                "FocusNotificationGlassFullAodEffect",
                "FocusNotificationGlassOnKeyguardEffect",
                "FocusNotificationGlassOnKeyguardLightWallPaperEffect",
                "FocusNotificationNormalCustomBgEffect",
                "FocusNotificationNormalEffect",
                "MediaViewBlurEffect",
                "MediaViewBlurOnKeyguardEffect",
                "MediaViewGlassEffect",
                "MediaViewGlassFullAodEffect",
                "MediaViewGlassOnKeyguardEffect",
                "MediaViewGlassOnKeyguardLightWallPaperEffect",
                "MediaViewNormalEffect",
                "GroupCollapseButtonBlurEffect",
                "GroupCollapseButtonGlassEffect",
                "GroupCollapseButtonGlassOnKeyguardEffect",
                "GroupCollapseButtonGlassOnKeyguardLightWallPaperEffect",
                "GroupCollapseButtonNormalEffect",
                "GroupCollapseButtonNormalOnKeyguardLightWallPaperEffect",
                "FlipRowGlassEffect",
                "NotificationDismissViewBlurEffect",
                "NotificationDismissViewGlassEffect",
                "NotificationDismissViewNormalEffect"
        };
        int wired = 0;
        for (final String name : effectNames) {
            try {
                Class<?> effCls = LockShadeReflection.sysui(
                        cl, "statusbar.notification.style.vieweffect." + name);
                if (effCls == null) continue;
                Xp.hookAll("sysui.lockshade.vieweffect.apply." + name, effCls, "apply", chain -> {
                    int depth = effectRedirectDepth();
                    java.util.List<Object> args = chain.getArgs();
                    if (LockShadeMaterial.shouldRedirectUnlockedViewEffect(
                            LockShadeController.isActive(),
                            Main.realKeyguardLocked(),
                            false,
                            LockShadeMaterial.isApplyingOwnMaterial(),
                            depth,
                            name)
                            && args != null
                            && args.size() >= 2
                            && args.get(0) != null
                            && args.get(1) instanceof Context) {
                        boolean lightWall = LockShadeMaterial.isLightWallpaperFromInteractor();
                        String targetName = LockShadeMaterial.keyguardEffectForUnlocked(name, lightWall);
                        ResolvedEffect targetEff = resolveEffect(cl, targetName);
                        if (targetEff == null && lightWall) {
                            targetName = LockShadeMaterial.keyguardEffectForUnlocked(name, false);
                            targetEff = resolveEffect(cl, targetName);
                        }
                        if (targetEff != null) {
                            Context effCtx = LockShadeMaterial.resolveKeyguardEffectContext(
                                    (Context) args.get(1), lightWall);
                            setEffectRedirectDepth(depth + 1);
                            try {
                                targetEff.applyMethod.invoke(targetEff.instance, args.get(0), effCtx);
                                LockShadeMaterial.onViewEffectMutated(firstViewArg(args), targetName, false);
                                return null;
                            } catch (Throwable t) {
                                Xp.w(TAG + "ViewEffect redirect failed (" + name + " -> " + targetName + "): " + t);
                            } finally {
                                setEffectRedirectDepth(depth);
                            }
                        }
                    }
                    Object res;
                    setEffectRedirectDepth(depth + 1);
                    try {
                        res = chain.proceed();
                    } finally {
                        setEffectRedirectDepth(depth);
                    }
                    if (depth == 0) {
                        View firstView = firstViewArg(args);
                        LockShadeMaterial.onViewEffectMutated(firstView, name, false);
                    }
                    return res;
                });
                Xp.hookAll("sysui.lockshade.vieweffect.clear." + name, effCls, "clear", chain -> {
                    Object res = chain.proceed();
                    View firstView = firstViewArg(chain.getArgs());
                    LockShadeMaterial.onViewEffectMutated(firstView, name, true);
                    return res;
                });
                wired += 2;
            } catch (Throwable t) {
                Xp.w(TAG + "ViewEffect hook failed (" + name + "): " + t);
            }
        }
        return wired;
    }

    private static boolean sInSysUiStateHook;

    private static int hookTouchGestureAndModal(ClassLoader cl) {
        int count = 0;

        try {
            Class<?> strm = LockShadeReflection.sysui(cl, "statusbar.phone.ShadeTouchableRegionManager");
            if (strm != null) {
                Xp.hookAll("sysui.lockshade.shade_touch_region", strm,
                        "shouldMakeEntireScreenTouchable", chain -> {
                            if (!Main.realKeyguardLocked()
                                    && LockShadeController.isActive()
                                    && !LockShadeState.shouldReleaseTouchableOnDismiss(
                                            LockShadeController.state(),
                                            LockShadeController.progress(),
                                            LockShadeController.target(),
                                            false)) {
                                return Boolean.TRUE;
                            }
                            return chain.proceed();
                        });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "ShadeTouchableRegionManager hook failed: " + t);
        }

        try {
            Class<?> go = LockShadeReflection.miuiSysui(cl, "controller.GestureObserver");
            if (go != null) {
                Xp.hookAllConstructors("sysui.lockshade.gesture_obs_ctor", go, chain -> {
                    Object res = chain.proceed();
                    LockShadeController.noteGestureObserver(chain.getThisObject());
                    return res;
                });
                Xp.hookAll("sysui.lockshade.gesture_obs_flags", go, "updateSystemUIStateFlags", chain -> {
                    LockShadeController.noteGestureObserver(chain.getThisObject());
                    if (LockShadeController.isActive() && !Main.realKeyguardLocked()) {
                        LockShadeController.syncSysUiStateFlag(true);
                    }
                    return chain.proceed();
                });
                count += 2;
            }
            Class<?> go4 = LockShadeReflection.miuiSysui(cl, "controller.GestureObserver$4");
            if (go4 != null) {
                Xp.hookAll("sysui.lockshade.gesture_obs_panel", go4, "onPanelExpanded", chain -> {
                    if (LockShadeController.isActive() && !Main.realKeyguardLocked()) {
                        java.util.List<Object> a = chain.getArgs();
                        if (!a.isEmpty() && Boolean.FALSE.equals(a.get(0))) {
                            Object[] args = a.toArray();
                            args[0] = Boolean.TRUE;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                count++;
            }
            Class<?> sysUiState = LockShadeReflection.sysui(cl, "model.SysUiStateImpl");
            if (sysUiState != null) {
                Xp.hookAll("sysui.lockshade.sysui_state_commit", sysUiState, "commitUpdate", chain -> {
                    Object self = chain.getThisObject();
                    LockShadeController.noteSysUiState(self);
                    if (!sInSysUiStateHook && LockShadeController.isActive() && !Main.realKeyguardLocked()) {
                        sInSysUiStateHook = true;
                        try {
                            LockShadeReflection.callOrNull(self, "setFlag",
                                    LockShadeController.SYSUI_FLAG_LOCK_SHADE, Boolean.TRUE);
                        } finally {
                            sInSysUiStateHook = false;
                        }
                    }
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "GestureObserver/SysUiState hooks failed: " + t);
        }

        try {
            Class<?> starter = LockShadeReflection.sysui(
                    cl, "statusbar.phone.StatusBarNotificationActivityStarter");
            if (starter != null) {
                Xp.hookAll("sysui.lockshade.starter_intent", starter, "startNotificationIntentPublic", chain -> {
                    if (LockShadeController.isActive()) {
                        LockShadeController.endSession(true, "notif-intent");
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.starter_guts", starter, "startNotificationGutsIntent", chain -> {
                    if (LockShadeController.isActive()) {
                        LockShadeController.endSession(true, "guts-intent");
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.starter_fullscreen", starter, "launchFullScreenIntent", chain -> {
                    if (LockShadeController.isActive()) {
                        LockShadeController.endSession(true, "fullscreen-intent");
                    }
                    return chain.proceed();
                });
                count += 3;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NotificationActivityStarter hooks failed: " + t);
        }

        try {
            Class<?> hunAnim = LockShadeReflection.sysui(
                    cl, "statusbar.notification.policy.HeadsUpManagerInjectorImpl$doDisappearAnimation$1$2$1");
            if (hunAnim != null) {
                Xp.hookAll("sysui.lockshade.hun_disappear_frame", hunAnim, "doFrame", chain -> {
                    if (LockShadeController.isActive() && !Main.realKeyguardLocked()) {
                        return null;
                    }
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "HeadsUpManager disappear guard hook failed: " + t);
        }

        try {
            Class<?> blurProv = LockShadeReflection.miuiSysui(
                    cl, "shade.blur.ShadeBlendBlurControllerImpl$BlurProvider");
            if (blurProv != null) {
                Xp.hookAll("sysui.lockshade.blur_provider_enable", blurProv, "setEnabled",
                        chain -> handleBlurProviderCall(chain, "setEnabled"));
                Xp.hookAll("sysui.lockshade.blur_provider_pass", blurProv, "setPassBlur",
                        chain -> handleBlurProviderCall(chain, "setPassBlur"));
                Xp.hookAll("sysui.lockshade.blur_provider_ratio", blurProv, "setBlurRatio",
                        chain -> handleBlurProviderCall(chain, "setBlurRatio"));
                Xp.hookAll("sysui.lockshade.blur_provider_max_radius", blurProv, "updateMaxRadius",
                        chain -> handleBlurProviderCall(chain, "updateMaxRadius"));
                Xp.hookAll("sysui.lockshade.blur_provider_glass_ratio", blurProv, "applyGlassBlurBlurRatio",
                        chain -> handleBlurProviderCall(chain, "applyGlassBlurBlurRatio"));
                count += 5;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "BlurProvider hooks failed: " + t);
        }

        try {
            // ART inlines ShadeWrapper#getExpanded and ShadeSwitchControllerImpl into window touch
            // methods, breaking NC <-> CC horizontal switching unless deoptimized.
            Class<?> shadeWinCls = LockShadeReflection.sysui(cl, "shade.NotificationShadeWindowView");
            deoptimizeAll(shadeWinCls, "onInterceptTouchEvent", "onTouchEvent");
            Class<?> startableCls = LockShadeReflection.miuiSysui(cl, "shade.ShadeStartable");
            deoptimizeAll(startableCls, "getAnyPanelExpanded");
        } catch (Throwable t) {
            Xp.w(TAG + "ShadeWindowView/ShadeStartable deoptimize failed: " + t);
        }

        try {
            Class<?> swCtrl = LockShadeReflection.miuiSysui(cl, "shade.ShadeSwitchControllerImpl");
            if (swCtrl != null) {
                deoptimizeAll(swCtrl,
                        "getNotificationExpanded",
                        "getHandlingEventTarget",
                        "isSwitchable",
                        "tryFinishSwitching",
                        "switchToControlCenter",
                        "switchToNotification",
                        "setSwitching",
                        "performProgressChanged",
                        "access$finishIfNoPanelExpanded");
                Xp.hookAllConstructors("sysui.lockshade.switch_ctrl_ctor", swCtrl, chain -> {
                    Object res = chain.proceed();
                    LockShadeController.noteSwitchController(chain.getThisObject());
                    return res;
                });
                Xp.hookAll("sysui.lockshade.switch_ctrl_set", swCtrl, "setSwitching", chain -> {
                    Object self = chain.getThisObject();
                    boolean switching = chain.getArgs().size() > 0 && Boolean.TRUE.equals(chain.getArgs().get(0));
                    if (switching) {
                        LockShadeController.onNativeSwitchSetSwitching(self, true);
                    }
                    Object res = chain.proceed();
                    if (!switching) {
                        LockShadeController.onNativeSwitchSetSwitching(self, false);
                    }
                    return res;
                });
                Xp.hookAll("sysui.lockshade.switch_ctrl_prog", swCtrl, "performProgressChanged", chain -> {
                    LockShadeController.noteSwitchController(chain.getThisObject());
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.switch_ctrl_switchable", swCtrl, "isSwitchable", chain -> {
                    if (LockShadeController.isActive() && LockShadeController.isTopRightCcPullMode()) {
                        return Boolean.FALSE;
                    }
                    return chain.proceed();
                });
                count += 4;
            }

            Class<?> shadeWrapper = LockShadeReflection.miuiSysui(cl, "shade.NotificationShadeWrapper");
            if (shadeWrapper != null) {
                deoptimizeAll(shadeWrapper,
                        "getExpanded",
                        "getSwitchable",
                        "getContainer",
                        "getPanelBorder",
                        "getAllowParentInterceptSwitchEvent",
                        "updateExpanded");
                Xp.hookAllConstructors("sysui.lockshade.shade_wrapper_ctor", shadeWrapper, chain -> {
                    Object res = chain.proceed();
                    LockShadeController.noteShadeWrapper(chain.getThisObject());
                    return res;
                });
                Xp.hookAll("sysui.lockshade.shade_wrapper_expanded", shadeWrapper, "getExpanded", chain -> {
                    if (LockShadeController.isActive() && !LockShadeController.isTopRightCcPullMode()) {
                        return Boolean.TRUE;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.shade_wrapper_container", shadeWrapper, "getContainer", chain -> {
                    if (LockShadeController.isActive()) {
                        View root = LockShadeController.currentRootView();
                        if (root != null) return root;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.shade_wrapper_border", shadeWrapper, "getPanelBorder", chain -> {
                    if (LockShadeController.isActive() && LockShadeController.isScreenLandscape()) {
                        Object border = LockShadeController.nativeSwitchPanelBorder();
                        if (border != null) return border;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.shade_wrapper_allow", shadeWrapper,
                        "getAllowParentInterceptSwitchEvent", chain -> {
                            if (LockShadeController.isActive()) {
                                return Boolean.valueOf(LockShadeController.canAllowNativeSwitchIntercept());
                            }
                            return chain.proceed();
                        });
                Xp.hookAll("sysui.lockshade.shade_wrapper_show", shadeWrapper, "switchShow", chain -> {
                    if (LockShadeController.isActive()) {
                        return null;
                    }
                    if (LockShadeController.onNativeSwitchShow()) {
                        return null;
                    }
                    LockShadeMaterial.onNativeUnlockedShadeShow(
                            LockShadeController.currentNotificationContainer(),
                            LockShadeController.currentNssl());
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.shade_wrapper_hide", shadeWrapper, "switchHide", chain -> {
                    if (LockShadeController.isActive()) {
                        LockShadeController.exitToControlCenterSwitch();
                        return null;
                    }
                    return chain.proceed();
                });
                Xp.hookAll("sysui.lockshade.shade_wrapper_expand", shadeWrapper, "expand", chain -> {
                    if (LockShadeController.isActive()
                            || LockShadeController.onAnimateExpandNotificationsPanel()) {
                        return null;
                    }
                    return chain.proceed();
                });
                count += 8;
            }

            Class<?> notifHandler = LockShadeReflection.miuiSysui(
                    cl, "shade.ShadeSwitchControllerImpl$notification$1");
            if (notifHandler != null) {
                deoptimizeAll(notifHandler,
                        "onExpandChanged",
                        "setTriggerAppeared",
                        "updateTransX");
                Xp.hookAll("sysui.lockshade.switch_notif_transx", notifHandler, "updateTransX", chain -> {
                    Object res = chain.proceed();
                    LockShadeController.onNativeSwitchTransXUpdated(chain.getThisObject());
                    return res;
                });
                Xp.hookAll("sysui.lockshade.switch_notif_trigger", notifHandler, "setTriggerAppeared", chain -> {
                    if (LockShadeState.shouldSuppressSwitchTriggerAnim(
                            LockShadeController.isActive(),
                            LockShadeController.isControlCenterSwitching(),
                            LockShadeController.isNativeSwitchDragging())) {
                        java.util.List<Object> a = chain.getArgs();
                        if (a.size() >= 2 && Boolean.TRUE.equals(a.get(1))) {
                            Object[] args = a.toArray();
                            args[1] = Boolean.FALSE;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                count += 2;
            }

            deoptimizeAll(LockShadeReflection.miuiSysui(cl, "shade.ShadeSwitchControllerImpl$start$1"));

            Class<?> combinedBlur = LockShadeReflection.miuiSysui(
                    cl, "shade.blur.ShadeBlurController$combinedBlurRatio$1");
            if (combinedBlur != null) {
                Xp.hookAll("sysui.lockshade.shade_blur_ratio", combinedBlur, "invoke", chain -> {
                    if (LockShadeController.isActive()
                            && !LockShadeController.isTopRightCcPullMode()
                            && chain.getArgs().size() >= 4) {
                        Object[] args = chain.getArgs().toArray();
                        args[0] = 0f;
                        args[2] = Boolean.TRUE;
                        args[3] = LockShadeController.nativeSwitchProgress();
                        return chain.proceed(args);
                    }
                    return chain.proceed();
                });
                count++;
            }

            Class<?> ctrlBlur = LockShadeReflection.miuiSysui(
                    cl, "shade.blur.ShadeWindowBlurControllerImpl$ctrlBlurRatio$2$1");
            if (ctrlBlur != null) {
                Xp.hookAll("sysui.lockshade.ctrl_blur_ratio", ctrlBlur, "invoke", chain -> {
                    if (LockShadeController.isActive()) {
                        java.util.List<Object> a = chain.getArgs();
                        if (LockShadeController.isTopRightCcPullMode()) {
                            // Fallback when miBlurOpen=false: spoof keyguardShowing=true (arg[3])
                            // so ShadeWindowBlurControllerImpl blurs/fades viewsBelowCtrl like lockscreen.
                            if (a.size() >= 4) {
                                Object[] args = a.toArray();
                                args[3] = Boolean.TRUE;
                                return chain.proceed(args);
                            }
                            return chain.proceed();
                        }
                        if (!a.isEmpty() && a.get(0) instanceof Number) {
                            float orig = ((Number) a.get(0)).floatValue();
                            if (orig == 0f) return chain.proceed();
                            float prog = LockShadeController.nativeSwitchProgress();
                            if (prog <= 0f) return chain.proceed();
                            Object[] args = a.toArray();
                            args[0] = orig * (1f - prog);
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                count++;
            }

            // HyperOS blend blur pipeline: on real lockscreen (isKeyguardShowing=true),
            // start$4 suppresses bottom window blur (combined=0) while start$6 enables
            // controlCenterBlurProvider on ControlCenterContainer itself so clock, notifications,
            // cover, and wallpaper below CC all get native hardware blur + optical scale-down.
            Class<?> blendCombined = LockShadeReflection.miuiSysui(
                    cl, "shade.blur.ShadeBlendBlurControllerImpl$start$4");
            if (blendCombined != null) {
                Xp.hookAll("sysui.lockshade.blend_combined_blur", blendCombined, "invoke", chain -> {
                    if (LockShadeController.isActive()
                            && LockShadeController.isTopRightCcPullMode()
                            && chain.getArgs().size() >= 5) {
                        Object[] args = chain.getArgs().toArray();
                        args[3] = Boolean.TRUE;
                        return chain.proceed(args);
                    }
                    return chain.proceed();
                });
                count++;
            }
            Class<?> blendCtrl = LockShadeReflection.miuiSysui(
                    cl, "shade.blur.ShadeBlendBlurControllerImpl$start$6");
            if (blendCtrl != null) {
                Xp.hookAll("sysui.lockshade.blend_ctrl_blur", blendCtrl, "invoke", chain -> {
                    if (LockShadeController.isActive()
                            && LockShadeController.isTopRightCcPullMode()
                            && chain.getArgs().size() >= 3) {
                        Object[] args = chain.getArgs().toArray();
                        args[2] = Boolean.TRUE;
                        return chain.proceed(args);
                    }
                    return chain.proceed();
                });
                count++;
            }
            Class<?> blendCtrlPass = LockShadeReflection.miuiSysui(
                    cl, "shade.blur.ShadeBlendBlurControllerImpl$start$7");
            if (blendCtrlPass != null) {
                Xp.hookAll("sysui.lockshade.blend_ctrl_pass_blur", blendCtrlPass, "invoke", chain -> {
                    if (LockShadeController.isActive()
                            && LockShadeController.isTopRightCcPullMode()
                            && chain.getArgs().size() >= 2) {
                        Object[] args = chain.getArgs().toArray();
                        args[0] = Boolean.TRUE;
                        return chain.proceed(args);
                    }
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "ShadeSwitchController hooks failed: " + t);
        }

        try {
            Class<?> rowCls = LockShadeReflection.sysui(
                    cl, "statusbar.notification.row.ExpandableNotificationRow");
            if (rowCls != null) {
                Xp.hookAll("sysui.lockshade.row_long_click", rowCls, "doLongClickCallback$1", chain -> {
                    if (LockShadeController.isActive()
                            && LockShadeController.state() == LockShadeState.OPEN
                            && chain.getThisObject() instanceof View) {
                        View row = (View) chain.getThisObject();
                        View nssl = LockShadeController.currentNssl();
                        if (nssl != null && row.getParent() == nssl) {
                            // Suppress OEM long-click callback while LockShade is OPEN; LockShadeTouch
                            // runs its own long-press timer and enters Modal cleanly with mIsExpanded
                            // temporarily spoofed, avoiding duplicate Modal + Guts conflicts.
                            return null;
                        }
                    }
                    return chain.proceed();
                });
                count++;
            }
            Class<?> modalCtrl = LockShadeReflection.sysui(
                    cl, "statusbar.notification.modal.ModalControllerImpl");
            if (modalCtrl != null) {
                Xp.hookAll("sysui.lockshade.modal_try_enter", modalCtrl, "tryAnimEnterModal", chain -> {
                    Object ctrl = chain.getThisObject();
                    LockShadeController.noteModalController(ctrl);
                    Object res = chain.proceed();
                    if (LockShadeController.isActive() && ctrl != null) {
                        Object mv = LockShadeReflection.getObj(ctrl, "modalWindowView");
                        if (mv instanceof View) {
                            LockShadeLayout.noteModalWindowView((View) mv);
                        }
                    }
                    return res;
                });
                count++;
            }
            Class<?> modalWin = LockShadeReflection.sysui(
                    cl, "statusbar.notification.modal.ModalWindowView");
            if (modalWin != null) {
                Xp.hookAll("sysui.lockshade.modal_win_cfg", modalWin, "onConfigurationChanged", chain -> {
                    if (chain.getThisObject() instanceof View) {
                        LockShadeLayout.noteModalWindowView((View) chain.getThisObject());
                    }
                    Object res = chain.proceed();
                    if (LockShadeController.isActive()) {
                        Configuration cfg = chain.getArgs().size() > 0 && chain.getArgs().get(0) instanceof Configuration
                                ? (Configuration) chain.getArgs().get(0) : null;
                        LockShadeLayout.onConfigurationChanged(cfg);
                    }
                    return res;
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "Modal/LongClick hooks failed: " + t);
        }

        return count;
    }

    private static int hookNoSinkAndLayout(ClassLoader cl) {
        int count = 0;
        LockShadeNoSink.initReflection(cl);

        try {
            Class<?> notifVm = findFirstClass(cl,
                    "com.miui.systemui.notification.view.viewmodel.NotificationContainerViewModel",
                    "com.android.systemui.statusbar.notification.stack.ui.viewmodel.KeyguardNotificationContainerViewModel",
                    "com.miui.systemui.notification.view.KeyguardNotificationContainerViewModel",
                    "com.miui.systemui.notification.viewmodel.NotificationContainerViewModel");
            if (notifVm != null) {
                Xp.hookAllConstructors("sysui.lockshade.notif_vm_ctor", notifVm, chain -> {
                    Object res = chain.proceed();
                    LockShadeLayout.noteNotifViewModel(chain.getThisObject());
                    return res;
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NotifViewModel ctor hook failed: " + t);
        }

        try {
            Class<?> numTouch = LockShadeReflection.miuiSysui(
                    cl, "notification.view.NotificationNumStateAreaTouchHandler");
            if (numTouch != null) {
                Xp.hookAllConstructors("sysui.lockshade.num_state_touch_ctor", numTouch, chain -> {
                    Object res = chain.proceed();
                    LockShadeController.noteNumStateTouchHandler(chain.getThisObject());
                    return res;
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NotificationNumStateAreaTouchHandler ctor hook failed: " + t);
        }

        try {
            Class<?> faceMask = findFirstClass(cl,
                    "com.miui.keyguard.biometrics.faceunlock.MiuiFaceMaskInteractor");
            if (faceMask != null) {
                Xp.hookAllConstructors("sysui.lockshade.face_mask_ctor", faceMask, chain -> {
                    Object res = chain.proceed();
                    LockShadeController.noteFaceMaskInteractor(chain.getThisObject());
                    return res;
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "MiuiFaceMaskInteractor ctor hook failed: " + t);
        }

        try {
            Class<?> rootView = LockShadeReflection.sysui(cl, "shade.NotificationShadeWindowView");
            if (rootView != null) {
                Xp.hookAll("sysui.lockshade.root_cfg_changed", rootView, "onConfigurationChanged", chain -> {
                    Object res = chain.proceed();
                    if (LockShadeController.isActive() || LockShadeController.isPullOrArmed()) {
                        Configuration cfg = chain.getArgs().size() > 0 && chain.getArgs().get(0) instanceof Configuration
                                ? (Configuration) chain.getArgs().get(0) : null;
                        LockShadeController.onHostConfigurationChanged(cfg);
                    }
                    return res;
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NotificationShadeWindowView config hook failed: " + t);
        }

        try {
            Class<?> sList = LockShadeReflection.miuiSysui(
                    cl, "notification.view.strategy.KeyguardNotificationListStateStrategy");
            if (sList != null) {
                Xp.hookAll("sysui.lockshade.state_list", sList,
                        "calculateTargetYPosition", LockShadeHooks::handleNoSinkStrategyChain);
                count++;
            }
            Class<?> sStack = LockShadeReflection.miuiSysui(
                    cl, "notification.view.strategy.KeyguardNotificationStackStateStrategy");
            if (sStack != null) {
                Xp.hookAll("sysui.lockshade.state_stack", sStack,
                        "calculateTargetYPosition", LockShadeHooks::handleNoSinkStrategyChain);
                count++;
            }
            Class<?> sHandsUp = LockShadeReflection.miuiSysui(
                    cl, "notification.view.strategy.KeyguardNotificationStackHandsUpStrategy");
            if (sHandsUp != null) {
                Xp.hookAll("sysui.lockshade.state_hands_up", sHandsUp,
                        "calculateTargetYPosition", LockShadeHooks::handleNoSinkStrategyChain);
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "KeyguardNotification*StateStrategy hooks failed: " + t);
        }

        try {
            Class<?> ncRefactor = LockShadeReflection.miuiSysui(
                    cl, "notification.view.NotificationContainerRefactorImpl");
            if (ncRefactor != null) {
                Xp.hookAll("sysui.lockshade.nc_refactor_top_anim", ncRefactor,
                        "updateStackNotifTopWithAnimation", chain -> {
                            if (LockShadeController.isSuppressingStackEntryAnim()) {
                                Object self = chain.getThisObject();
                                java.util.List<Object> a = chain.getArgs();
                                if (self != null && !a.isEmpty() && a.get(0) instanceof Float) {
                                    float targetTop = (Float) a.get(0);
                                    View nsslView = LockShadeController.currentNssl();
                                    Object topPadObj = nsslView != null
                                            ? LockShadeReflection.callOrNull(nsslView, "getTopPadding") : null;
                                    int topPad = topPadObj instanceof Number ? ((Number) topPadObj).intValue() : 0;
                                    LockShadeReflection.callOrNull(
                                            self, "updateStackNotificationScrollY", targetTop, topPad);
                                }
                                return null;
                            }
                            return chain.proceed();
                        });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NotificationContainerRefactorImpl hook failed: " + t);
        }

        try {
            Class<?> normalVisAnim = LockShadeReflection.miuiSysui(
                    cl, "notification.view.animator.NormalNotificationsVisibleAnimatorImpl");
            if (normalVisAnim != null) {
                Xp.hookAll("sysui.lockshade.normal_vis_alpha", normalVisAnim, "updateAlpha", chain -> {
                    if (LockShadeController.isSuppressingStackEntryAnim()) {
                        java.util.List<Object> a = chain.getArgs();
                        if (a.size() >= 2 && Boolean.TRUE.equals(a.get(1))) {
                            Object[] args = a.toArray();
                            args[1] = Boolean.FALSE;
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                });
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "NormalNotificationsVisibleAnimatorImpl hook failed: " + t);
        }

        try {
            Class<?> miuiOverScroller = LockShadeReflection.miuiSysui(
                    cl, "notification.widget.OverScroller");
            if (miuiOverScroller != null && hasMethod(miuiOverScroller, "startFolmeScroll")) {
                Xp.hookAll("sysui.lockshade.miui_overscroller_folme", miuiOverScroller,
                        "startFolmeScroll", LockShadeHooks::handleOverScrollerFolmeChain);
                count++;
            }
        } catch (Throwable t) {
            Xp.w(TAG + "OverScroller.startFolmeScroll hook failed: " + t);
        }

        return count;
    }

    private static boolean hasMethod(Class<?> cls, String name) {
        if (cls == null || name == null) return false;
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (name.equals(m.getName())) return true;
            }
        }
        return false;
    }

    private static String findMethodNameByPrefix(Class<?> cls, String prefix) {
        if (cls == null || prefix == null) return null;
        String fallback = null;
        for (Method m : cls.getDeclaredMethods()) {
            String n = m.getName();
            if (prefix.equals(n)) return n;
            if (n.startsWith(prefix) && fallback == null) fallback = n;
        }
        return fallback;
    }

    private static Class<?> findFirstClass(ClassLoader cl, String... names) {
        if (cl == null) return null;
        for (String name : names) {
            try {
                return Class.forName(name, false, cl);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** Pure target scroll Y calculation for suppressed {@code OverScroller.startFolmeScroll}. */
    public static int resolveFolmeScrollTargetY(int startY, int dy) {
        return startY + dy;
    }

    private static Object handleOverScrollerFolmeChain(XposedInterface.Chain chain) throws Throwable {
        if (LockShadeController.isSuppressingStackEntryAnim()) {
            Object self = chain.getThisObject();
            if (self != null) {
                LockShadeReflection.callOrNull(self, "abortAnimation");
            }
            java.util.List<Object> a = chain.getArgs();
            if (a.size() >= 4 && a.get(1) instanceof Number && a.get(3) instanceof Number) {
                View nssl = LockShadeController.currentNssl();
                if (nssl != null) {
                    int targetY = resolveFolmeScrollTargetY(
                            ((Number) a.get(1)).intValue(),
                            ((Number) a.get(3)).intValue());
                    LockShadeReflection.callOrNull(nssl, "setOwnScrollY", targetY);
                }
            }
            return null;
        }
        return chain.proceed();
    }

    private static Object handleNoSinkStrategyChain(XposedInterface.Chain chain) throws Throwable {
        if (LockShadeNoSink.isActive()) {
            java.util.List<Object> a = chain.getArgs();
            Object first = !a.isEmpty() ? a.get(0) : null;
            Object second = a.size() >= 2 ? a.get(1) : null;
            Float target = LockShadeNoSink.resolveStrategyTargetY(first, second);
            if (target != null) return target;
        }
        return chain.proceed();
    }

    private static final ThreadLocal<Boolean> sSyncingLayoutIndices = new ThreadLocal<>();
    private static java.lang.reflect.Field sAlgoHostField;
    private static java.lang.reflect.Field sAlgoTempStateField;
    private static java.lang.reflect.Field sAlgoVisibleChildrenField;
    private static java.lang.reflect.Field sRowInjectorField;
    private static java.lang.reflect.Field sInjLayoutIndexField;
    private static java.lang.reflect.Field sInjViewModelField;
    private static java.lang.reflect.Field sVmLayoutIndexField;
    private static java.lang.reflect.Method sFlowGetValueMethod;
    private static java.lang.reflect.Method sFlowSetValueMethod;
    private static java.lang.reflect.Method sInjScheduleUpdateMethod;
    private static java.lang.reflect.Field sRowRemovedField;
    private static Class<?> sExpandableRowClass;
    private static int sLastSyncedChildCount = -1;
    private static long sLastSyncedChildrenHash = 0L;
    private static long sLastSyncedSessionGen = -1L;
    private static volatile boolean sForceFlowSyncOnce;

    static void invalidateLayoutIndexSyncCache() {
        sLastSyncedChildCount = -1;
        sLastSyncedChildrenHash = 0L;
        sLastSyncedSessionGen = -1L;
    }

    /** Schedules a single StateFlow layoutIndex check on the next StackScrollAlgorithm pass. */
    static void requestFlowIndexSyncOnce() {
        sForceFlowSyncOnce = true;
        invalidateLayoutIndexSyncCache();
    }

    /**
     * Pure policy check: force-reading each row's StateFlow layoutIndex is needed only on
     * switch-start/session boundary ({@code forceOnce}) or post-switch settling, not on every
     * 120Hz horizontal drag frame while the visible row list is unchanged.
     */
    public static boolean shouldForceLayoutIndexFlowCheck(
            boolean forceOnce, boolean postSwitchSyncing) {
        return forceOnce || postSwitchSyncing;
    }

    private static View firstViewArg(java.util.List<Object> args) {
        if (args == null || args.isEmpty()) return null;
        Object a0 = args.get(0);
        if (a0 instanceof View) return (View) a0;
        for (int i = 1; i < args.size(); i++) {
            Object a = args.get(i);
            if (a instanceof View) return (View) a;
        }
        return null;
    }

    private static boolean isExpandableRowClassCached(Class<?> cls) {
        if (cls == null) return false;
        if (sExpandableRowClass != null) {
            return sExpandableRowClass.isAssignableFrom(cls);
        }
        if (cls.getName().contains("ExpandableNotificationRow")) {
            sExpandableRowClass = cls;
            return true;
        }
        return false;
    }

    private static boolean isRowRemovedCached(Object row) {
        if (row == null) return false;
        try {
            if (sRowRemovedField == null || !sRowRemovedField.getDeclaringClass().isInstance(row)) {
                sRowRemovedField = LockShadeReflection.findField(row.getClass(), "mRemoved");
            }
            if (sRowRemovedField != null) {
                return sRowRemovedField.getBoolean(row);
            }
        } catch (Throwable ignored) {
        }
        return LockShadeReflection.getBoolOr(row, "mRemoved", false);
    }

    private static Object readAlgoHostView(Object ssa) {
        if (ssa == null) return null;
        try {
            if (sAlgoHostField == null) {
                sAlgoHostField = LockShadeReflection.findField(ssa.getClass(), "mHostView");
            }
            if (sAlgoHostField != null) return sAlgoHostField.get(ssa);
        } catch (Throwable ignored) {
        }
        return LockShadeReflection.getObj(ssa, "mHostView");
    }

    private static Object readAlgoTempState(Object ssa) {
        if (ssa == null) return null;
        try {
            if (sAlgoTempStateField == null) {
                sAlgoTempStateField = LockShadeReflection.findField(ssa.getClass(), "mTempAlgorithmState");
            }
            if (sAlgoTempStateField != null) return sAlgoTempStateField.get(ssa);
        } catch (Throwable ignored) {
        }
        return LockShadeReflection.getObj(ssa, "mTempAlgorithmState");
    }

    private static void syncLayoutIndices(Object algorithmState) {
        if (algorithmState == null || Boolean.TRUE.equals(sSyncingLayoutIndices.get())) return;
        Object rawList = null;
        try {
            if (sAlgoVisibleChildrenField == null) {
                sAlgoVisibleChildrenField = LockShadeReflection.findField(algorithmState.getClass(), "visibleChildren");
            }
            rawList = sAlgoVisibleChildrenField != null
                    ? sAlgoVisibleChildrenField.get(algorithmState)
                    : LockShadeReflection.getObj(algorithmState, "visibleChildren");
        } catch (Throwable ignored) {
            rawList = LockShadeReflection.getObj(algorithmState, "visibleChildren");
        }
        if (!(rawList instanceof java.util.List<?>)) return;
        java.util.List<?> children = (java.util.List<?>) rawList;
        boolean needFlowCheck = shouldForceLayoutIndexFlowCheck(
                sForceFlowSyncOnce, LockShadeController.isPostSwitchSyncing());
        int size = children.size();
        long hash = size * 31L;
        for (int i = 0; i < size; i++) {
            hash = hash * 31L + System.identityHashCode(children.get(i));
        }
        long sessionGen = LockShadeController.sessionGen();
        if (!needFlowCheck
                && sLastSyncedSessionGen == sessionGen
                && sLastSyncedChildCount == size
                && sLastSyncedChildrenHash == hash) {
            return;
        }
        sForceFlowSyncOnce = false;
        sLastSyncedSessionGen = sessionGen;
        sLastSyncedChildCount = size;
        sLastSyncedChildrenHash = hash;
        sSyncingLayoutIndices.set(Boolean.TRUE);
        try {
            for (int i = 0; i < size; i++) {
                Object row = children.get(i);
                if (row == null) continue;
                Object inj = readCachedField(row, sRowInjectorField, "mInjector");
                if (inj == null) {
                    if (sRowInjectorField == null) {
                        sRowInjectorField = LockShadeReflection.findField(row.getClass(), "mInjector");
                        if (sRowInjectorField != null) inj = readCachedField(row, sRowInjectorField, "mInjector");
                    }
                    if (inj == null) continue;
                }
                boolean changed = false;
                if (sInjLayoutIndexField == null) {
                    sInjLayoutIndexField = LockShadeReflection.findField(inj.getClass(), "layoutIndex");
                }
                if (sInjLayoutIndexField != null && sInjLayoutIndexField.getDeclaringClass().isInstance(inj)) {
                    int cur = sInjLayoutIndexField.getInt(inj);
                    if (cur != i) {
                        sInjLayoutIndexField.setInt(inj, i);
                        changed = true;
                    }
                } else {
                    Integer curIdx = LockShadeReflection.getInt(inj, "layoutIndex");
                    if (curIdx == null || curIdx.intValue() != i) {
                        LockShadeReflection.setInt(inj, "layoutIndex", i);
                        changed = true;
                    }
                }
                if (changed || needFlowCheck) {
                    if (sInjViewModelField == null) {
                        sInjViewModelField = LockShadeReflection.findField(inj.getClass(), "viewModel");
                    }
                    Object vm = readCachedField(inj, sInjViewModelField, "viewModel");
                    if (vm != null) {
                        if (sVmLayoutIndexField == null) {
                            sVmLayoutIndexField = LockShadeReflection.findField(vm.getClass(), "_layoutIndex");
                        }
                        Object flow = readCachedField(vm, sVmLayoutIndexField, "_layoutIndex");
                        if (flow != null) {
                            if (sFlowGetValueMethod == null) {
                                sFlowGetValueMethod = LockShadeReflection.findZeroArgMethod(flow.getClass(), "getValue");
                                sFlowSetValueMethod = LockShadeReflection.findMethod(flow.getClass(), "setValue", Object.class);
                            }
                            Object flowVal = sFlowGetValueMethod != null && sFlowGetValueMethod.getDeclaringClass().isInstance(flow)
                                    ? sFlowGetValueMethod.invoke(flow)
                                    : LockShadeReflection.callOrNull(flow, "getValue");
                            if (!(flowVal instanceof Integer) || ((Integer) flowVal).intValue() != i) {
                                if (sFlowSetValueMethod != null && sFlowSetValueMethod.getDeclaringClass().isInstance(flow)) {
                                    sFlowSetValueMethod.invoke(flow, Integer.valueOf(i));
                                } else {
                                    LockShadeReflection.callOrNull(flow, "setValue", i);
                                }
                                changed = true;
                            }
                        }
                    }
                }
                if (changed) {
                    if (sInjScheduleUpdateMethod == null) {
                        sInjScheduleUpdateMethod = LockShadeReflection.findZeroArgMethod(inj.getClass(), "scheduleUpdateProperties");
                    }
                    if (sInjScheduleUpdateMethod != null && sInjScheduleUpdateMethod.getDeclaringClass().isInstance(inj)) {
                        sInjScheduleUpdateMethod.invoke(inj);
                    } else {
                        LockShadeReflection.callOrNull(inj, "scheduleUpdateProperties");
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            sSyncingLayoutIndices.set(Boolean.FALSE);
        }
    }

    private static Object readCachedField(Object target, java.lang.reflect.Field field, String fallbackName) {
        if (target == null) return null;
        if (field != null && field.getDeclaringClass().isInstance(target)) {
            try {
                return field.get(target);
            } catch (Throwable ignored) {
            }
        }
        return LockShadeReflection.getObj(target, fallbackName);
    }

    private static void deoptimizeAll(Class<?> cls, String... names) {
        if (cls == null) return;
        for (java.lang.reflect.Method m : cls.getDeclaredMethods()) {
            if (names.length == 0) {
                Xp.deoptimize(m);
            } else {
                String mn = m.getName();
                for (String n : names) {
                    if (n.equals(mn)) {
                        Xp.deoptimize(m);
                        break;
                    }
                }
            }
        }
    }

    private static Object handleBlurProviderCall(
            io.github.libxposed.api.XposedInterface.Chain chain, String methodName) throws Throwable {
        if (LockShadeMaterial.isApplyingOwnMaterial()) {
            return chain.proceed();
        }
        Object bp = chain.getThisObject();
        boolean isNc = LockShadeMaterial.isBlurProviderForNotificationContainer(bp);
        if (!isNc) {
            if (LockShadeMaterial.needsBlurProviderRadiiSample(false, methodName)) {
                LockShadeMaterial.recordBlurProviderRadii(bp, false, methodName);
            }
            return chain.proceed();
        }
        View bpView = LockShadeMaterial.getBlurProviderView(bp);
        LockShadeMaterial.recordBlurProviderRadii(bp, true, methodName);
        if (LockShadeController.isActive()) {
            Object arg0 = chain.getArgs().isEmpty() ? null : chain.getArgs().get(0);
            if (LockShadeMaterial.shouldBlockBlurProviderZeroing(true, true, methodName, arg0)) {
                if (bpView != null) {
                    // OEM mutation was blocked, so skip the 3-reflection live verification while TTL is warm.
                    LockShadeMaterial.applyNotificationContainerBlur(bpView, false, false);
                }
                return null;
            }
            Object res = chain.proceed();
            if (bpView != null) {
                LockShadeMaterial.applyNotificationContainerBlur(bpView, false, true);
            }
            return res;
        }
        return chain.proceed();
    }

    private static float firstFloatArg(XposedInterface.Chain chain) {
        if (chain.getArgs().isEmpty()) return 0f;
        Object a = chain.getArgs().get(0);
        return a instanceof Number ? ((Number) a).floatValue() : 0f;
    }
}

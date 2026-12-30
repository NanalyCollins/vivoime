package io.github.mangi.vivoime;

import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * vivo 输入法 Pro（com.vivo.ai.ime.nex）增强模块。
 * v0.2：按键液态玻璃叠加（SoftKeyView.onDraw 后绘制毛玻璃 + 高光 + 按压态）、
 *       键盘背景可选磨砂化、远程偏好实时生效。
 */
public class ModuleEntry extends XposedModule {
    static final String TAG = "VivoIme";
    static final String TARGET = "com.vivo.ai.ime.nex";

    private SharedPreferences prefs;
    private SharedPreferences.OnSharedPreferenceChangeListener prefListener;
    private ClassLoader hostLoader;
    private volatile boolean installed;
    private volatile InputMethodService ime;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam p) {
        Log.i(TAG, "onModuleLoaded process=" + p.getProcessName());
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam p) {
        if (!TARGET.equals(p.getPackageName()) || installed) return;
        installed = true;
        hostLoader = p.getClassLoader();
        try {
            prefs = getRemotePreferences("vivoime");
        } catch (Throwable t) {
            Log.w(TAG, "remote prefs unavailable: " + t);
        }
        GlassRenderer.load(prefs);
        if (prefs != null) {
            prefListener = (sp, key) -> {
                GlassRenderer.load(prefs);
                applyWindowBlur();
                GlassRenderer.requestAreaApply();
                log("pref changed: " + key);
            };
            try {
                prefs.registerOnSharedPreferenceChangeListener(prefListener);
            } catch (Throwable t) {
                Log.w(TAG, "pref listener: " + t);
            }
        }
        log("package ready bld=v791");

        try {
            Method m = InputMethodService.class.getDeclaredMethod(
                    "onStartInputView", EditorInfo.class, boolean.class);
            hook(m).setId("ime_start_input_view").intercept(chain -> {
                Object self = chain.getThisObject();
                if (self instanceof InputMethodService) ime = (InputMethodService) self;
                Object r = chain.proceed();
                GlassRenderer.load(prefs);
                applyWindowBlur();
                GlassRenderer.requestAreaApply();
                try {
                    forceLists();
                    InputMethodService s2 = ime;
                    String pk = s2 != null && s2.getCurrentInputEditorInfo() != null
                            ? s2.getCurrentInputEditorInfo().packageName : null;
                    logLists(pk);
                } catch (Throwable ignored) {}
                GlassRenderer.resetPanelMaterial();
                scheduleDump(ime, "onStartInputView");
                return r;
            });
            log("hooked InputMethodService#onStartInputView");
        } catch (Throwable t) {
            log("hook onStartInputView failed: " + t);
        }

        installGlass();
    }

    /** 液态玻璃：宿主 SoftKeyboardView.onDraw 自绘全部按键，结束后遍历按键矩形叠玻璃层。 */
    private void installGlass() {
        try {
            GlassRenderer.install(hostLoader);
        } catch (Throwable tt) {
            log("GlassRenderer.install failed: " + tt);
        }
        try {
            Class<?> kb = hostLoader.loadClass("com.vivo.ai.ime.ui.panel.view.softkeyboard.SoftKeyboardView");
            Method onDraw = kb.getDeclaredMethod("onDraw", Canvas.class);
            onDraw.setAccessible(true);
            hook(onDraw).setId("softkeyboard_draw").intercept(chain -> {
                Object r = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof View) GlassRenderer.onKeyboardDraw((View) self, (Canvas) chain.getArg(0));
                return r;
            });
            log("hooked SoftKeyboardView#onDraw");
            try {
                Method onLayout = kb.getDeclaredMethod("onLayout", boolean.class, int.class, int.class, int.class, int.class);
                onLayout.setAccessible(true);
                hook(onLayout).setId("softkeyboard_layout").intercept(chain -> {
                    Object r = chain.proceed();
                    applyWindowBlur();
                    return r;
                });
                log("hooked SoftKeyboardView#onLayout (blur fit)");
            } catch (Throwable t) {
                log("onLayout hook failed: " + t);
            }

            // vivo 液态玻璃白名单：3.9.5 起是 m2.a#K()（日志 tag LiquidGlassHelper.isInWhitelist），旧版是 k9.d#s()。
            // 强制返回 true 让任意 app（Eta 等）也走原生液态玻璃键盘。
            try {
                Class<?> lg;
                Method s;
                String which;
                try {
                    lg = hostLoader.loadClass("m2.a");
                    s = lg.getDeclaredMethod("K");
                    which = "m2.a#K";
                } catch (Throwable tn) {
                    lg = hostLoader.loadClass("k9.d");
                    s = lg.getDeclaredMethod("s");
                    which = "k9.d#s";
                }
                s.setAccessible(true);
                hook(s).setId("liquid_glass_whitelist").intercept(chain -> {
                    Object r = chain.proceed();
                    if (Boolean.TRUE.equals(r)) return Boolean.TRUE;
                    boolean force = true;
                    try { force = prefs == null || prefs.getBoolean("force_liquid_glass", true); } catch (Throwable ignored) {}
                    if (force) {
                        log("liquidglass whitelist forced (orig=false)");
                        return Boolean.TRUE;
                    }
                    return r;
                });
                log("hooked " + which + " (LiquidGlassHelper whitelist)");
            } catch (Throwable t) {
                log("liquidglass whitelist hook failed: " + t);
            }

            // 按键背景：3.9.5 起是 hl.o#k（基类）+ hl.c#k（覆盖实现，模糊主题走自己的 l(Canvas)）。
            // 旧版是 cl.o#k。
            if (GlassRenderer.newNames) {
                hookKeyBg("hl.o", false);
                hookKeyBg("hl.c", true);
            } else {
                hookKeyBg("cl.o", false);
            }

            // 统一接管 vivo 系统玻璃材质：任何 applyMaterialPreset 调用都换成我们的 blurRange/opacity（覆盖所有用到系统玻璃材质的地方）
            try {
                Class<?> kgm = hostLoader.loadClass("com.vivo.ai.ime.skin.glass.KeyboardGlassManager");
                Class<?> pCls = hostLoader.loadClass("com.vivo.ai.ime.skin.glass.GlassMaterialPreset");
                Method amp = kgm.getDeclaredMethod("applyMaterialPreset", View.class, pCls,
                        float.class, float.class, float.class, float.class, boolean.class);
                amp.setAccessible(true);
                hook(amp).setId("glass_preset_override").intercept(chain -> {
                    Object[] args = new Object[7];
                    for (int i = 0; i < 7; i++) args[i] = chain.getArg(i);
                    try {
                        if (args[0] instanceof View && !GlassRenderer.isOurApply()) GlassRenderer.noteVivoApply((View) args[0]);
                        if (args[0] instanceof View && args[1] != null) {
                            Object np = GlassRenderer.overridePreset(args[1], (View) args[0]);
                            if (np != null && np != args[1]) args[1] = np;
                        }
                    } catch (Throwable ignored) {}
                    return chain.proceed(args);
                });
                log("hooked KeyboardGlassManager#applyMaterialPreset (preset override)");
            } catch (Throwable t) {
                log("glass preset override hook failed: " + t);
            }

            // 微信专属跳过：pc.c#d() 返回 true 时 la/s 与 xi/g 直接 return，不给主键盘面板挂材质 → 恒 false
            try {
                Class<?> pcC = hostLoader.loadClass("pc.c");
                Method dM = pcC.getDeclaredMethod("d");
                dM.setAccessible(true);
                hook(dM).setId("no_wechat_skip").intercept(chain -> {
                    logThrottled("pc.c#d called (wechat check) -> forced false");
                    if (!forceAllMaterial()) return chain.proceed();
                    return Boolean.FALSE;
                });
                log("hooked pc.c#d (wechat no-skip)");
            } catch (Throwable t) {
                log("pc.c#d hook failed: " + t);
            }

            // 全场景挂材质：3.9.5 起是 id.a#m(int)/s(int) 与 al.a#b(int)；旧版是 kd.a#m/#s、h2.a#d。
            try {
                Class<?> cfgCls = hostLoader.loadClass("id.a");
                Method mM = cfgCls.getDeclaredMethod("m", int.class);
                mM.setAccessible(true);
                hook(mM).setId("force_material_m").intercept(chain -> {
                    if (!forceAllMaterial()) return chain.proceed();
                    return Boolean.TRUE;
                });
                Method sM = cfgCls.getDeclaredMethod("s", int.class);
                sM.setAccessible(true);
                hook(sM).setId("force_material_s").intercept(chain -> {
                    if (!forceAllMaterial()) return chain.proceed();
                    return Boolean.TRUE;
                });
                log("hooked id.a#m/#s (force material)");
                Class<?> pa = hostLoader.loadClass("al.a");
                Method bM = pa.getDeclaredMethod("b", int.class);
                bM.setAccessible(true);
                hook(bM).setId("force_material_d").intercept(chain -> {
                    if (!forceAllMaterial()) return chain.proceed();
                    return Boolean.TRUE;
                });
                log("hooked al.a#b (force presentType supported)");
            } catch (Throwable t) {
                log("new force material hooks failed: " + t);
                try {
                    Class<?> kdA = hostLoader.loadClass("kd.a");
                    Method mM = kdA.getDeclaredMethod("m", int.class);
                    mM.setAccessible(true);
                    hook(mM).setId("force_material_m").intercept(chain -> {
                        if (!forceAllMaterial()) return chain.proceed();
                        return Boolean.TRUE;
                    });
                    Method sM = kdA.getDeclaredMethod("s", int.class);
                    sM.setAccessible(true);
                    hook(sM).setId("force_material_s").intercept(chain -> {
                        if (!forceAllMaterial()) return chain.proceed();
                        return Boolean.TRUE;
                    });
                    log("hooked kd.a#m/#s (force material, old)");
                } catch (Throwable t2) {
                    log("old force material hook failed: " + t2);
                }
                try {
                    Class<?> h2a = hostLoader.loadClass("h2.a");
                    Method dM = h2a.getDeclaredMethod("d", int.class);
                    dM.setAccessible(true);
                    hook(dM).setId("force_material_d").intercept(chain -> {
                        if (!forceAllMaterial()) return chain.proceed();
                        return Boolean.TRUE;
                    });
                    log("hooked h2.a#d (force presentType supported, old)");
                } catch (Throwable t2) {
                    log("old h2.a#d hook failed: " + t2);
                }
            }
            try {
                Class<?> skinCls = hostLoader.loadClass("com.vivo.ai.ime.skin.skincore.engine.manager.SkinCoreEngine");
                Method bt = skinCls.getDeclaredMethod("isBlurTheme");
                bt.setAccessible(true);
                hook(bt).setId("force_blur_theme").intercept(chain -> {
                    if (!forceAllMaterial()) return chain.proceed();
                    return Boolean.TRUE;
                });
                log("hooked SkinCoreEngine#isBlurTheme");
            } catch (Throwable t) {
                log("isBlurTheme hook failed: " + t);
            }

            // 诊断：PluginAgent.aop 分发（w() 里挂材质是通过 aop(eventId="10298") 走插件分发的）
            if (debugLog()) try {
                Class<?> pa = hostLoader.loadClass("com.vivo.ai.ime.vcodeless.PluginAgent");
                Method aop = pa.getDeclaredMethod("aop", String.class, String.class, String.class,
                        Object.class, Object[].class);
                aop.setAccessible(true);
                final java.lang.reflect.Field gOpenF = pa.getDeclaredField("gOpen");
                gOpenF.setAccessible(true);
                hook(aop).setId("diag_aop").intercept(chain -> {
                    Object ev = chain.getArg(1);
                    boolean go = false;
                    try { go = gOpenF.getBoolean(null); } catch (Throwable ignored) {}
                    logThrottled("aop event=" + ev + " gOpen=" + go);
                    return chain.proceed();
                });
                log("hooked PluginAgent#aop (diag)");
            } catch (Throwable t) { log("diag aop hook failed: " + t); }

            // 诊断：ImeBgRenderer（x9.n）的刷新入口 w(boolean)/x(kd.a)
            try {
                Class<?> xn = hostLoader.loadClass("x9.n");
                Method wM = xn.getDeclaredMethod("w", boolean.class);
                wM.setAccessible(true);
                hook(wM).setId("diag_imebg_w").intercept(chain -> {
                    Object c = null;
                    try {
                        c = hostLoader.loadClass("nd.c").getMethod("a").invoke(null);
                        Object cfg = c.getClass().getMethod("getConfig").invoke(c);
                        int pt = ((Integer) hostLoader.loadClass("gc.n").getMethod("f").invoke(null)
                                .getClass().getMethod("getCurrentPresentType").invoke(hostLoader.loadClass("gc.n").getMethod("f").invoke(null))).intValue();
                        boolean m = ((Boolean) cfg.getClass().getMethod("m", int.class).invoke(cfg, pt)).booleanValue();
                        boolean s = ((Boolean) cfg.getClass().getMethod("s", int.class).invoke(cfg, pt)).booleanValue();
                        logThrottled("x9.n#w z2=" + chain.getArg(0) + " presentType=" + pt + " m=" + m + " s=" + s);
                    } catch (Throwable ig) {
                        logThrottled("x9.n#w z2=" + chain.getArg(0) + " (cfg? " + ig + ")");
                    }
                    Object r0 = chain.proceed();
                    // vivo 的 aop "10298" 分发常常不产出材质（插件未处理）→ 在刷新后直接补一次
                    try {
                        if (Boolean.TRUE.equals(chain.getArg(0))) {
                            InputMethodService svc = ime;
                            if (svc != null && svc.getWindow() != null && svc.getWindow().getWindow() != null) {
                                GlassRenderer.ensurePanelMaterial(svc.getWindow().getWindow().getDecorView());
                            }
                        }
                    } catch (Throwable ignored) {}
                    return r0;
                });
                log("hooked x9.n#w (diag)");
            } catch (Throwable t) { log("diag x9.n#w hook failed: " + t); }
            try {
                Class<?> xn = hostLoader.loadClass("x9.n");
                Method xM = xn.getDeclaredMethod("x", hostLoader.loadClass("kd.a"));
                xM.setAccessible(true);
                hook(xM).setId("diag_imebg_x").intercept(chain -> {
                    logThrottled("x9.n#x called (config changed)");
                    return chain.proceed();
                });
                log("hooked x9.n#x (diag)");
            } catch (Throwable t) { log("diag x9.n#x hook failed: " + t); }

            // 诊断：谁在调 applyGlassMaterialToPanel / la.s#i / xi.g#h
            if (debugLog()) try {
                Class<?> smi = hostLoader.loadClass("com.vivo.ai.ime.skin.SkinModuleImpl");
                Method am = smi.getDeclaredMethod("applyGlassMaterialToPanel", View.class, float[].class, boolean.class);
                am.setAccessible(true);
                hook(am).setId("diag_apply").intercept(chain -> {
                    Object v = chain.getArg(0);
                    if (v instanceof View) {
                        View vv = (View) v;
                        String idn = "";
                        try { int id = vv.getId(); if (id != -1) idn = String.valueOf(vv.getResources().getResourceEntryName(id)); } catch (Throwable ignored) {}
                        logThrottled("applyGlassMaterialToPanel -> " + vv.getClass().getSimpleName() + " id=" + idn + " " + vv.getWidth() + "x" + vv.getHeight());
                    }
                    return chain.proceed();
                });
                log("hooked SkinModuleImpl#applyGlassMaterialToPanel (diag)");
            } catch (Throwable t) { log("diag apply hook failed: " + t); }
            if (debugLog()) try {
                Class<?> laS = hostLoader.loadClass("la.s");
                Method iM = laS.getDeclaredMethod("i");
                iM.setAccessible(true);
                hook(iM).setId("diag_la_s_i").intercept(chain -> {
                    logThrottled("la.s#i called (main keyboard panel material path)");
                    return chain.proceed();
                });
                log("hooked la.s#i (diag)");
            } catch (Throwable t) { log("diag la.s#i hook failed: " + t); }
            if (debugLog()) try {
                Class<?> xig = hostLoader.loadClass("xi.g");
                Method hM = xig.getDeclaredMethod("h", boolean.class);
                hM.setAccessible(true);
                hook(hM).setId("diag_xi_g_h").intercept(chain -> {
                    logThrottled("xi.g#h called (drag bar material path) z2=" + chain.getArg(0));
                    return chain.proceed();
                });
                log("hooked xi.g#h (diag)");
            } catch (Throwable t) { log("diag xi.g#h hook failed: " + t); }

            // 键盘背景可选磨砂化：只对 SoftKeyboardView 生效
            Method setBg = View.class.getDeclaredMethod("setBackground", Drawable.class);
            hook(setBg).setId("ime_bg_blur").intercept(chain -> {
                Object self = chain.getThisObject();
                if (self instanceof View && GlassRenderer.enabled && GlassRenderer.nativeOk
                        && GlassRenderer.isImeContainer((View) self)) {
                    return chain.proceed(new Object[]{new android.graphics.drawable.ColorDrawable(0)});
                }
                if (self instanceof View && ((View) self).getClass().getName().endsWith("SoftKeyboardView")) {
                    if (GlassRenderer.enabled) {
                        // 去掉原本键盘背景（透明），让窗口模糊/下层透出
                        return chain.proceed(new Object[]{new android.graphics.drawable.ColorDrawable(0)});
                    }
                    Object arg = chain.getArg(0);
                    if (arg instanceof Drawable) {
                        Drawable out = GlassRenderer.makeBgTranslucent((Drawable) arg);
                        if (out != arg) return chain.proceed(new Object[]{out});
                    }
                }
                return chain.proceed();
            });
            GlassRenderer.nativeListener = this::applyWindowBlur;

            // 轮询工具箱/候选全屏面板是否展开（不依赖 SoftKeyboardView 重绘），展开时隐藏每键材质层
            try {
                uiHandler.post(overlayPoll);
                log("overlay poll started");
            } catch (Throwable t3) { log("overlay poll start failed: " + t3); }

            // 玻璃材质帧率：vivo GlassFpsController 默认 INITIAL_FPS=45，500ms 后降到 IDLE_FPS=10 → 改成 60..120 并取消降级
            try {
                Class<?> fpsCls = hostLoader.loadClass("com.vivo.ai.ime.skin.glass.GlassFpsController");
                Method sfd = fpsCls.getDeclaredMethod("scheduleFpsDowngrade", View.class, int.class);
                sfd.setAccessible(true);
                final Method cancel = fpsCls.getMethod("cancelFpsDowngrade", View.class);
                hook(sfd).setId("glass_fps").intercept(chain -> {
                    Object[] args = new Object[]{chain.getArg(0), GlassRenderer.glassFps};
                    Object r = chain.proceed(args);
                    try { cancel.invoke(chain.getThisObject(), chain.getArg(0)); } catch (Throwable ignored) {}
                    log("glass fps set " + GlassRenderer.glassFps + " (downgrade cancelled)");
                    return r;
                });
                log("hooked GlassFpsController#scheduleFpsDowngrade");
            } catch (Throwable t2) {
                log("glass fps hook failed: " + t2);
            }
            log("hook ready (bg blur live)");
        } catch (Throwable t) {
            log("installGlass failed: " + t);
            Log.w(TAG, "installGlass", t);
        }
    }

    private static final ThreadLocal<Boolean> inHlC = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private boolean hookKeyBg(String clsName, boolean subclassOverride) {
        try {
            Class<?> cls = hostLoader.loadClass(clsName);
            Method kM = cls.getDeclaredMethod("k", Drawable.class, Canvas.class);
            kM.setAccessible(true);
            hook(kM).setId("key_bg_glass_" + clsName.replace('.', '_')).intercept(chain -> {
                if (subclassOverride) inHlC.set(Boolean.TRUE);
                try {
                    if (!subclassOverride && Boolean.TRUE.equals(inHlC.get())) return chain.proceed();
                    Object self = chain.getThisObject();
                    Object cv = chain.getArg(1);
                    if (self != null && cv instanceof Canvas && GlassRenderer.takeOverKeyBg()) {
                        // 去掉原本按键底图：直接用玻璃层替代（在按键文字之前）
                        GlassRenderer.onKeyBgDraw(self, (Canvas) cv);
                        return null;
                    }
                    Object r = chain.proceed();
                    if (self != null && cv instanceof Canvas) GlassRenderer.onKeyBgDraw(self, (Canvas) cv);
                    return r;
                } finally {
                    if (subclassOverride) inHlC.set(Boolean.FALSE);
                }
            });
            log("hooked " + clsName + "#k (key background glass)");
            return true;
        } catch (Throwable t) {
            log("key bg hook " + clsName + " failed: " + t);
            return false;
        }
    }

    /** 键盘区域背景模糊：把 IME 全屏窗口裁到键盘高度（Gravity.BOTTOM）后加 FLAG_BLUR_BEHIND，模糊只落在键盘区域。 */
    private volatile int lastFitH = -1;

    private static void setBlurRadius(android.view.Window w, int r) {
        try { w.getClass().getMethod("setBackgroundBlurRadius", int.class).invoke(w, r); } catch (Throwable ignored) {}
    }

    private void applyWindowBlur() {
        InputMethodService s = ime;
        if (s == null) return;
        try {
            android.app.Dialog d = s.getWindow();
            if (d == null || d.getWindow() == null) return;
            android.view.Window w = d.getWindow();
            // 原生材质已生效时不再叠加窗口级模糊（否则材质 + 窗口模糊 = 两层玻璃）
            boolean on = GlassRenderer.bgBlur && GlassRenderer.blurRadius > 0 && !GlassRenderer.nativeOk;
            if (!on) {
                if (lastFitH != -1) {
                    w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                    setBlurRadius(w, 0);
                    android.view.WindowManager.LayoutParams lp = w.getAttributes();
                    lp.height = android.view.WindowManager.LayoutParams.MATCH_PARENT;
                    w.setAttributes(lp);
                    lastFitH = -1;
                    log("ime window blur off, restore full height");
                }
                return;
            }
            View kb = findImeArea(w.getDecorView());
            if (kb == null) kb = findKb(w.getDecorView());
            if (kb == null) return;
            int[] loc = new int[2];
            kb.getLocationOnScreen(loc);
            int screenH = kb.getResources().getDisplayMetrics().heightPixels;
            int h = Math.max(1, screenH - loc[1]);
            android.view.WindowManager.LayoutParams lp = w.getAttributes();
            if (lp.height != h) {
                lp.gravity = android.view.Gravity.BOTTOM;
                lp.height = h;
                w.setAttributes(lp);
            }
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            setBlurRadius(w, GlassRenderer.blurRadius);
            if (lastFitH != h) {
                lastFitH = h;
                log("ime window blur on r=" + GlassRenderer.blurRadius + " h=" + h);
            }
        } catch (Throwable t) {
            log("ime window blur failed: " + t);
        }
    }

    /** 整个输入法区域（含顶部工具栏/候选栏 + 键盘 + 空格底栏）：ImeMainLayout。 */
    private static View findImeArea(View v) {
        if (v == null) return null;
        String n = v.getClass().getName();
        if (n.endsWith("ImeMainLayout")) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findImeArea(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private static View findKb(View v) {
        if (v == null) return null;
        if (v.getClass().getName().endsWith("SoftKeyboardView")) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findKb(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private volatile long lastPollLog;
    private volatile String lastPkg;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable overlayPoll = new Runnable() {
        @Override public void run() {
            try {
                InputMethodService s = ime;
                if (s != null && s.getWindow() != null && s.getWindow().getWindow() != null) {
                    View decor = s.getWindow().getWindow().getDecorView();
                    boolean hideNow = overlayShown(decor);
                    GlassRenderer.setOverlayShown(hideNow);
                    long tnow = android.os.SystemClock.uptimeMillis();
                    if (tnow - lastPollLog > 1000) {
                        lastPollLog = tnow;
                        String pkg = null;
                        try { EditorInfo ei = s.getCurrentInputEditorInfo(); if (ei != null) pkg = ei.packageName; } catch (Throwable ignored) {}
                        if (pkg != null && !pkg.equals(lastPkg)) {
                            lastPkg = pkg;
                            GlassRenderer.clearVivo();
                            GlassRenderer.resetPanelMaterial();
                        }
                        GlassRenderer.curPkg = pkg;
                        // 每秒尝试给键盘面板补 vivo 材质（成功一次后内部不再重复）
                        try { GlassRenderer.ensurePanelMaterial(decor); } catch (Throwable ignored) {}
                        logThrottled("poll pkg=" + pkg + " overlay=" + hideNow + " " + cfgSummary());
                    }
                }
            } catch (Throwable ignored) {}
            try { uiHandler.postDelayed(this, 250); } catch (Throwable ignored) {}
        }
    };

    private static boolean overlayShown(View v) {
        if (v == null) return false;
        try {
            String cn = v.getClass().getName();
            if (v.isShown() && v.getHeight() > 0) {
                if (cn.endsWith("ToolBoxView")) return true;
                // CandidateFullView 在 QQ/微信里可能常驻或小高度存在：只有真的展开（高度够大）才算
                if (cn.endsWith("CandidateFullView") && v.getHeight() >= 300) return true;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    if (overlayShown(g.getChildAt(i))) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private volatile boolean nativeTried;

    /** 尝试调用 vivo 输入法自带的液态玻璃材质（KeyboardGlassManager → Material SDK）。 */
    private void applyNativeGlass(View kb) {
        try {
            Class<?> mgrCls = hostLoader.loadClass("com.vivo.ai.ime.skin.glass.KeyboardGlassManager");
            Object mgr = mgrCls.getDeclaredConstructor().newInstance();
            float r = kb.getResources().getDisplayMetrics().density * 24f;
            Method ap = mgrCls.getDeclaredMethod("applyGlassToPanelView", View.class, float[].class, boolean.class);
            ap.setAccessible(true);
            ap.invoke(mgr, kb, new float[]{r, r, r, r}, true);
            log("native glass invoked on " + kb.getClass().getSimpleName());
        } catch (Throwable t) {
            log("native glass failed: " + t);
            Log.w(TAG, "nativeGlass", t);
        }
    }

    /** 打印 vivo 输入法的各类名单（本地默认 / 云端下发）与当前包名命中情况。 */
    private void logLists(String pkg) {
        try {
            ClassLoader cl = hostLoader;
            Object cfg;
            try {
                cfg = cl.loadClass("k9.d").getMethod("i").invoke(null);
            } catch (Throwable tn) {
                cfg = cl.loadClass("vt.e0").getMethod("u").invoke(null);
            }
            Class<?> cfgCls = cfg.getClass();
            String cloudLg = (String) cfgCls.getMethod("f", String.class).invoke(cfg, "liquid_glass_whitelist_pkg");
            String cloudBlurPkg = (String) cfgCls.getMethod("f", String.class).invoke(cfg, "blur_blacklist_pkg");
            String cloudBlurPage = (String) cfgCls.getMethod("f", String.class).invoke(cfg, "blur_blacklist_page");
            log("list cloud lgWhite=" + cloudLg + " | blurBlackPkg=" + cloudBlurPkg + " | blurBlackPage=" + cloudBlurPage);
            try {
                cl.loadClass("kd.j");
                dumpStatics(cl, "kd.j", pkg);
                dumpStatics(cl, "kd.k", pkg);
                dumpStatics(cl, "kd.f", pkg);
            } catch (Throwable tn) {
                dumpStatics(cl, "md.k", pkg);
                dumpStatics(cl, "md.f", pkg);
            }
        } catch (Throwable t) {
            log("logLists failed: " + t);
        }
    }

    /** 全场景放行：清空 vivo 的黑名单（包/页面）、把当前包加入白名单、打开材质与实时模糊系统开关。 */
    private void forceLists() {
        try {
            boolean isNew;
            try { hostLoader.loadClass("kd.f"); isNew = true; } catch (Throwable tn) { isNew = false; }
            if (isNew) {
                Class<?> fCls = hostLoader.loadClass("kd.f");
                for (String field : new String[]{"g", "f", "d"}) {
                    try {
                        Object o = fCls.getField(field).get(null);
                        if (o instanceof java.util.Collection) ((java.util.Collection) o).clear();
                    } catch (Throwable ignored) {}
                }
                Class<?> kCls = hostLoader.loadClass("kd.k");
                try {
                    Object cloudWhite = kCls.getField("c").get(null);
                    if (cloudWhite instanceof java.util.Collection) ((java.util.Collection) cloudWhite).clear();
                } catch (Throwable ignored) {}
                try {
                    Object flag = kCls.getField("a").get(null);
                    if (flag instanceof java.util.concurrent.atomic.AtomicBoolean) {
                        ((java.util.concurrent.atomic.AtomicBoolean) flag).set(false);
                    }
                } catch (Throwable ignored) {}
            } else {
                Class<?> fCls = hostLoader.loadClass("md.f");
                for (String field : new String[]{"g", "f", "d"}) {
                    try {
                        Object o = fCls.getField(field).get(null);
                        if (o instanceof java.util.Collection) ((java.util.Collection) o).clear();
                    } catch (Throwable ignored) {}
                }
                Class<?> kCls = hostLoader.loadClass("md.k");
                try {
                    Object pageBlack = kCls.getField("a").get(null);
                    if (pageBlack instanceof java.util.Collection) ((java.util.Collection) pageBlack).clear();
                } catch (Throwable ignored) {}
                Class<?> lCls = hostLoader.loadClass("md.l");
                try {
                    Object cloudWhite = lCls.getField("c").get(null);
                    if (cloudWhite instanceof java.util.Collection) ((java.util.Collection) cloudWhite).clear();
                } catch (Throwable ignored) {}
                Class<?> l2 = hostLoader.loadClass("md.l");
                try {
                    Object flag = l2.getField("a").get(null);
                    if (flag instanceof java.util.concurrent.atomic.AtomicBoolean) {
                        ((java.util.concurrent.atomic.AtomicBoolean) flag).set(false);
                    }
                } catch (Throwable ignored) {}
            }
            // 注意：不再写 vivo_textures_effects_state / realtime_blur_state 这类全局系统设置——
            // 它们同时被系统设置等 App 的 Material SDK 读取，改了就影响全系统界面质感。
            log("forceLists: blacklists cleared, cloud whitelist reset (system settings untouched)");
        } catch (Throwable t) {
            log("forceLists failed: " + t);
        }
    }

    /** 当前键盘配置摘要（皮肤/主题/模糊/玻璃判定），用于对比不同 App 的差异。 */
    private boolean forceAllMaterial() {
        try { return prefs == null || prefs.getBoolean("force_all_material", true); } catch (Throwable t) { return true; }
    }

    private String cfgSummary() {
        try {
            String skinName, skinPath;
            boolean shouldBlur, shouldLG, blurTheme, blurDark;
            try {
                // 3.9.5+: ld.b.a.getValue() -> ImeViewManager#getConfig() -> id.a
                // D=skinPath E=skinName R=shouldBlur S=shouldLiquidGlass
                Object lazy = hostLoader.loadClass("ld.b").getField("a").get(null);
                Object mgr = hostLoader.loadClass("st.g").getMethod("getValue").invoke(lazy);
                Object config = mgr.getClass().getMethod("getConfig").invoke(mgr);
                skinName = String.valueOf(config.getClass().getField("E").get(config));
                skinPath = String.valueOf(config.getClass().getField("D").get(config));
                shouldBlur = ((Boolean) config.getClass().getField("R").get(config)).booleanValue();
                shouldLG = ((Boolean) config.getClass().getField("S").get(config)).booleanValue();
                Object skin = hostLoader.loadClass("nc.h").getMethod("a").invoke(null);
                Class<?> si = hostLoader.loadClass("nc.i");
                blurTheme = ((Boolean) si.getMethod("isBlurTheme").invoke(skin)).booleanValue();
                blurDark = ((Boolean) si.getMethod("isBlurDarkTheme").invoke(skin)).booleanValue();
            } catch (Throwable tn) {
                Object cfg = hostLoader.loadClass("nd.c").getMethod("a").invoke(null);
                Object config = cfg.getClass().getMethod("getConfig").invoke(cfg);
                skinName = String.valueOf(config.getClass().getField("D").get(config));
                skinPath = String.valueOf(config.getClass().getField("C").get(config));
                shouldBlur = ((Boolean) config.getClass().getField("Q").get(config)).booleanValue();
                shouldLG = ((Boolean) config.getClass().getField("R").get(config)).booleanValue();
                Object skin = hostLoader.loadClass("pc.h").getMethod("a").invoke(null);
                blurTheme = ((Boolean) skin.getClass().getMethod("isBlurTheme").invoke(skin)).booleanValue();
                blurDark = ((Boolean) skin.getClass().getMethod("isBlurDarkTheme").invoke(skin)).booleanValue();
            }
            return "skin=" + skinName + " path=" + skinPath + " blur=" + shouldBlur + " lg=" + shouldLG
                    + " blurTheme=" + blurTheme + " blurDark=" + blurDark;
        } catch (Throwable t) {
            return "cfg? " + t;
        }
    }

    private void dumpStatics(ClassLoader cl, String clsName, String pkg) {
        try {
            Class<?> c = cl.loadClass(clsName);
            for (java.lang.reflect.Field fd : c.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(fd.getModifiers())) continue;
                fd.setAccessible(true);
                Object v = fd.get(null);
                if (v instanceof java.util.Collection) {
                    java.util.Collection<?> col = (java.util.Collection<?>) v;
                    log("list " + clsName + "." + fd.getName() + " size=" + col.size()
                            + " hasPkg(" + pkg + ")=" + (pkg != null && col.contains(pkg))
                            + " data=" + col);
                }
            }
        } catch (Throwable t) {
            log("dumpStatics " + clsName + " failed: " + t);
        }
    }

    private void scheduleDump(InputMethodService svc, String why) {
        if (svc == null) return;
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                android.app.Dialog w = svc.getWindow();
                if (w == null) return;
                android.view.Window win = w.getWindow();
                View decor = win == null ? null : win.getDecorView();
                if (decor == null) return;
                StringBuilder sb = new StringBuilder();
                int[] count = {0};
                dumpView(decor, 0, sb, count);
                String text = "why=" + why + " nodes=" + count[0] + "\n" + sb;
                log("dump nodes=" + count[0]);
                File dir = null;
                try { dir = svc.getApplicationContext().getExternalFilesDir(null); } catch (Throwable ignored) {}
                if (dir == null) {
                    try { dir = svc.getApplicationContext().getFilesDir(); } catch (Throwable ignored) {}
                }
                if (dir != null) {
                    try {
                        File out = new File(dir, "vivoime_dump.txt");
                        try (FileOutputStream fos = new FileOutputStream(out)) {
                            fos.write(text.getBytes(StandardCharsets.UTF_8));
                        }
                        log("dump file " + out.getAbsolutePath() + " " + out.length() + "B");
                    } catch (Throwable t2) {
                        log("dump file fail: " + t2);
                    }
                }
                for (String line : text.split("\n")) {
                    if (line.length() > 0) Log.i("VivoDump", line);
                }
            } catch (Throwable t) {
                log("dump failed: " + t);
            }
        }, 400);
    }

    private static void dumpView(View v, int depth, StringBuilder sb, int[] count) {
        if (v == null || depth > 18 || count[0] > 1200) return;
        count[0]++;
        try {
            if (v.getClass().getName().endsWith("SoftKeyboardView")) {
                Log.i(TAG, "kb found: " + v.getClass().getSimpleName() + " -> native try");
                GlassRenderer.tryNativeGlass(v);
                Log.i(TAG, "kb native try returned");
            }
        } catch (Throwable t) {
            Log.i(TAG, "kb probe err: " + t);
        }
        sb.append('\n');
        for (int i = 0; i < depth; i++) sb.append(' ');
        sb.append(v.getClass().getName());
        try {
            int id = v.getId();
            if (id != -1) {
                String n = null;
                try { n = v.getResources().getResourceEntryName(id); } catch (Throwable ignored) {}
                sb.append(" id=").append(n != null ? n : ("0x" + Integer.toHexString(id)));
            }
        } catch (Throwable ignored) {}
        sb.append(' ').append(v.getWidth()).append('x').append(v.getHeight());
        if (!v.isShown()) sb.append(" HIDDEN");
        try {
            Drawable bg = v.getBackground();
            if (bg != null) sb.append(" bg=").append(bg.getClass().getName());
        } catch (Throwable ignored) {}
        if (v instanceof TextView) {
            try {
                CharSequence t = ((TextView) v).getText();
                if (t != null && t.length() > 0) sb.append(" text=").append(t.subSequence(0, Math.min(24, t.length())));
            } catch (Throwable ignored) {}
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                dumpView(g.getChildAt(i), depth + 1, sb, count);
            }
        }
    }

    private volatile long lastLogAt;

    /** 诊断日志开关（设置项 debug_log，默认关）。关闭时探针日志全部静默，功能 hook 保留。 */
    private boolean debugLog() {
        try { return prefs != null && prefs.getBoolean("debug_log", false); } catch (Throwable t) { return false; }
    }

    private void log(String msg) {
        Log.i(TAG, msg);
        try { this.log(4, TAG, msg); } catch (Throwable ignored) {}
    }

    private final java.util.Map<String, Long> logAt = new java.util.HashMap<String, Long>();

    /** 每个消息独立 2s 节流（之前共用 lastLogAt，相互会把探针日志吞掉）。 */
    private void logThrottled(String msg) {
        if (!debugLog()) return;
        long now = android.os.SystemClock.uptimeMillis();
        String key = msg.length() > 28 ? msg.substring(0, 28) : msg;
        Long last = logAt.get(key);
        if (last != null && now - last < 2000) return;
        logAt.put(key, now);
        if (logAt.size() > 64) logAt.clear();
        log(msg);
    }
}

package io.github.mangi.vivoime;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * vivo 输入法 Pro 按键液态玻璃（在宿主自绘键盘之上叠加）。
 *
 * 宿主 SoftKeyboardView.onDraw 自己绘制所有按键：
 *   cl.q 渲染器（SoftKeyboardView.f6886k）
 *     .d  ArrayList<cl.o> 每个按键的渲染对象
 *     .e  vc.f            当前按下的键
 *   cl.o.f1744a -> vc.f   键数据（.f20337k = 按键矩形，键盘局部坐标）
 * 在 onDraw 结束后遍历按键矩形，绘制半透明玻璃层 + 顶部高光 + 边缘亮线 + 按压提亮。
 */
final class GlassRenderer {
    private static final String TAG = "VivoIme";

    static volatile boolean enabled;
    static volatile boolean nativeOk;
    static volatile Runnable nativeListener;
    static volatile boolean bgBlur;
    static volatile int glassAlpha = 22;
    static volatile int highlight = 30;
    static volatile int shadow = 50;
    static volatile int blurRadius = 32;
    static volatile int blurTopbar = 0;
    static volatile int blurCandidate = 0;
    static volatile int blurRaised = 0;
    static volatile int glassFps = 120;
    static volatile int refractIntensity = 140;
    static volatile int radiusDp = 14;
    static volatile int tintColor = 0xFFFFFFFF;

    // 反射缓存：SoftKeyboardView.f6886k (cl.q) 等
    private static Field fQ;      // SoftKeyboardView.f6886k
    private static Field fD;      // cl.q.d (ArrayList)
    private static Field fE;      // cl.q.e (vc.f 按下键)
    private static Field fKey;    // cl.o.f1744a (vc.f)
    private static Field fRect;   // vc.f.f20337k (Rect)

    private static final Paint PAINT = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final Paint STROKE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint SHADOW = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path PATH = new Path();
    private static final Path INNER = new Path();
    private static final android.graphics.Matrix matrix = new android.graphics.Matrix();
    private static final RectF RECTF = new RectF();

    private static volatile long lastLog = 0;

    private GlassRenderer() {
    }

    static volatile boolean newNames;

    static void install(ClassLoader cl) throws Throwable {
        Class<?> kb = cl.loadClass("com.vivo.ai.ime.ui.panel.view.softkeyboard.SoftKeyboardView");
        try {
            // 3.9.5+：SoftKeyboardView.n(hl.q) / hl.q.d,e / hl.o.c / tc.f.k
            Class<?> q = cl.loadClass("hl.q");
            Class<?> o = cl.loadClass("hl.o");
            Class<?> tcF = cl.loadClass("tc.f");
            fQ = kb.getField("n");
            fD = q.getField("d");
            fE = q.getField("e");
            fKey = o.getField("c");
            fRect = tcF.getField("k");
            newNames = true;
            Log.i(TAG, "GlassRenderer fields bound (3.9.5): n+hl.q.d/e+hl.o.c+tc.f.k");
            return;
        } catch (Throwable t) {
            Log.i(TAG, "new field binding failed, try old: " + t);
        }
        Class<?> q = cl.loadClass("cl.q");
        Class<?> o = cl.loadClass("cl.o");
        Class<?> vcF = cl.loadClass("vc.f");
        fQ = kb.getField("k");      // 真实字段名 k（jadx 显示 f6886k）
        fD = q.getField("d");
        fE = q.getField("e");
        fKey = o.getField("a");     // 真实字段名 a（jadx 显示 f1744a）
        fRect = vcF.getField("k");  // 真实字段名 k（jadx 显示 f20337k）
        newNames = false;
        Log.i(TAG, "GlassRenderer fields bound (old): f6886k+q.d/q.e/o.f1744a/vc.f.f20337k");
    }

    static void load(SharedPreferences p) {
        if (p == null) return;
        try {
            enabled = p.getBoolean("glass_enabled", true);
            bgBlur = p.getBoolean("bg_blur_enabled", false);
            glassAlpha = clamp(p.getInt("glass_alpha", 22));
            highlight = clamp(p.getInt("glass_highlight", 30));
            shadow = clamp(p.getInt("glass_shadow", 50));
            blurRadius = Math.max(0, Math.min(120, p.getInt("blur_radius", 32)));
            blurTopbar = p.getInt("blur_topbar", 0); if (blurTopbar <= 0) blurTopbar = blurRadius;
            blurCandidate = p.getInt("blur_candidate", 0); if (blurCandidate <= 0) blurCandidate = blurRadius;
            blurRaised = p.getInt("blur_raised", 0); if (blurRaised <= 0) blurRaised = blurRadius;
            glassFps = Math.max(60, Math.min(120, p.getInt("glass_fps", 120)));
            refractIntensity = Math.max(0, Math.min(300, p.getInt("refract_intensity", 140)));
            radiusDp = Math.max(0, Math.min(28, p.getInt("glass_radius_dp", 14)));
            tintColor = p.getInt("glass_tint", 0xFFFFFFFF);
            Log.i(TAG, "cfg " + enabled + " a=" + glassAlpha + " r=" + blurRadius);
            refresh();
            reapplyMaterial();
        } catch (Throwable t) {
            Log.w(TAG, "cfg: " + t);
        }
    }

    /** 键盘背景磨砂化：把背景 drawable 变半透明（无模糊源时以半透明近似）。 */
    static Drawable makeBgTranslucent(Drawable d) {
        if (!bgBlur || d == null) return d;
        try {
            if (d instanceof android.graphics.drawable.ColorDrawable) {
                int c = ((android.graphics.drawable.ColorDrawable) d).getColor();
                int a = Math.max(0, Math.min(255, Math.round(glassAlpha / 100f * 255f)));
                return new android.graphics.drawable.ColorDrawable((c & 0x00FFFFFF) | (a << 24));
            }
        } catch (Throwable t) {
            Log.w(TAG, "bg translucent: " + t);
        }
        return d;
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(100, v));
    }

    private static void logThrottled(String s) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastLog > 2000) {
            lastLog = now;
            Log.i(TAG, s);
        }
    }

    private static volatile boolean nativeTried;
    private static volatile long lastNativeAt;
    private static volatile java.lang.ref.WeakReference<View> lastKb = new java.lang.ref.WeakReference<>(null);
    private static volatile Object pressedKey;
    private static volatile int lastKbH = 0, lastKbW = 0;
    private static volatile boolean candExpanded = false;
    private static volatile boolean altPanel;
    private static volatile long lastPanelCheck;
    private static volatile int lastKbSig;
    private static volatile long lastCandCheck;
    private static volatile boolean overlayShown;

    /** 由模块 Handler 轮询（250ms）驱动：工具箱/候选全屏展开 → 隐藏每键材质层。 */
    static void setOverlayShown(boolean b) {
        overlayShown = b;
        try {
            View hv = keyGlassHost;
            if (hv != null) hv.setVisibility(b ? View.GONE : View.VISIBLE);
        } catch (Throwable ignored) {}
    }
    private static volatile Object cachedMgr;
    private static volatile View keyGlassHost;
    private static volatile String keyGlassSig;
    private static volatile java.lang.reflect.Method applyGlassMethod;
    private static volatile ClassLoader cachedCl;
    private static volatile float density = 3f;
    private static volatile long lastKeyBgLog;
    private static volatile long lastBgClear;
    private static volatile boolean needAreaApply = true;

    /** 键盘每次弹出 / 参数变化时调用：安排一次区域材质 + 背景清理。 */
    static void requestAreaApply() { needAreaApply = true; }

    /** 键盘重新弹出 / 切换 App 时允许重新补一次面板材质（避免早先挂到 0x0 视图后永久跳过）。 */
    static void resetPanelMaterial() {
        panelMatApplied = false;
        lastPanelMat = 0;
    }
    private static volatile boolean ourApply;
    private static final java.util.Map<View, Boolean> vivoApplied =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<View, Boolean>());

    static void clearVivo() { vivoApplied.clear(); }
    static boolean isOurApply() { return ourApply; }
    private static volatile long lastVivoApplyLog;

    static void noteVivoApply(View v) {
        if (v == null) return;
        vivoApplied.put(v, Boolean.TRUE);
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastVivoApplyLog > 800) {
            lastVivoApplyLog = now;
            String idn = "";
            try {
                int id = v.getId();
                if (id != -1) idn = String.valueOf(v.getResources().getResourceEntryName(id));
            } catch (Throwable ignored) {}
            Log.i("VivoIme", "vivo apply: " + v.getClass().getSimpleName() + " id=" + idn
                    + " " + v.getWidth() + "x" + v.getHeight());
        }
    }
    private static boolean vivoAppliedOn(View v) { return v != null && vivoApplied.containsKey(v); }

    /** 参数变了：让键盘立即重绘（否则新参数要等键盘再次 invalidate 才生效）。 */
    static void refresh() {
        View v = lastKb.get();
        if (v != null) {
            try { v.postInvalidateOnAnimation(); } catch (Throwable ignored) {}
            try { View p = (View) v.getParent(); if (p != null) p.postInvalidateOnAnimation(); } catch (Throwable ignored) {}
        }
    }

    /** 尝试调用 vivo 输入法自带液态玻璃材质（Material SDK），只在首次成功前执行。 */
    static void tryNativeGlass(View kbView) {
        if (kbView == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastNativeAt < 2000) return;
        lastNativeAt = now;
        Log.i("VivoIme", "tryNativeGlass enter tried=" + nativeTried);
        nativeTried = true;
        try {
            Log.i("VivoIme", "native glass try on " + kbView.getClass().getName());
            ClassLoader cl = kbView.getClass().getClassLoader();
            Class<?> mgrCls = cl.loadClass("com.vivo.ai.ime.skin.glass.KeyboardGlassManager");
            Object mgr = mgrCls.getDeclaredConstructor().newInstance();
            float r = kbView.getResources().getDisplayMetrics().density * 24f;
            java.lang.reflect.Method ap = mgrCls.getDeclaredMethod(
                    "applyGlassToPanelView", View.class, float[].class, boolean.class);
            ap.setAccessible(true);
            applyGlassMethod = ap;
            try {
                Object cfg;
                try {
                    cfg = cl.loadClass("k9.d").getMethod("i").invoke(null);
                } catch (Throwable tn) {
                    cfg = cl.loadClass("vt.e0").getMethod("u").invoke(null);
                }
                Object gtb = cfg.getClass().getMethod("a", String.class, boolean.class).invoke(cfg, "glass_transparent_bg", false);
                int tex = android.provider.Settings.Secure.getInt(kbView.getContext().getContentResolver(), "vivo_textures_effects_state", 0);
                Log.i("VivoIme", "gates glass_transparent_bg=" + gtb + " textures_state=" + tex);
            } catch (Throwable tg) {
                Log.i("VivoIme", "gate probe failed: " + tg);
            }
            ourApply = true;
            try {
                ap.invoke(mgr, kbView, new float[]{r, r, r, r}, true);
            } finally {
                ourApply = false;
            }
            nativeOk = true;
            Log.i("VivoIme", "native glass invoked ok");
            try { Runnable l = nativeListener; if (l != null) l.run(); } catch (Throwable ignored) {}
            cachedMgr = mgr;
            cachedCl = cl;
        } catch (Throwable t) {
            Log.i("VivoIme", "native glass failed: " + t, t);
        }
    }

    /** SoftKeyboardView.onDraw 之后调用：遍历键盘渲染器的按键，叠玻璃层。 */
    static void onKeyboardDraw(View kbView, Canvas canvas) {
        if (kbView == null || canvas == null) return;
        lastKb = new java.lang.ref.WeakReference<>(kbView);
        lastKbW = kbView.getWidth(); lastKbH = kbView.getHeight();
        tryNativeGlass(kbView);
        // 主动给 TopBarView / CandidateBar 上材质（vivo 自身在微信等场景不一定给它们 applyMaterialPreset，
        // 结果工具栏只透明不折射）；applyAreaMaterials 内部 2s 节流，同一 View 只挂一份材质（重复调用是替换不是叠加）。
        if (!enabled) return;
        if (fQ == null) return;
        try {
            Object q = fQ.get(kbView);
            if (q == null) return;
            Object dObj = fD.get(q);
            if (!(dObj instanceof List)) return;
            List<?> list = (List<?>) dObj;
            pressedKey = fE.get(q);
            density = kbView.getResources().getDisplayMetrics().density;
            // 切中英/数字键盘会换布局（按键数 17/35 变化）。vivo 重建时会清掉面板材质，
            // 之后不再主动重挂 → 按键区看起来"丢失折射"。
            // 这里在布局变化后延时用官方入口 applyGlassToPanelView 重新建一次（带我们的 refractIntensity）。
            try {
                // 中英切换时按键矩形完全相同，只有按键内容/列表对象重建 → 必须把 list 身份也纳入签名，
                // 否则 26键↔26键 这类切换检测不到。
                int sig = System.identityHashCode(list) * 17 + kbView.getWidth() * 31 + kbView.getHeight();
                for (Object o : list) {
                    if (o == null) continue;
                    Object key = fKey.get(o);
                    if (key == null) continue;
                    Object rObj = fRect.get(key);
                    if (!(rObj instanceof Rect)) continue;
                    Rect rr = (Rect) rObj;
                    sig = sig * 31 + rr.left * 7 + rr.top * 13 + rr.right * 17 + rr.bottom * 19;
                }
                if (sig != lastKbSig) {
                    lastKbSig = sig;
                    final View kbv = kbView;
                    // 关键：切换布局后键盘不重绘，材质要等用户点键触发 invalidate 才出现。
                    // 这里在几个时间点主动重挂材质 + 沿父链 invalidate，让折射立刻可见。
                    for (int delay : new int[]{50, 120, 220, 360, 560, 820}) {
                        kbv.postDelayed(new Runnable() {
                            @Override public void run() {
                                try {
                                    if (!enabled) return;
                                    if (nativeOk && applyGlassMethod != null && cachedMgr != null) {
                                        float r2 = kbv.getResources().getDisplayMetrics().density * 24f;
                                        ourApply = true;
                                        try {
                                            applyGlassMethod.invoke(cachedMgr, kbv, new float[]{r2, r2, r2, r2}, Boolean.TRUE);
                                        } finally {
                                            ourApply = false;
                                        }
                                    }
                                    // 真正显示折射的是面板（panelView）上的材质，切布局后它不会自己重绘。
                                    try {
                                        panelMatApplied = false;
                                        lastPanelMat = 0;
                                        ensurePanelMaterial(kbv);
                                    } catch (Throwable ignored) {}
                                    // 键盘自身（cl.o#k 每键自绘玻璃）也要强制重绘，否则要等用户点键才画。
                                    try {
                                        kbv.invalidate();
                                        kbv.postInvalidateOnAnimation();
                                        View par = (View) kbv.getParent();
                                        if (par != null) { par.invalidate(); par.postInvalidateOnAnimation(); }
                                    } catch (Throwable ignored) {}
                                    invalidateUp(kbv, 10);
                                    Log.i("VivoIme", "panel glass re-applied after layout switch");
                                } catch (Throwable t) { Log.w(TAG, "relayout apply: " + t); }
                            }
                        }, delay);
                    }
                }
            } catch (Throwable ignored) {}
            // 表情/符号/键盘选择/候选全屏等替代面板：它们盖在键盘上，键盘仍在下面绘制，
            // 若不标记出来，自绘按键玻璃会从这些页面里透出来。
            long nowS = android.os.SystemClock.uptimeMillis();
            if (nowS - lastPanelCheck > 250) {
                lastPanelCheck = nowS;
                View root = kbView.getRootView();
                candExpanded = detectCandExpanded(root);
                altPanel = detectAltPanel(root);
            }
            int n = 0;
            for (Object o : list) {
                if (o == null) continue;
                Object key = fKey.get(o);
                if (key == null) continue;
                Object rObj = fRect.get(key);
                if (!(rObj instanceof Rect)) continue;
                Rect r = (Rect) rObj;
                if (r.width() <= 2 || r.height() <= 2) continue;
                /* glass drawn in cl.o#k hook (under key text) */
                n++;
            }
            // 不再建「每键官方材质」overlay：实测它在表情/符号/键盘选择页会透出按键玻璃，
            // 切换中英/数字键盘时又暴露出 vivo 原版材质（与自绘玻璃观感不一致）。
            // 按键玻璃统一由 cl.o#k 钩子自绘（drawGlass + drawEdgeGlass）。
            try { dropKeyGlassHost(); } catch (Throwable t3) { Log.w(TAG, "dropKG: " + t3); }
            try { ensurePanelMaterial(kbView); } catch (Throwable t6) { Log.w(TAG, "panelMat: " + t6); }
            // 面板/容器背景清理与区域材质只在「本次弹出键盘」做一次（onDraw 里反复做会持续 invalidate → 打字时闪）
            if (needAreaApply) {
                needAreaApply = false;
                try { applyAreaMaterials(kbView.getRootView()); } catch (Throwable t4) { Log.w(TAG, "area: " + t4); }
                try { clearContainerBgs(kbView.getRootView(), 0); } catch (Throwable t5) { Log.w(TAG, "bgclear: " + t5); }
            }

            logThrottled("kbDraw keys=" + n + " kb=" + kbView.getWidth() + "x" + kbView.getHeight()
                    + " pressed=" + (pressedKey != null));
        } catch (Throwable t) {
            Log.w(TAG, "kbDraw: " + t);
        }
    }

    /** IME 内容容器（键盘面板底所在）：需要透明化才能透出背景/折射。 */
    static boolean isImeContainer(View v) {
        if (v == null) return false;
        String n = v.getClass().getName();
        if (n.endsWith("TopBarView") || n.endsWith("CandidateBar")) return true;
        if (n.endsWith("SkinFrameLayout") || n.endsWith("SkinLinearLayout") || n.endsWith("SkinRelativeLayout")) return true;
        try {
            int id = v.getId();
            if (id != -1) {
                String idn = v.getResources().getResourceEntryName(id);
                if (idn != null) {
                    if (idn.equals("panelView") || idn.equals("panelViewParent") || idn.equals("shadow_layout")
                            || idn.equals("imeBodyInput") || idn.equals("imeBodyMain")
                            || idn.equals("imeBodyVertical") || idn.equals("middlePanel")
                            || idn.equals("imeBodyLeft") || idn.equals("imeViewLeft")
                            || idn.equals("imeBodyRight") || idn.equals("imeViewRight")) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** 一次性把 IME 内容容器已有背景清空（enabled 且原生材质可用时）。 */
    static void clearContainerBgs(View v, int depth) {
        if (v == null || depth > 24 || !enabled || !nativeOk) return;
        try {
            // 键盘按键由 canvas 绘制（cl.o#k），View 背景都是面板/底条/分隔线 → IME 树内一律清透明
            String cn = v.getClass().getName();
            if (!cn.endsWith("SoftKeyboardView") && v.getBackground() != null) {
                v.setBackground(new android.graphics.drawable.ColorDrawable(0));
            }
            // 皮肤底条（topbar_view_top/bottom、action_line 等）是 SkinImageView 的 image，不是 background：
            // 不清掉就会在工具栏/候选栏上盖出一条不透明色带（微信/朋友圈里表现为灰色）
            try {
                int id = v.getId();
                if (id != -1) {
                    String idn = v.getResources().getResourceEntryName(id);
                    if (idn != null && (idn.startsWith("topbar_view") || idn.endsWith("_line") || idn.endsWith("_bg"))) {
                        if (v instanceof android.widget.ImageView) {
                            ((android.widget.ImageView) v).setImageDrawable(null);
                        }
                        v.setBackground(new android.graphics.drawable.ColorDrawable(0));
                    }
                }
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
        if (v instanceof android.view.ViewGroup && !v.getClass().getName().endsWith("SoftKeyboardView")) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) clearContainerBgs(g.getChildAt(i), depth + 1);
        }
    }

    /** 接管时跳过宿主原本按键底图/键盘背景（透明化，玻璃层替代）。 */
    static boolean takeOverKeyBg() {
        // 接管原按键底图：去掉宿主按键背景，让按键区域直接由 vivo 材质（模糊+折射）当玻璃底
        return enabled;
    }

    /** 沿父链向上 invalidate（切换布局后键盘本身不重绘，需要父容器一起刷）。 */
    static void invalidateUp(View v, int depth) {
        try {
            View cur = v;
            int i = 0;
            while (cur != null && i < depth) {
                cur.invalidate();
                cur.postInvalidateOnAnimation();
                Object p = cur.getParent();
                cur = (p instanceof View) ? (View) p : null;
                i++;
            }
        } catch (Throwable ignored) {}
    }

    static void reapplyMaterial() {
        try {
            View kb = lastKb.get();
            Object mgr = cachedMgr;
            ClassLoader cl = cachedCl;
            if (kb == null || mgr == null || cl == null) return;
            float r = kb.getResources().getDisplayMetrics().density * 24f;
            applyPresetTo(mgr, kb, cl, r, blurRadius / 120f);
        } catch (Throwable t) {
            Log.w(TAG, "reapplyMaterial: " + t);
        }
    }

    /** 给指定 View 应用定制 GlassMaterialPreset（blurRange=给定值，finalOpacity=glass_alpha）。 */
    private static void applyPresetTo(Object mgr, View kb, ClassLoader cl, float radiusPx, float blurRangeIn) {
        try {
            Class<?> pCls = cl.loadClass("com.vivo.ai.ime.skin.glass.GlassMaterialPreset");
            Class<?> psCls = cl.loadClass("com.vivo.ai.ime.skin.glass.GlassMaterialPresets");
            Object ps = psCls.getField("INSTANCE").get(null);
            Object base = lightStrong(ps, psCls);
            float blurRange = blurRangeIn <= 0f ? 0f : Math.min(1f, blurRangeIn);
            float finalOpacity = Math.max(0f, Math.min(1f, glassAlpha / 100f));
            java.lang.reflect.Constructor<?> ctor = pCls.getDeclaredConstructor(
                    float.class, float.class, int.class, float.class, int.class,
                    int.class, float.class, int.class, int.class, float.class, int.class,
                    float.class, int.class, float.class, float.class, float.class,
                    float.class, float.class, float.class, float.class, float.class,
                    float.class, int.class, float.class, float.class, int.class,
                    boolean.class, boolean.class);
            ctor.setAccessible(true);
            Object preset = ctor.newInstance(
                    blurRange,
                    gv(base, pCls, "getSaturation", 20f),
                    gv(base, pCls, "getMaskColor1", 0), gv(base, pCls, "getMaskOpacity1", 0f), gv(base, pCls, "getMaskFusion1", 0),
                    gv(base, pCls, "getMaskColor2", 0), gv(base, pCls, "getMaskOpacity2", 0f), gv(base, pCls, "getMaskFusion2", 0),
                    gv(base, pCls, "getMaskColor3", 0), gv(base, pCls, "getMaskOpacity3", 0f), gv(base, pCls, "getMaskFusion3", 0),
                    finalOpacity,
                    gv(base, pCls, "getFinalFusion", 0),
                    (float) refractIntensity, gv(base, pCls, "getRefractionRange", 0f),
                    gv(base, pCls, "getColorOpacity1", 0f), gv(base, pCls, "getColorOpacity2", 0f), gv(base, pCls, "getColorOpacity3", 0f),
                    gv(base, pCls, "getSatGainPercent", 0f), gv(base, pCls, "getThresholdL1", 0f), gv(base, pCls, "getThresholdL2", 0f),
                    gv(base, pCls, "getBhlAlpha", 0f), gv(base, pCls, "getBhlStrokeWidth", 0),
                    gv(base, pCls, "getBhlRotation", 0f), gv(base, pCls, "getBhlSaturation", 0f), gv(base, pCls, "getBhlColor", 0),
                    gb(base, pCls, "getHasGlassEffect"), gb(base, pCls, "getHasBHL"));
            java.lang.reflect.Method amp = mgr.getClass().getDeclaredMethod("applyMaterialPreset",
                    View.class, pCls, float.class, float.class, float.class, float.class, boolean.class);
            amp.setAccessible(true);
            ourApply = true;
            try {
                amp.invoke(mgr, kb, preset, radiusPx, radiusPx, radiusPx, radiusPx, Boolean.TRUE);
            } finally {
                ourApply = false;
            }
            Log.i("VivoIme", "preset applied to " + kb.getClass().getSimpleName() + " blurRange=" + blurRange + " opacity=" + finalOpacity);
        } catch (Throwable t) {
            Log.i("VivoIme", "preset failed: " + t);
        }
    }

    /** 无论深色/浅色皮肤都取 LIGHT_STRONG 强档（QQ/微信暗色键盘下 DARK 档 mask 太重看不出玻璃/折射）。 */
    private static Object lightStrong(Object ps, Class<?> psCls) {
        try {
            Object o = psCls.getMethod("getLIGHT_STRONG").invoke(ps);
            if (o != null) return o;
        } catch (Throwable ignored) {}
        try { return psCls.getMethod("get", boolean.class).invoke(ps, Boolean.TRUE); } catch (Throwable t) { return null; }
    }

    private static float gv(Object o, Class<?> c, String name, float def) {
        try { Object v = c.getMethod(name).invoke(o); return v instanceof Number ? ((Number) v).floatValue() : def; }
        catch (Throwable t) { return def; }
    }

    private static int gv(Object o, Class<?> c, String name, int def) {
        try { Object v = c.getMethod(name).invoke(o); return v instanceof Number ? ((Number) v).intValue() : def; }
        catch (Throwable t) { return def; }
    }

    private static boolean gb(Object o, Class<?> c, String name) {
        try { Object v = c.getMethod(name).invoke(o); return v instanceof Boolean && (Boolean) v; }
        catch (Throwable t) { return false; }
    }

    private static void updatePressedOnly(Object keyRender) {
        try {
            Object key = fKey.get(keyRender);
            if (key != null && key == pressedKey) {
                long now = android.os.SystemClock.uptimeMillis();
                if (now - lastKeyBgLog > 2000) {
                    lastKeyBgLog = now;
                    Log.i("VivoIme", "keyBg via native material (pressed)");
                }
            }
        } catch (Throwable ignored) {}
    }

    private static volatile long lastAreaApply;

    /** 工具栏/候选栏/抬高区 各自模糊（vivo Material blurRange 独立）。 */
    static void applyAreaMaterials(View root) {
        Object mgr = cachedMgr;
        ClassLoader cl = cachedCl;
        if (mgr == null || cl == null || root == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastAreaApply < 2000) return;
        lastAreaApply = now;
        try { walkArea(root, mgr, cl); } catch (Throwable t) { Log.w(TAG, "area: " + t); }
    }

    private static void walkArea(View v, Object mgr, ClassLoader cl) {
        if (v == null) return;
        String n = v.getClass().getName();
        float density = v.getResources().getDisplayMetrics().density;
        // 不再主动给 TopBarView / CandidateBar 挂 vivo 材质：
        // 无法可靠判断 vivo 是否已通过其它路径（Material.e / SkinBlurExtensionsKt）上过材质，
        // 主动挂就会叠成两层（用户多次反馈工具栏双层玻璃）。工具栏/候选栏的玻璃感改用自绘背景（见 stylePanelBg）。
        // ImeMainLayout 是整块容器（包含 TopBar/Candidate/键盘），不再整块叠材质（之前造成工具栏两层玻璃）
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) walkArea(g.getChildAt(i), mgr, cl);
        }
    }

    /** 统一接管 vivo 系统玻璃材质的 preset（任何调用 applyMaterialPreset 的地方都换成我们的 blurRange/opacity）。 */
    static Object overridePreset(Object src, View v) {
        if (src == null || v == null) return src;
        try {
            ClassLoader cl = v.getClass().getClassLoader();
            Class<?> pCls = cl.loadClass("com.vivo.ai.ime.skin.glass.GlassMaterialPreset");
            if (!pCls.isInstance(src)) return src;
            //  refraction（折射）来自 hasGlassEffect + refractionIntensity/Range；若来源 preset 是弱档（0/false）就用强档做底
            Object base = src;
            try {
                if (!gb(src, pCls, "getHasGlassEffect") || gv(src, pCls, "getRefractionIntensity", 0f) <= 0f) {
                    Class<?> psCls = cl.loadClass("com.vivo.ai.ime.skin.glass.GlassMaterialPresets");
                    Object ps = psCls.getField("INSTANCE").get(null);
                    Object strong = lightStrong(ps, psCls);
                    if (strong != null && pCls.isInstance(strong)) base = strong;
                }
            } catch (Throwable ignore) {}
            String n = v.getClass().getName();
            int b = blurRadius;
            if (n.endsWith("TopBarView")) b = blurTopbar;
            else if (n.endsWith("CandidateBar")) b = blurCandidate;
            else if (n.endsWith("ImeMainLayout")) b = blurRaised;
            float bv = b / 120f;
            float blurRange = b <= 0 ? 0f : Math.min(1f, bv);
            float finalOpacity = Math.max(0f, Math.min(1f, glassAlpha / 100f));
            java.lang.reflect.Constructor<?> ctor = pCls.getDeclaredConstructor(
                    float.class, float.class, int.class, float.class, int.class,
                    int.class, float.class, int.class, int.class, float.class, int.class,
                    float.class, int.class, float.class, float.class, float.class,
                    float.class, float.class, float.class, float.class, float.class,
                    float.class, int.class, float.class, float.class, int.class,
                    boolean.class, boolean.class);
            ctor.setAccessible(true);
            Object preset = ctor.newInstance(
                    blurRange,
                    gv(base, pCls, "getSaturation", 20f),
                    gv(base, pCls, "getMaskColor1", 0), gv(base, pCls, "getMaskOpacity1", 0f), gv(base, pCls, "getMaskFusion1", 0),
                    gv(base, pCls, "getMaskColor2", 0), gv(base, pCls, "getMaskOpacity2", 0f), gv(base, pCls, "getMaskFusion2", 0),
                    gv(base, pCls, "getMaskColor3", 0), gv(base, pCls, "getMaskOpacity3", 0f), gv(base, pCls, "getMaskFusion3", 0),
                    finalOpacity,
                    gv(base, pCls, "getFinalFusion", 0),
                    (float) refractIntensity, gv(base, pCls, "getRefractionRange", 0f),
                    gv(base, pCls, "getColorOpacity1", 0f), gv(base, pCls, "getColorOpacity2", 0f), gv(base, pCls, "getColorOpacity3", 0f),
                    gv(base, pCls, "getSatGainPercent", 0f), gv(base, pCls, "getThresholdL1", 0f), gv(base, pCls, "getThresholdL2", 0f),
                    gv(base, pCls, "getBhlAlpha", 0f), gv(base, pCls, "getBhlStrokeWidth", 0),
                    gv(base, pCls, "getBhlRotation", 0f), gv(base, pCls, "getBhlSaturation", 0f), gv(base, pCls, "getBhlColor", 0),
                    gb(base, pCls, "getHasGlassEffect"), gb(base, pCls, "getHasBHL"));
            return preset;
        } catch (Throwable t) {
            Log.i("VivoIme", "overridePreset failed: " + t);
            return src;
        }
    }

    /** cl.o#k(Drawable, Canvas) 之后：在按键背景上、按键文字之前画玻璃层（文字保持不透明）。 */
    static void onKeyBgDraw(Object keyRender, Canvas canvas) {
        if (!enabled || keyRender == null || canvas == null) return;
        try {
            Object key = fKey.get(keyRender);
            if (key == null) return;
            Object rObj = fRect.get(key);
            if (!(rObj instanceof Rect)) return;
            Rect r = (Rect) rObj;
            if (r.width() <= 2 || r.height() <= 2) return;
            if (lastKbH > 0 && (r.top >= lastKbH || r.bottom <= 0)) return;
            // 与皮肤无关：先在按键底图上叠半透明玻璃填充（alpha=glass_alpha），再叠边缘高光/折射内缘
            drawGlass(canvas, r, key == pressedKey, density);
            drawEdgeGlass(canvas, r, key == pressedKey, density);
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastKeyBgLog > 2000) {
                lastKeyBgLog = now;
                Log.i("VivoIme", "keyBg glass drawn " + r.width() + "x" + r.height());
            }
        } catch (Throwable t) {
            Log.w(TAG, "keyBg: " + t);
        }
    }

    /** 给每个按键建一个独立 View 并单独 applyGlassToPanelView（真正每键玻璃 + 折射）。 */
    /** 表情页 / 符号页 / 键盘选择页 是否正显示（这些页会盖在键盘上，但背景不变 → 不隐藏会透出按键玻璃）。 */
    private static boolean detectAltPanel(View v) {
        try {
            if (v == null) return false;
            String cn = v.getClass().getName();
            if (v.isShown() && v.getHeight() > 0) {
                if (cn.endsWith("FaceKeyboardContainer") || cn.endsWith("EmojiAnimationView")
                        || cn.endsWith("SymbolKeyboardContainer") || cn.endsWith("KbLayoutChoiceView")
                        || cn.endsWith("KeyboardSwitchView")) return true;
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    if (detectAltPanel(g.getChildAt(i))) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean detectCandExpanded(View v) {
        try {
            if (v == null) return false;
            String cn = v.getClass().getName();
            if (v.isShown() && v.getHeight() > 0) {
                if (cn.endsWith("CandidateFullView") || cn.endsWith("ToolBoxView")) return true;
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    if (detectCandExpanded(g.getChildAt(i))) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** 清掉历史的每键官方材质 overaly 宿主（只做一次）。 */
    private static void dropKeyGlassHost() {
        View hv = keyGlassHost;
        if (hv != null) {
            try { hv.setVisibility(View.GONE); } catch (Throwable ignored) {}
            try {
                if (hv instanceof android.view.ViewGroup) ((android.view.ViewGroup) hv).removeAllViews();
            } catch (Throwable ignored) {}
            keyGlassHost = null;
            keyGlassSig = null;
            Log.i("VivoIme", "keyGlass host dropped (自绘玻璃接管)");
        }
    }

    private static void syncKeyGlass(View kb, java.util.List<?> list) {
        try { Log.i("VivoIme", "syncKG enter ok=" + nativeOk + " mgr=" + (cachedMgr != null)
                + " ap=" + (applyGlassMethod != null) + " parent=" + (kb == null ? null : kb.getParent())); } catch (Throwable ignored) {}
        if (!nativeOk || cachedMgr == null || applyGlassMethod == null || kb == null || list == null) return;
        try {
            View parent = (View) kb.getParent();
            if (!(parent instanceof android.view.ViewGroup)) return;
            android.view.ViewGroup pg = (android.view.ViewGroup) parent;
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (Object o : list) {
                if (o == null) continue;
                Object key = fKey.get(o);
                if (key == null) continue;
                Object rObj = fRect.get(key);
                if (!(rObj instanceof Rect)) continue;
                Rect r = (Rect) rObj;
                if (r.width() <= 2 || r.height() <= 2) continue;
                sb.append(r.left).append(',').append(r.top).append(',').append(r.right).append(',').append(r.bottom).append(';');
                n++;
            }
            Log.i("VivoIme", "syncKG n=" + n + " sigLen=" + sb.length() + " host=" + keyGlassHost);
            if (n == 0) return;
            // 候选词展开时（候选面板变高/全屏）隐藏每键材质层，避免按键背景显示在候选区
            long nowC = android.os.SystemClock.uptimeMillis();
            if (nowC - lastCandCheck > 300) {
                lastCandCheck = nowC;
                candExpanded = detectCandExpanded(kb.getRootView());
                altPanel = detectAltPanel(kb.getRootView());
            }
            if (candExpanded || overlayShown || altPanel) {
                Log.i("VivoIme", "syncKG hide (cand=" + candExpanded + " overlay=" + overlayShown
                        + " alt=" + altPanel + ")");
                try { View hv0 = keyGlassHost; if (hv0 != null) hv0.setVisibility(View.GONE); } catch (Throwable ignored) {}
                return;
            }
            try {
                View hv = keyGlassHost;
                if (hv instanceof android.view.ViewGroup) {
                    ((android.view.ViewGroup) hv).setClipChildren(true);
                    ((android.view.ViewGroup) hv).setClipToPadding(true);
                }
                if (hv != null) hv.setVisibility(kb.isShown() ? View.VISIBLE : View.INVISIBLE);
            } catch (Throwable tv) {}
            String sig = kb.getWidth() + "x" + kb.getHeight() + "@" + kb.getLeft() + "," + kb.getTop() + "|" + sb;
            View host = keyGlassHost;
            if (!(host instanceof android.view.ViewGroup) || host.getParent() != pg) {
                android.widget.FrameLayout fl = new android.widget.FrameLayout(kb.getContext());
                android.widget.FrameLayout.LayoutParams hp = new android.widget.FrameLayout.LayoutParams(kb.getWidth(), kb.getHeight());
                hp.leftMargin = kb.getLeft();
                hp.topMargin = kb.getTop();
                pg.addView(fl, 0, hp);
                keyGlassHost = fl;
                host = fl;
                keyGlassSig = null;
            }
            // 候选区展开/键盘位置变化：宿主容器跟着 kb 的 left/top/宽高移动（避免露出旧键背景）
            try {
                android.widget.FrameLayout.LayoutParams hlp = new android.widget.FrameLayout.LayoutParams(kb.getWidth(), kb.getHeight());
                hlp.leftMargin = kb.getLeft();
                hlp.topMargin = kb.getTop();
                if (host.getLayoutParams() == null || host.getLayoutParams().width != hlp.width
                        || host.getLayoutParams().height != hlp.height
                        || ((android.widget.FrameLayout.LayoutParams) host.getLayoutParams()).leftMargin != hlp.leftMargin
                        || ((android.widget.FrameLayout.LayoutParams) host.getLayoutParams()).topMargin != hlp.topMargin) {
                    host.setLayoutParams(hlp);
                }
            } catch (Throwable tl) { Log.w(TAG, "syncKG lp: " + tl); }
            if (sig.equals(keyGlassSig)) return;
            keyGlassSig = sig;
            Log.i("VivoIme", "syncKG building key views, sig=" + sig.substring(0, Math.min(60, sig.length())));
            android.view.ViewGroup hg = (android.view.ViewGroup) host;
            hg.removeAllViews();
            float densityNow = kb.getResources().getDisplayMetrics().density;
            float rad = Math.max(1f, radiusDp * densityNow);
            float[] radii = new float[]{rad, rad, rad, rad};
            for (Object o : list) {
                if (o == null) continue;
                Object key = fKey.get(o);
                if (key == null) continue;
                Object rObj = fRect.get(key);
                if (!(rObj instanceof Rect)) continue;
                Rect r = (Rect) rObj;
                if (r.width() <= 2 || r.height() <= 2) continue;
                View kv = new View(kb.getContext());
                android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(r.width(), r.height());
                lp.leftMargin = r.left;
                lp.topMargin = r.top;
                hg.addView(kv, lp);
                try {
                    applyGlassMethod.invoke(cachedMgr, kv, radii, Boolean.TRUE);
                    if (n == 0) Log.i("VivoIme", "keyGlass probe: key0 renderEffect=" + hasRenderEffect(kv)
                            + " bg=" + kv.getBackground());
                } catch (Throwable te) { Log.w(TAG, "keyGlass apply: " + te); }
            }
            Log.i("VivoIme", "keyGlass per-key views=" + n + " material applied");
        } catch (Throwable t) {
            Log.w(TAG, "syncKeyGlass: " + t);
        }
    }

    /** 工具栏 / 候选栏面板底：自绘半透明玻璃 + 边缘高光（vivo 未给该面板材质时用，避免双层）。 */
    private static volatile long lastPanelMat;
    private static volatile boolean panelMatApplied;

    private static boolean hasRenderEffect(View v) {
        try {
            java.lang.reflect.Method m = v.getClass().getMethod("getRenderEffect");
            return m.invoke(v) != null;
        } catch (Throwable t) {
            return false;
        }
    }
    private static final java.util.Map<View, Boolean> panelMatDone =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<View, Boolean>());
    private static volatile java.util.Map<?, ?> materialMap;

    /** vivo 材质 SDK 的注册表 Material.f4522c（key = view.hashCode()），有记录说明该 View 已有材质。 */
    private static boolean hasMaterial(View v) {
        try {
            if (materialMap == null) {
                ClassLoader cl = v.getClass().getClassLoader();
                Class<?> matCls = cl.loadClass("com.spacesystem.materialsdk.Material");
                java.lang.reflect.Field f = matCls.getField("f4522c");
                materialMap = (java.util.Map<?, ?>) f.get(null);
            }
            return materialMap.containsKey(v.hashCode());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 面板（panelView / imeBodyTop / TopBarView / CandidateBar）里没有 vivo 材质的，用 vivo 的 applyGlassToPanelView 补上；已有的跳过。 */
    static volatile String curPkg;

    static void ensurePanelMaterial(View anyInImeTree) {
        if (panelMatApplied) return;
        if (!nativeOk || cachedMgr == null || applyGlassMethod == null) {
            // 还没初始化过原生材质：先对键盘 View 触发一次
            View kb0 = lastKb.get();
            if (kb0 != null) {
                lastNativeAt = 0;
                tryNativeGlass(kb0);
            }
            long n0 = android.os.SystemClock.uptimeMillis();
            if (n0 - lastPanelMat > 2000) {
                lastPanelMat = n0;
                Log.i("VivoIme", "ensurePanel skip: nativeOk=" + nativeOk + " mgr=" + (cachedMgr != null)
                        + " ap=" + (applyGlassMethod != null) + " kb=" + (kb0 != null));
            }
            if (!nativeOk || cachedMgr == null || applyGlassMethod == null) return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastPanelMat < 800) return;
        lastPanelMat = now;
        try {
            // 从键盘 View 沿父链向上找 panelView（dump 实测：panelView > middlePanel > imeBodyMain > ... > SoftKeyboardView）
            View v = lastKb.get();
            if (v == null) v = anyInImeTree;
            View target = null;
            String tid = "";
            View fallback = null;
            String fid = "";
            while (v != null) {
                String idn = "";
                try {
                    int id = v.getId();
                    if (id != -1) idn = String.valueOf(v.getResources().getResourceEntryName(id));
                } catch (Throwable ignored) {}
                if ("panelView".equals(idn)) { target = v; tid = idn; break; }
                if (fallback == null && "imeBodyMain".equals(idn)) { fallback = v; fid = idn; }
                v = (v.getParent() instanceof View) ? (View) v.getParent() : null;
            }
            if (target == null && fallback != null) { target = fallback; tid = fid; }
            Log.i("VivoIme", "ensurePanel target=" + (target == null ? "null" : target.getClass().getSimpleName())
                    + " id=" + tid + " " + (target == null ? "" : target.getWidth() + "x" + target.getHeight())
                    + " kb=" + (lastKb.get() == null ? "null" : lastKb.get().getClass().getSimpleName()));
            if (target == null || target.getWidth() <= 4 || target.getHeight() <= 4) return;
            if (hasRenderEffect(target)) { panelMatApplied = true; return; }
            float d = target.getResources().getDisplayMetrics().density;
            float rad = 16f * d;
            ourApply = true;
            try {
                applyGlassMethod.invoke(cachedMgr, target, new float[]{rad, rad, rad, rad}, Boolean.TRUE);
            } finally {
                ourApply = false;
            }
            panelMatApplied = true;
            boolean re = hasRenderEffect(target);
            Log.i("VivoIme", "panel material applied (ancestor) id=" + tid + " "
                    + target.getWidth() + "x" + target.getHeight() + " renderEffect=" + re);
        } catch (Throwable t) {
            Log.w(TAG, "panelMat: " + t);
        }
    }


    /** 每个按键单独的液态玻璃边缘高光 + 折射内缘（不填充中心，不压字）。 */
    private static void drawEdgeGlass(Canvas canvas, Rect r, boolean pressed, float density) {
        float w = r.width(), h = r.height();
        float rad = Math.min(Math.min(w, h) * 0.5f, Math.max(0, radiusDp) * density);
        PATH.reset();
        PATH.addRoundRect(r.left, r.top, r.right, r.bottom, rad, rad, Path.Direction.CW);
        int hv = clamp(highlight);
        int sv = clamp(shadow);

        canvas.save();
        canvas.clipPath(PATH);
        // 1) 顶部薄高光带（玻璃反光）
        if (hv > 0) {
            PAINT.setStyle(Paint.Style.FILL);
            PAINT.setShader(new LinearGradient(0, r.top, 0, r.top + h * 0.42f,
                    Color.argb(Math.min(200, Math.round(hv * 2.0f)), 255, 255, 255),
                    Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP));
            canvas.drawRect(r.left, r.top, r.right, r.bottom, PAINT);
            PAINT.setShader(null);
        }
        // 2) 折射内缘：左上亮带 → 右下暗带（偏移 1–2dp，模拟折射错位）
        float off = Math.max(1f, 1.4f * density), bw = Math.max(1f, 1.1f * density);
        STROKE.setStyle(Paint.Style.STROKE);
        STROKE.setStrokeWidth(bw);
        int aBright = Math.min(230, Math.round(hv * 2.4f) + 20);
        int aWeak = Math.round(hv * 0.5f);
        STROKE.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
                Color.argb(aBright, 255, 255, 255), Color.argb(aWeak, 255, 255, 255), Shader.TileMode.CLAMP));
        RECTF.set(r.left + off, r.top + off, r.right - off, r.bottom - off);
        float inRad = Math.max(0f, rad - off);
        canvas.drawRoundRect(RECTF, inRad, inRad, STROKE);
        // 3) 右下内暗带（玻璃厚度阴影）
        if (sv > 0) {
            STROKE.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
                    Color.argb(0, 0, 0, 0), Color.argb(Math.min(140, Math.round(sv * 1.2f)), 0, 0, 0), Shader.TileMode.CLAMP));
            RECTF.set(r.left + off * 2.2f, r.top + off * 2.2f, r.right - off * 0.6f, r.bottom - off * 0.6f);
            canvas.drawRoundRect(RECTF, Math.max(0f, rad - off * 1.5f), Math.max(0f, rad - off * 1.5f), STROKE);
        }
        // 按下不改我们绘制的玻璃层（高光滑杆设置按下前后一致；按压反馈交给宿主皮肤）
        canvas.restore();

        // 4) 外缘亮线（每个按钮边框）
        if (hv > 0) {
            STROKE.setStyle(Paint.Style.STROKE);
            STROKE.setStrokeWidth(Math.max(1f, density * 0.9f));
            STROKE.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
                    Color.argb(Math.min(235, Math.round(hv * 2.6f)), 255, 255, 255),
                    Color.argb(Math.max(12, Math.round(hv * 0.45f)), 255, 255, 255), Shader.TileMode.CLAMP));
            RECTF.set(r.left + 0.5f, r.top + 0.5f, r.right - 0.5f, r.bottom - 0.5f);
            canvas.drawRoundRect(RECTF, rad, rad, STROKE);
            STROKE.setShader(null);
        }
    }

    private static void drawGlass(Canvas canvas, Rect r, boolean pressed, float density) {
        float w = r.width(), h = r.height();
        float rad = Math.min(Math.min(w, h) * 0.5f, Math.max(0, radiusDp) * density);
        PATH.reset();
        PATH.addRoundRect(r.left, r.top, r.right, r.bottom, rad, rad, Path.Direction.CW);

        canvas.save();
        canvas.clipPath(PATH);

        // 1) 着色层
        int a = Math.round(glassAlpha / 100f * 255f);
        // 按下不改玻璃层（避免按下后多出一层白底；按压反馈交给宿主皮肤）
        if (a > 0) {
            PAINT.setShader(null);
            PAINT.setStyle(Paint.Style.FILL);
            PAINT.setColor(Color.argb(a, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor)));
            canvas.drawRect(r.left, r.top, r.right, r.bottom, PAINT);
        }

        // 2) 顶部高光渐变
        int hv = clamp(highlight);
        if (hv > 0) {
            PAINT.setShader(new LinearGradient(0, r.top, 0, r.top + h * 0.58f,
                    Color.argb(Math.round(hv * 1.15f), 255, 255, 255),
                    Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP));
            canvas.drawRect(r.left, r.top, r.right, r.bottom, PAINT);
            PAINT.setShader(null);
        }
        canvas.restore();

        // 3) 边缘亮线
        if (hv > 0) {
            STROKE.setStyle(Paint.Style.STROKE);
            STROKE.setStrokeWidth(Math.max(1f, density));
            STROKE.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
                    Color.argb(Math.round(hv * 1.2f), 255, 255, 255),
                    Color.argb(Math.round(hv * 0.35f), 255, 255, 255), Shader.TileMode.CLAMP));
            RECTF.set(r.left + 0.5f, r.top + 0.5f, r.right - 0.5f, r.bottom - 0.5f);
            canvas.drawRoundRect(RECTF, rad, rad, STROKE);
            STROKE.setShader(null);
        }

        // 4) 外发光阴影
        int sv = clamp(shadow);
        if (sv > 0) {
            SHADOW.setStyle(Paint.Style.STROKE);
            SHADOW.setStrokeWidth(Math.max(1f, density * 1.5f));
            SHADOW.setColor(Color.argb(Math.round(sv * 0.14f), 0, 0, 0));
            RECTF.set(r.left + 1.5f, r.top + 2.5f, r.right - 1.5f, r.bottom - 0.5f);
            canvas.drawRoundRect(RECTF, rad, rad, SHADOW);
        }
    }
}

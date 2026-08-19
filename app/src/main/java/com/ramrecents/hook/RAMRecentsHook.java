package com.ramrecents.hook;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class RAMRecentsHook implements IXposedHookLoadPackage {

    private static final String TAG = "RAMRecents";
    private static final int RAM_TAG_KEY = 0x7FABCDEF;
    private static final String PREFS_NAME = "ram_recents_prefs";

    private static final String[] TASK_VIEW_CLASSES = {
        "com.android.quickstep.views.TaskView",
        "com.android.launcher3.uioverrides.TaskView"
    };

    private static final String[] RECENTS_VIEW_CLASSES = {
        "com.android.quickstep.views.RecentsView",
        "com.android.launcher3.uioverrides.RecentsView"
    };

    private static final Set<String> SKIP_PACKAGES = new HashSet<>(Arrays.asList(
        "com.google.android.apps.nexuslauncher",
        "com.android.launcher3",
        "com.android.launcher",
        "com.miui.home",
        "com.sec.android.app.launcher",
        "com.android.quickstep"
    ));

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"com.android.launcher3".equals(lpparam.packageName)
            && !"com.google.android.apps.nexuslauncher".equals(lpparam.packageName)
            && !"com.android.launcher".equals(lpparam.packageName)) {
            return;
        }

        XposedBridge.log(TAG + ": Loaded in " + lpparam.packageName);

        final ClassLoader cl = lpparam.classLoader;
        final Handler handler = new Handler(Looper.getMainLooper());
        final XSharedPreferences prefs = new XSharedPreferences("com.ramrecents", PREFS_NAME);

        Class<?> taskViewClass = null;
        for (String cn : TASK_VIEW_CLASSES) {
            taskViewClass = findClass(cl, cn);
            if (taskViewClass != null) {
                XposedBridge.log(TAG + ": TaskView = " + cn);
                break;
            }
        }
        if (taskViewClass == null) {
            XposedBridge.log(TAG + ": TaskView NOT FOUND");
            return;
        }

        Class<?> recentsViewClass = null;
        for (String cn : RECENTS_VIEW_CLASSES) {
            recentsViewClass = findClass(cl, cn);
            if (recentsViewClass != null) {
                XposedBridge.log(TAG + ": RecentsView = " + cn);
                break;
            }
        }

        hookTaskView(taskViewClass, cl, handler, prefs);

        if (recentsViewClass != null) {
            hookRecentsView(recentsViewClass, cl, handler, prefs);
        }

        XposedBridge.log(TAG + ": All hooks installed");
    }

    private void hookTaskView(final Class<?> tvClass, final ClassLoader cl,
            final Handler handler, final XSharedPreferences prefs) {
        boolean hooked = false;

        for (final Method m : tvClass.getDeclaredMethods()) {
            String name = m.getName();
            if (("bind".equals(name) || "setAndBindTask".equals(name)
                    || "onTaskBound".equals(name)) && m.getParameterTypes().length <= 3) {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        scheduleInject(param.thisObject, cl, handler, prefs, 50);
                    }
                });
                XposedBridge.log(TAG + ": Hooked TaskView." + name + "()");
                hooked = true;
            }
        }

        if (!hooked) {
            for (final Method m : tvClass.getDeclaredMethods()) {
                if ("setTask".equals(m.getName()) && m.getParameterTypes().length <= 2) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            scheduleInject(param.thisObject, cl, handler, prefs, 50);
                        }
                    });
                    XposedBridge.log(TAG + ": Hooked TaskView.setTask()");
                    hooked = true;
                    break;
                }
            }
        }

        try {
            XposedHelpers.findAndHookMethod(tvClass, "onFinishInflate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    scheduleInject(param.thisObject, cl, handler, prefs, 200);
                }
            });
            XposedBridge.log(TAG + ": Hooked TaskView.onFinishInflate()");
            hooked = true;
        } catch (Throwable t) { /* ignore */ }

        if (!hooked) {
            try {
                XposedHelpers.findAndHookMethod(tvClass, "onLayout",
                    boolean.class, int.class, int.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            scheduleInject(param.thisObject, cl, handler, prefs, 100);
                        }
                    });
                XposedBridge.log(TAG + ": Hooked TaskView.onLayout()");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": All TaskView hooks FAILED");
            }
        }
    }

    private void hookRecentsView(Class<?> rvClass, final ClassLoader cl,
            final Handler handler, final XSharedPreferences prefs) {
        for (final String methodName : new String[]{"onLayout", "onFinishInflate"}) {
            try {
                XposedHelpers.findAndHookMethod(rvClass, methodName, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        handler.postDelayed(new Runnable() {
                            @Override public void run() {
                                refreshAll((View) param.thisObject, cl, handler, prefs);
                            }
                        }, 350);
                    }
                });
                XposedBridge.log(TAG + ": Hooked RecentsView." + methodName + "()");
            } catch (Throwable t) { /* ignore */ }
        }
    }

    private void scheduleInject(final Object tv, final ClassLoader cl,
            final Handler handler, final XSharedPreferences prefs, long delay) {
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                injectBadge(tv, cl, prefs);
            }
        }, delay);
    }

    private void injectBadge(Object taskView, ClassLoader cl, XSharedPreferences prefs) {
        try {
            prefs.reload();
            View view = (View) taskView;
            if (view == null) return;

            if (!prefs.getBoolean("ram_badge_enabled", true)) {
                View existing = view.findViewWithTag(RAM_TAG_KEY);
                if (existing != null && view instanceof ViewGroup) {
                    ((ViewGroup) view).removeView(existing);
                }
                return;
            }

            Context context = view.getContext();
            String packageName = resolvePackageName(taskView);
            if (packageName == null || packageName.isEmpty() || SKIP_PACKAGES.contains(packageName)) {
                return;
            }

            int ramMB = queryRAM(context, packageName);
            if (ramMB <= 0) return;

            View existing = view.findViewWithTag(RAM_TAG_KEY);
            if (existing instanceof TextView) {
                updateBadge((TextView) existing, ramMB, prefs);
            } else if (existing == null && view instanceof ViewGroup) {
                ((ViewGroup) view).addView(createBadge(context, ramMB, prefs));
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " inject error: " + t.getMessage());
        }
    }

    private String resolvePackageName(Object taskView) {
        // Strategy 1: getTask().getTopComponent().getPackageName()
        try {
            Object task = XposedHelpers.callMethod(taskView, "getTask");
            if (task != null) {
                try {
                    Object comp = XposedHelpers.callMethod(task, "getTopComponent");
                    if (comp != null) return (String) XposedHelpers.callMethod(comp, "getPackageName");
                } catch (Throwable t) { /* ignore */ }
                try {
                    Object key = XposedHelpers.getObjectField(task, "key");
                    Object intent = XposedHelpers.getObjectField(key, "baseIntent");
                    Object comp = XposedHelpers.callMethod(intent, "getComponent");
                    if (comp != null) return (String) XposedHelpers.callMethod(comp, "getPackageName");
                } catch (Throwable t) { /* ignore */ }
            }
        } catch (Throwable t) { /* ignore */ }

        // Strategy 2: mTask field
        try {
            Object mTask = XposedHelpers.getObjectField(taskView, "mTask");
            if (mTask != null) {
                Object key = XposedHelpers.getObjectField(mTask, "key");
                Object intent = XposedHelpers.getObjectField(key, "baseIntent");
                Object comp = XposedHelpers.callMethod(intent, "getComponent");
                if (comp != null) return (String) XposedHelpers.callMethod(comp, "getPackageName");
            }
        } catch (Throwable t) { /* ignore */ }

        // Strategy 3: getFirstTask()
        try {
            Object task = XposedHelpers.callMethod(taskView, "getFirstTask");
            if (task != null) {
                Object key = XposedHelpers.getObjectField(task, "key");
                Object intent = XposedHelpers.getObjectField(key, "baseIntent");
                Object comp = XposedHelpers.callMethod(intent, "getComponent");
                if (comp != null) return (String) XposedHelpers.callMethod(comp, "getPackageName");
            }
        } catch (Throwable t) { /* ignore */ }

        return null;
    }

    private int queryRAM(Context context, String packageName) {
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs == null) return 0;

            List<Integer> pids = new ArrayList<>();
            for (ActivityManager.RunningAppProcessInfo proc : procs) {
                if (proc.pkgList != null) {
                    for (String pkg : proc.pkgList) {
                        if (pkg.equals(packageName)) {
                            pids.add(proc.pid);
                            break;
                        }
                    }
                }
            }
            if (pids.isEmpty()) return 0;

            int[] pidArr = new int[pids.size()];
            for (int i = 0; i < pids.size(); i++) pidArr[i] = pids.get(i);

            android.os.Debug.MemoryInfo[] memInfos = am.getProcessMemoryInfo(pidArr);
            int totalPssKB = 0;
            for (android.os.Debug.MemoryInfo mi : memInfos) {
                totalPssKB += mi.getTotalPss();
            }
            return totalPssKB <= 0 ? 0 : Math.max(totalPssKB / 1024, 1);
        } catch (Throwable t) {
            return 0;
        }
    }

    private TextView createBadge(Context ctx, int ramMB, XSharedPreferences prefs) {
        float density = ctx.getResources().getDisplayMetrics().density;
        float textSize = 9f;
        try { textSize = Float.parseFloat(prefs.getString("badge_text_size", "9")); } catch (Exception e) { /* use default */ }
        int opacity = 180;
        try { opacity = Integer.parseInt(prefs.getString("badge_bg_opacity", "180")); } catch (Exception e) { /* use default */ }
        boolean colorCoded = prefs.getBoolean("badge_color_coded", true);
        String position = prefs.getString("badge_position", "bottom_end");

        TextView tv = new TextView(ctx);
        tv.setText(fmtRAM(ramMB));
        tv.setTextColor(colorCoded ? ramColor(ramMB) : Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding((int)(6 * density), (int)(2 * density), (int)(6 * density), (int)(2 * density));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(opacity, 0, 0, 0));
        bg.setCornerRadius(8 * density);
        tv.setBackground(bg);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = posGrav(position);
        lp.setMarginEnd((int)(8 * density));
        lp.leftMargin = (int)(8 * density);
        lp.topMargin = (int)(8 * density);
        lp.bottomMargin = (int)(8 * density);
        tv.setLayoutParams(lp);
        tv.setClickable(true);
        tv.setFocusable(false);
        tv.setElevation(6 * density);
        tv.setTag(RAM_TAG_KEY);
        return tv;
    }

    private void updateBadge(TextView tv, int ramMB, XSharedPreferences prefs) {
        try {
            prefs.reload();
            tv.setText(fmtRAM(ramMB));
            if (prefs.getBoolean("badge_color_coded", true)) tv.setTextColor(ramColor(ramMB));
        } catch (Exception e) { /* ignore */ }
    }

    private String fmtRAM(int mb) {
        return mb >= 1024 ? String.format("%.1f GB", mb / 1024f) : mb + " MB";
    }

    private int ramColor(int mb) {
        if (mb < 100) return Color.parseColor("#4CAF50");
        if (mb < 300) return Color.parseColor("#8BC34A");
        if (mb < 500) return Color.parseColor("#FFC107");
        if (mb < 800) return Color.parseColor("#FF9800");
        return Color.parseColor("#F44336");
    }

    private int posGrav(String pos) {
        if ("bottom_start".equals(pos)) return Gravity.BOTTOM | Gravity.START;
        if ("top_end".equals(pos)) return Gravity.TOP | Gravity.END;
        if ("top_start".equals(pos)) return Gravity.TOP | Gravity.START;
        if ("center".equals(pos)) return Gravity.CENTER;
        return Gravity.BOTTOM | Gravity.END;
    }

    private void refreshAll(View root, ClassLoader cl,
            Handler handler, XSharedPreferences prefs) {
        try {
            prefs.reload();
            if (!prefs.getBoolean("ram_badge_enabled", true)) return;
            Class<?> tvClass = null;
            for (String cn : TASK_VIEW_CLASSES) {
                tvClass = findClass(cl, cn);
                if (tvClass != null) break;
            }
            if (tvClass == null) return;
            final Class<?> ftc = tvClass;
            walkTree(root, ftc, cl, handler, prefs);
        } catch (Throwable t) { /* ignore */ }
    }

    private void walkTree(View v, Class<?> tvClass, ClassLoader cl,
            Handler handler, XSharedPreferences prefs) {
        if (tvClass.isInstance(v)) {
            final View fv = v;
            final ClassLoader fcl = cl;
            final Handler fh = handler;
            final XSharedPreferences fp = prefs;
            fh.post(new Runnable() { @Override public void run() { injectBadge(fv, fcl, fp); } });
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                walkTree(vg.getChildAt(i), tvClass, cl, handler, prefs);
            }
        }
    }

    private Class<?> findClass(ClassLoader cl, String name) {
        try { return XposedHelpers.findClass(name, cl); } catch (Throwable t) { return null; }
    }
}

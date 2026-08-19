package com.ramrecents.hook

import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * RAM Recents — LSPosed Module
 *
 * Hooks into the LAUNCHER process (com.android.launcher3) to display per-app RAM
 * consumption (PSS) directly on each TaskView card in the Recents/Overview screen.
 *
 * Works on AxionOS (Pulse Launcher) and all AOSP-based ROMs (Android 12+ / API 31+).
 */
class RAMRecentsHook : IXposedHookLoadPackage {

    companion object {
        private const val TAG = "RAMRecents"
        private const val RAM_TAG_KEY = 0x7FABCDEF
        private const val PREFS_NAME = "ram_recents_prefs"
        private const val CACHE_TTL_MS = 2500L // Cache RAM info for 2.5s to prevent UI stutters

        // Known class paths for TaskView across various AOSP/QuickStep versions
        private val TASK_VIEW_CLASSES = listOf(
            "com.android.quickstep.views.TaskView",
            "com.android.launcher3.uioverrides.TaskView",
            "com.android.launcher3.taskbar.TaskView",
            "com.android.quickstep.views.GroupedTaskView"
        )

        // Known class paths for RecentsView
        private val RECENTS_VIEW_CLASSES = listOf(
            "com.android.quickstep.views.RecentsView",
            "com.android.launcher3.uioverrides.RecentsView"
        )

        // Launcher packages to skip displaying badge on (don't overlay on launcher's own card)
        private val LAUNCHER_PACKAGES = setOf(
            "com.google.android.apps.nexuslauncher",
            "com.android.launcher3",
            "com.android.launcher",
            "com.miui.home",
            "com.sec.android.app.launcher",
            "com.android.quickstep",
            "org.lineageos.jelly"
        )

        // Asynchronous worker for querying memory without blocking the Main UI thread
        private val bgExecutor = Executors.newFixedThreadPool(2)
        // Memory Cache: packageName -> Pair(ramMB, timestamp)
        private val ramCache = ConcurrentHashMap<String, Pair<Int, Long>>()

        private var lastPrefsReload = 0L
    }

    private var debugLogging = false

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val validPackages = setOf(
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.android.launcher"
        )

        if (lpparam.packageName !in validPackages) {
            return
        }

        XposedBridge.log("$TAG: Injecting into ${lpparam.packageName} (SDK ${android.os.Build.VERSION.SDK_INT})")

        val classLoader = lpparam.classLoader
        val handler = Handler(Looper.getMainLooper())
        val prefs = XSharedPreferences("com.ramrecents", PREFS_NAME)

        // Find TaskView class
        var taskViewClass: Class<*>? = null
        for (className in TASK_VIEW_CLASSES) {
            taskViewClass = findClassSafe(classLoader, className)
            if (taskViewClass != null) {
                XposedBridge.log("$TAG: Found TaskView at $className")
                break
            }
        }

        if (taskViewClass == null) {
            taskViewClass = scanForTaskView(classLoader)
            if (taskViewClass == null) {
                XposedBridge.log("$TAG: FATAL — Cannot find TaskView class. Aborting.")
                return
            }
        }

        // Find RecentsView class
        var recentsViewClass: Class<*>? = null
        for (className in RECENTS_VIEW_CLASSES) {
            recentsViewClass = findClassSafe(classLoader, className)
            if (recentsViewClass != null) {
                XposedBridge.log("$TAG: Found RecentsView at $className")
                break
            }
        }

        // Hook TaskView and RecentsView lifecycles
        hookTaskViewLifecycle(taskViewClass, classLoader, handler, prefs)

        if (recentsViewClass != null) {
            hookRecentsViewLifecycle(recentsViewClass, classLoader, handler, prefs)
        }

        XposedBridge.log("$TAG: All hooks installed successfully")
    }

    // ═══════════════════════════════════════════════════════════════════
    //  HOOK: TaskView lifecycle
    // ═══════════════════════════════════════════════════════════════════

    private fun hookTaskViewLifecycle(
        taskViewClass: Class<*>,
        classLoader: ClassLoader,
        handler: Handler,
        prefs: XSharedPreferences
    ) {
        var hooked = false

        for (method in taskViewClass.declaredMethods) {
            if (method.name in listOf("bind", "setAndBindTask", "onTaskBound") &&
                method.parameterTypes.size <= 3
            ) {
                try {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            postInject(param.thisObject, classLoader, handler, prefs, 30L)
                        }
                    })
                    XposedBridge.log("$TAG: Hooked TaskView.${method.name}()")
                    hooked = true
                } catch (_: Throwable) {}
            }
        }

        if (!hooked) {
            for (method in taskViewClass.declaredMethods) {
                if (method.name == "setTask" && method.parameterTypes.size <= 2) {
                    try {
                        XposedBridge.hookMethod(method, object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                postInject(param.thisObject, classLoader, handler, prefs, 30L)
                            }
                        })
                        XposedBridge.log("$TAG: Hooked TaskView.setTask()")
                        hooked = true
                        break
                    } catch (_: Throwable) {}
                }
            }
        }

        try {
            XposedHelpers.findAndHookMethod(
                taskViewClass, "onFinishInflate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        postInject(param.thisObject, classLoader, handler, prefs, 100L)
                    }
                }
            )
            hooked = true
        } catch (_: Throwable) {}

        if (!hooked) {
            try {
                XposedHelpers.findAndHookMethod(
                    taskViewClass, "onLayout",
                    Boolean::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            postInject(param.thisObject, classLoader, handler, prefs, 50L)
                        }
                    }
                )
                XposedBridge.log("$TAG: Hooked TaskView.onLayout() fallback")
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: TaskView onLayout fallback hook failed: ${t.message}")
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    //  HOOK: RecentsView lifecycle
    // ═══════════════════════════════════════════════════════════════════

    private fun hookRecentsViewLifecycle(
        recentsViewClass: Class<*>,
        classLoader: ClassLoader,
        handler: Handler,
        prefs: XSharedPreferences
    ) {
        val methodsToHook = listOf("onLayout", "onFinishInflate")
        for (methodName in methodsToHook) {
            try {
                XposedHelpers.findAndHookMethod(
                    recentsViewClass, methodName,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            handler.postDelayed({
                                refreshAllOverlays(param.thisObject as? View, classLoader, handler, prefs)
                            }, 250L)
                        }
                    }
                )
            } catch (_: Throwable) {}
        }

        for (method in recentsViewClass.declaredMethods) {
            if (method.name in listOf("onTaskStackChanged", "loadTasks", "onTasksLoaded") &&
                method.parameterTypes.isEmpty()
            ) {
                try {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            handler.postDelayed({
                                refreshAllOverlays(param.thisObject as? View, classLoader, handler, prefs)
                            }, 350L)
                        }
                    })
                } catch (_: Throwable) {}
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    //  CORE: Inject / Update RAM Badge
    // ═══════════════════════════════════════════════════════════════════

    private fun postInject(
        taskView: Any?,
        classLoader: ClassLoader,
        handler: Handler,
        prefs: XSharedPreferences,
        delayMs: Long
    ) {
        if (taskView !is View) return
        handler.postDelayed({
            injectRAMBadge(taskView, classLoader, handler, prefs)
        }, delayMs)
    }

    private fun injectRAMBadge(
        view: View,
        classLoader: ClassLoader,
        handler: Handler,
        prefs: XSharedPreferences
    ) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastPrefsReload > 1000L) {
                prefs.reload()
                debugLogging = prefs.getBoolean("debug_logging", false)
                lastPrefsReload = now
            }

            if (!prefs.getBoolean("ram_badge_enabled", true)) {
                val existing = view.findViewWithTag<View>(RAM_TAG_KEY)
                if (existing != null && view is ViewGroup) {
                    view.removeView(existing)
                }
                return
            }

            val context = view.context ?: return
            val packageName = resolvePackageName(view) ?: return

            if (packageName.isEmpty() || packageName in LAUNCHER_PACKAGES) {
                return
            }

            // Check in-memory cache first for instantaneous UI update (0ms delay)
            val cached = ramCache[packageName]
            if (cached != null && (now - cached.second) < CACHE_TTL_MS) {
                applyBadgeToView(view, context, cached.first, prefs)
                return
            }

            // If cached value exists (even if slightly older), display it immediately while refreshing
            if (cached != null) {
                applyBadgeToView(view, context, cached.first, prefs)
            }

            // Query kernel memory info in background thread to keep 120Hz smooth scrolling
            bgExecutor.execute {
                val ramMB = queryRAM(context, packageName)
                if (ramMB > 0) {
                    ramCache[packageName] = Pair(ramMB, System.currentTimeMillis())
                    handler.post {
                        // Re-verify the view is still for the same package
                        val currentPkg = resolvePackageName(view)
                        if (currentPkg == packageName) {
                            applyBadgeToView(view, context, ramMB, prefs)
                        }
                    }
                }
            }

        } catch (t: Throwable) {
            if (debugLogging) {
                XposedBridge.log("$TAG inject error: ${t.message}")
            }
        }
    }

    private fun applyBadgeToView(view: View, context: Context, ramMB: Int, prefs: XSharedPreferences) {
        if (ramMB <= 0) return
        val existing = view.findViewWithTag<View>(RAM_TAG_KEY)
        if (existing is TextView) {
            updateBadge(existing, ramMB, prefs)
        } else if (existing == null && view is ViewGroup) {
            val badge = createBadge(context, ramMB, prefs)
            view.addView(badge)
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    //  RESOLVE: Extract package name from TaskView
    // ═══════════════════════════════════════════════════════════════════

    private fun resolvePackageName(taskView: Any): String? {
        // Strategy 1: getTask() -> getTopComponent() / key.baseIntent
        try {
            val task = XposedHelpers.callMethod(taskView, "getTask")
            if (task != null) {
                try {
                    val comp = XposedHelpers.callMethod(task, "getTopComponent")
                    if (comp != null) return XposedHelpers.callMethod(comp, "getPackageName") as? String
                } catch (_: Throwable) {}

                try {
                    val key = XposedHelpers.getObjectField(task, "key")
                    if (key != null) {
                        val baseIntent = XposedHelpers.getObjectField(key, "baseIntent")
                        if (baseIntent != null) {
                            val comp = XposedHelpers.callMethod(baseIntent, "getComponent")
                            if (comp != null) {
                                return XposedHelpers.callMethod(comp, "getPackageName") as? String
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}

        // Strategy 2: mTask field (private)
        try {
            val mTask = XposedHelpers.getObjectField(taskView, "mTask")
            if (mTask != null) {
                val key = XposedHelpers.getObjectField(mTask, "key")
                val baseIntent = XposedHelpers.getObjectField(key, "baseIntent")
                val comp = XposedHelpers.callMethod(baseIntent, "getComponent")
                if (comp != null) {
                    return XposedHelpers.callMethod(comp, "getPackageName") as? String
                }
            }
        } catch (_: Throwable) {}

        // Strategy 3: task field
        try {
            val task = XposedHelpers.getObjectField(taskView, "task")
            if (task != null) {
                try {
                    val comp = XposedHelpers.callMethod(task, "getTopComponent")
                    if (comp != null) return XposedHelpers.callMethod(comp, "getPackageName") as? String
                } catch (_: Throwable) {}

                try {
                    val key = XposedHelpers.getObjectField(task, "key")
                    val comp = XposedHelpers.getObjectField(key, "component")
                    if (comp != null) return XposedHelpers.callMethod(comp, "getPackageName") as? String
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}

        // Strategy 4: getFirstTask() / getSecondTask()
        try {
            val task = XposedHelpers.callMethod(taskView, "getFirstTask")
            if (task != null) {
                val key = XposedHelpers.getObjectField(task, "key")
                val baseIntent = XposedHelpers.getObjectField(key, "baseIntent")
                val comp = XposedHelpers.callMethod(baseIntent, "getComponent")
                if (comp != null) {
                    return XposedHelpers.callMethod(comp, "getPackageName") as? String
                }
            }
        } catch (_: Throwable) {}

        // Strategy 5: contentDescription fallback
        try {
            val cd = (taskView as? View)?.contentDescription?.toString()
            if (cd != null && cd.contains(".") && !cd.contains(" ")) {
                return cd
            }
        } catch (_: Throwable) {}

        return null
    }

    // ═══════════════════════════════════════════════════════════════════
    //  QUERY: Get RAM (PSS) for a package in MB
    // ═══════════════════════════════════════════════════════════════════

    private fun queryRAM(context: Context, packageName: String): Int {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0
            val procs = am.runningAppProcesses ?: return 0
            val pids = procs
                .filter { it.pkgList?.contains(packageName) == true }
                .map { it.pid }
                .distinct()

            if (pids.isEmpty()) return 0

            val memInfos = am.getProcessMemoryInfo(pids.toIntArray()) ?: return 0
            var totalPssKB = 0
            for (info in memInfos) {
                totalPssKB += info.totalPss
            }
            if (totalPssKB <= 0) 0 else maxOf(totalPssKB / 1024, 1)
        } catch (t: Throwable) {
            if (debugLogging) {
                XposedBridge.log("$TAG queryRAM error for $packageName: ${t.message}")
            }
            0
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    //  UI: Create / Update RAM Badge
    // ═══════════════════════════════════════════════════════════════════

    private fun createBadge(context: Context, ramMB: Int, prefs: XSharedPreferences): TextView {
        val density = context.resources.displayMetrics.density
        val textSize = prefs.getString("badge_text_size", "9")?.toFloatOrNull() ?: 9f
        val opacity = prefs.getString("badge_bg_opacity", "180")?.toIntOrNull() ?: 180
        val colorCoded = prefs.getBoolean("badge_color_coded", true)
        val position = prefs.getString("badge_position", "bottom_end") ?: "bottom_end"

        return TextView(context).apply {
            text = formatRAM(ramMB)
            setTextColor(if (colorCoded) ramColor(ramMB) else Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(
                (6 * density).toInt(), (2 * density).toInt(),
                (6 * density).toInt(), (2 * density).toInt()
            )

            background = GradientDrawable().apply {
                setColor(Color.argb(opacity, 0, 0, 0))
                cornerRadius = 8 * density
            }

            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = positionToGravity(position)
                marginEnd = (8 * density).toInt()
                marginStart = (8 * density).toInt()
                topMargin = (8 * density).toInt()
                bottomMargin = (8 * density).toInt()
            }

            isClickable = true
            isFocusable = false
            elevation = 6 * density
            tag = RAM_TAG_KEY
        }
    }

    private fun updateBadge(tv: TextView, ramMB: Int, prefs: XSharedPreferences) {
        try {
            tv.text = formatRAM(ramMB)
            if (prefs.getBoolean("badge_color_coded", true)) {
                tv.setTextColor(ramColor(ramMB))
            }
        } catch (_: Throwable) {}
    }

    private fun formatRAM(mb: Int): String {
        return if (mb >= 1024) String.format("%.1f GB", mb / 1024f) else "$mb MB"
    }

    private fun ramColor(mb: Int): Int = when {
        mb < 100  -> Color.parseColor("#4CAF50")  // green  – light
        mb < 300  -> Color.parseColor("#8BC34A")  // lime
        mb < 500  -> Color.parseColor("#FFC107")  // amber  – medium
        mb < 800  -> Color.parseColor("#FF9800")  // orange – heavy
        else      -> Color.parseColor("#F44336")  // red    – very heavy
    }

    private fun positionToGravity(pos: String): Int = when (pos) {
        "bottom_start" -> Gravity.BOTTOM or Gravity.START
        "top_end"      -> Gravity.TOP or Gravity.END
        "top_start"    -> Gravity.TOP or Gravity.START
        "center"       -> Gravity.CENTER
        else           -> Gravity.BOTTOM or Gravity.END
    }

    // ═══════════════════════════════════════════════════════════════════
    //  REFRESH: Walk view tree and update all TaskViews
    // ═══════════════════════════════════════════════════════════════════

    private fun refreshAllOverlays(
        root: View?,
        classLoader: ClassLoader,
        handler: Handler,
        prefs: XSharedPreferences
    ) {
        if (root == null) return
        try {
            if (!prefs.getBoolean("ram_badge_enabled", true)) return

            var taskViewClass: Class<*>? = null
            for (className in TASK_VIEW_CLASSES) {
                taskViewClass = findClassSafe(classLoader, className)
                if (taskViewClass != null) break
            }
            if (taskViewClass == null) return

            walkTree(root) { view ->
                if (taskViewClass.isInstance(view)) {
                    handler.post { injectRAMBadge(view, classLoader, handler, prefs) }
                }
            }
        } catch (_: Throwable) {}
    }

    private fun walkTree(view: View, visitor: (View) -> Unit) {
        visitor(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: continue
                walkTree(child, visitor)
            }
        }
    }

    private fun findClassSafe(loader: ClassLoader, name: String): Class<*>? =
        try { XposedHelpers.findClass(name, loader) } catch (_: Throwable) { null }

    private fun scanForTaskView(classLoader: ClassLoader): Class<*>? {
        for (rvClass in RECENTS_VIEW_CLASSES) {
            val rv = findClassSafe(classLoader, rvClass) ?: continue
            for (m in rv.methods) {
                if (m.name == "getTaskViewAt" && m.returnType.simpleName == "TaskView") {
                    XposedBridge.log("$TAG: Discovered TaskView via RecentsView.getTaskViewAt()")
                    return m.returnType
                }
                if (m.name == "getPageAt" && m.returnType.simpleName == "TaskView") {
                    XposedBridge.log("$TAG: Discovered TaskView via RecentsView.getPageAt()")
                    return m.returnType
                }
            }
        }
        return null
    }
}

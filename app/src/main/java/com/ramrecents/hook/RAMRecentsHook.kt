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
 * RAM Recents — Ultra-Lightweight LSPosed Module
 *
 * Efficiently hooks into the LAUNCHER process (com.android.launcher3) to display
 * per-app RAM consumption (PSS) directly on each TaskView card in Recents.
 *
 * Optimized for minimal CPU/RAM footprint, zero UI thread blocking, and 120Hz smooth scrolling.
 */
class RAMRecentsHook : IXposedHookLoadPackage {

    companion object {
        private const val TAG = "RAMRecents"
        private const val RAM_TAG_KEY = 0x7FABCDEF
        private const val PREFS_NAME = "ram_recents_prefs"
        private const val CACHE_TTL_MS = 3000L // 3s cache to prevent repetitive IPC calls

        // Known class paths for TaskView across AOSP / QuickStep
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

        // Launcher packages to ignore
        private val LAUNCHER_PACKAGES = setOf(
            "com.google.android.apps.nexuslauncher",
            "com.android.launcher3",
            "com.android.launcher",
            "com.miui.home",
            "com.sec.android.app.launcher",
            "com.android.quickstep",
            "org.lineageos.jelly"
        )

        // Single background daemon worker with minimum priority for zero UI impact
        private val bgWorker = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "RAMRecents-Worker").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }

        // Bounded RAM cache: packageName -> Pair(ramMB, timestamp)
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

        val classLoader = lpparam.classLoader
        val handler = Handler(Looper.getMainLooper())
        val prefs = XSharedPreferences("com.ramrecents", PREFS_NAME)

        // Find TaskView class
        var taskViewClass: Class<*>? = null
        for (className in TASK_VIEW_CLASSES) {
            taskViewClass = findClassSafe(classLoader, className)
            if (taskViewClass != null) break
        }

        if (taskViewClass == null) {
            taskViewClass = scanForTaskView(classLoader)
            if (taskViewClass == null) {
                return
            }
        }

        // Hook TaskView lifecycle directly (zero tree walking overhead)
        hookTaskViewLifecycle(taskViewClass, handler, prefs)

        // Hook RecentsView stack changes (throttled)
        for (className in RECENTS_VIEW_CLASSES) {
            val recentsClass = findClassSafe(classLoader, className) ?: continue
            hookRecentsViewLifecycle(recentsClass, taskViewClass, handler, prefs)
            break
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    //  HOOK: TaskView lifecycle (Lightweight direct binding)
    // ═══════════════════════════════════════════════════════════════════

    private fun hookTaskViewLifecycle(
        taskViewClass: Class<*>,
        handler: Handler,
        prefs: XSharedPreferences
    ) {
        // Hook primary task binding methods
        val bindMethods = listOf("bind", "setAndBindTask", "onTaskBound", "setTask")
        for (method in taskViewClass.declaredMethods) {
            if (method.name in bindMethods && method.parameterTypes.size <= 3) {
                try {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val view = param.thisObject as? View ?: return
                            handler.post { injectRAMBadge(view, prefs) }
                        }
                    })
                } catch (_: Throwable) {}
            }
        }

        // Hook onFinishInflate as one-time setup
        try {
            XposedHelpers.findAndHookMethod(
                taskViewClass, "onFinishInflate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val view = param.thisObject as? View ?: return
                        handler.postDelayed({ injectRAMBadge(view, prefs) }, 60L)
                    }
                }
            )
        } catch (_: Throwable) {}
    }

    private fun hookRecentsViewLifecycle(
        recentsViewClass: Class<*>,
        taskViewClass: Class<*>,
        handler: Handler,
        prefs: XSharedPreferences
    ) {
        val stackMethods = listOf("onTaskStackChanged", "loadTasks", "onTasksLoaded")
        for (method in recentsViewClass.declaredMethods) {
            if (method.name in stackMethods && method.parameterTypes.isEmpty()) {
                try {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val root = param.thisObject as? ViewGroup ?: return
                            handler.postDelayed({
                                for (i in 0 until root.childCount) {
                                    val child = root.getChildAt(i) ?: continue
                                    if (taskViewClass.isInstance(child)) {
                                        injectRAMBadge(child, prefs)
                                    }
                                }
                            }, 150L)
                        }
                    })
                } catch (_: Throwable) {}
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    //  CORE: Inject / Update RAM Badge
    // ═══════════════════════════════════════════════════════════════════

    private fun injectRAMBadge(
        view: View,
        prefs: XSharedPreferences
    ) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastPrefsReload > 1500L) {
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

            // Check cache for instantaneous 0ms display
            val cached = ramCache[packageName]
            if (cached != null && (now - cached.second) < CACHE_TTL_MS) {
                applyBadgeToView(view, context, cached.first, prefs)
                return
            }

            if (cached != null && cached.first > 0) {
                applyBadgeToView(view, context, cached.first, prefs)
            }

            // Query memory in background thread with minimum CPU priority
            bgWorker.execute {
                val ramMB = queryRAM(context, packageName)
                if (ramMB > 0) {
                    ramCache[packageName] = Pair(ramMB, System.currentTimeMillis())

                    // Prune cache if it exceeds 30 apps
                    if (ramCache.size > 30) {
                        val oldest = ramCache.entries.minByOrNull { it.value.second }?.key
                        if (oldest != null) ramCache.remove(oldest)
                    }

                    view.post {
                        val currentPkg = resolvePackageName(view)
                        if (currentPkg == packageName) {
                            applyBadgeToView(view, context, ramMB, prefs)
                        }
                    }
                }
            }
        } catch (_: Throwable) {}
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
    //  RESOLVE: Fast Package Name Resolution
    // ═══════════════════════════════════════════════════════════════════

    private fun resolvePackageName(taskView: Any): String? {
        // Fast-path: getTask() -> getTopComponent() / key.baseIntent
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

        // Fallback: mTask field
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

        // Fallback: task field
        try {
            val task = XposedHelpers.getObjectField(taskView, "task")
            if (task != null) {
                val key = XposedHelpers.getObjectField(task, "key")
                val comp = XposedHelpers.getObjectField(key, "component")
                if (comp != null) return XposedHelpers.callMethod(comp, "getPackageName") as? String
            }
        } catch (_: Throwable) {}

        // Fallback: getFirstTask()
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

        return null
    }

    // ═══════════════════════════════════════════════════════════════════
    //  QUERY: Accurate Single-Call Process Memory Query
    // ═══════════════════════════════════════════════════════════════════

    private fun queryRAM(context: Context, packageName: String): Int {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0
            val procs = am.runningAppProcesses ?: return 0
            val pids = procs
                .filter { it.pkgList?.contains(packageName) == true || it.processName == packageName }
                .map { it.pid }
                .distinct()

            if (pids.isEmpty()) return 0

            val memInfos = am.getProcessMemoryInfo(pids.toIntArray()) ?: return 0
            var totalPssKB = 0
            for (info in memInfos) {
                totalPssKB += info.totalPss
            }
            if (totalPssKB <= 0) 0 else maxOf(totalPssKB / 1024, 1)
        } catch (_: Throwable) {
            0
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    //  UI: Efficient Badge Rendering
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
            val formatted = formatRAM(ramMB)
            if (tv.text != formatted) {
                tv.text = formatted
            }
            if (prefs.getBoolean("badge_color_coded", true)) {
                tv.setTextColor(ramColor(ramMB))
            }
        } catch (_: Throwable) {}
    }

    private fun formatRAM(mb: Int): String {
        return if (mb >= 1024) String.format(java.util.Locale.US, "%.1f GB", mb / 1024f) else "$mb MB"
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

    private fun findClassSafe(loader: ClassLoader, name: String): Class<*>? =
        try { XposedHelpers.findClass(name, loader) } catch (_: Throwable) { null }

    private fun scanForTaskView(classLoader: ClassLoader): Class<*>? {
        for (rvClass in RECENTS_VIEW_CLASSES) {
            val rv = findClassSafe(classLoader, rvClass) ?: continue
            for (m in rv.methods) {
                if (m.name == "getTaskViewAt" && m.returnType.simpleName == "TaskView") {
                    return m.returnType
                }
                if (m.name == "getPageAt" && m.returnType.simpleName == "TaskView") {
                    return m.returnType
                }
            }
        }
        return null
    }
}

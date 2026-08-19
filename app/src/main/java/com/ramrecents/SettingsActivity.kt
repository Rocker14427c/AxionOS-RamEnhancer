package com.ramrecents

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.preference.ListPreference
import android.preference.Preference
import android.preference.PreferenceActivity
import android.preference.PreferenceFragment
import android.preference.SwitchPreference
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.Executors

class SettingsActivity : PreferenceActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fragmentManager.beginTransaction()
            .replace(android.R.id.content, PrefsFragment())
            .commit()
        title = "RAM Recents Settings"
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_settings, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_restart_launcher -> {
                restartLauncher()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun restartLauncher() {
        Toast.makeText(this, getString(R.string.restarting_launcher), Toast.LENGTH_SHORT).show()

        executor.execute {
            val launcherPackages = listOf(
                "com.android.launcher3",
                "com.google.android.apps.nexuslauncher",
                "com.android.launcher",
                "com.android.quickstep",
                "com.miui.home",
                "com.sec.android.app.launcher"
            )

            var rootSuccess = false
            try {
                val process = Runtime.getRuntime().exec("su")
                DataOutputStream(process.outputStream).use { os ->
                    for (pkg in launcherPackages) {
                        os.writeBytes("pkill -f -9 $pkg\n")
                        os.writeBytes("am force-stop $pkg\n")
                    }
                    os.writeBytes("exit\n")
                    os.flush()
                }
                val exitCode = process.waitFor()
                if (exitCode == 0) {
                    rootSuccess = true
                }
            } catch (_: Exception) {
                rootSuccess = false
            }

            // Fallback for non-root / direct kill
            if (!rootSuccess) {
                try {
                    val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                    for (pkg in launcherPackages) {
                        am?.killBackgroundProcesses(pkg)
                    }
                } catch (_: Exception) {}
            }

            mainHandler.post {
                Toast.makeText(
                    this@SettingsActivity,
                    if (rootSuccess) getString(R.string.launcher_restarted) else getString(R.string.launcher_restarted),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        fixPreferencesPermissions(this)
    }

    class PrefsFragment : PreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener {

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            preferenceManager.sharedPreferencesName = PREFS_NAME
            addPreferencesFromResource(R.xml.preferences)

            initHideFromLauncherPreference()
            initListPreferenceSummaries()
        }

        override fun onResume() {
            super.onResume()
            preferenceManager.sharedPreferences.registerOnSharedPreferenceChangeListener(this)
        }

        override fun onPause() {
            super.onPause()
            preferenceManager.sharedPreferences.unregisterOnSharedPreferenceChangeListener(this)
            activity?.let { fixPreferencesPermissions(it) }
        }

        override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
            activity?.let { fixPreferencesPermissions(it) }

            when (key) {
                "hide_from_launcher" -> {
                    val hide = prefs.getBoolean(key, false)
                    updateLauncherIconVisibility(hide)
                }
                "badge_position", "badge_text_size", "badge_bg_opacity" -> {
                    findPreference(key)?.let { pref ->
                        if (pref is ListPreference) {
                            pref.summary = pref.entry
                        }
                    }
                }
            }
        }

        private fun initHideFromLauncherPreference() {
            val hidePref = findPreference("hide_from_launcher") as? SwitchPreference ?: return
            val activity = activity ?: return

            val aliasComponent = ComponentName(activity, "com.ramrecents.SettingsLauncherAlias")
            val componentState = activity.packageManager.getComponentEnabledSetting(aliasComponent)
            val isHidden = componentState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED

            hidePref.isChecked = isHidden
        }

        private fun updateLauncherIconVisibility(hide: Boolean) {
            val activity = activity ?: return
            val aliasComponent = ComponentName(activity, "com.ramrecents.SettingsLauncherAlias")
            val newState = if (hide) {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            }

            try {
                activity.packageManager.setComponentEnabledSetting(
                    aliasComponent,
                    newState,
                    PackageManager.DONT_KILL_APP
                )
            } catch (_: Exception) {}
        }

        private fun initListPreferenceSummaries() {
            val keys = listOf("badge_position", "badge_text_size", "badge_bg_opacity")
            for (key in keys) {
                (findPreference(key) as? ListPreference)?.let { pref ->
                    pref.summary = pref.entry
                }
            }
        }
    }

    companion object {
        const val PREFS_NAME = "ram_recents_prefs"

        /**
         * Ensures that the shared preferences file is readable by com.android.launcher3
         */
        fun fixPreferencesPermissions(context: Context) {
            try {
                val dataDir = context.filesDir.parentFile ?: return
                val sharedPrefsDir = File(dataDir, "shared_prefs")
                if (sharedPrefsDir.exists()) {
                    sharedPrefsDir.setReadable(true, false)
                    sharedPrefsDir.setExecutable(true, false)
                }
                val prefsFile = File(sharedPrefsDir, "$PREFS_NAME.xml")
                if (prefsFile.exists()) {
                    prefsFile.setReadable(true, false)
                }
            } catch (_: Throwable) {}
        }
    }
}

package com.ramrecents

import android.os.Bundle
import android.preference.PreferenceActivity
import android.preference.PreferenceFragment

class SettingsActivity : PreferenceActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fragmentManager.beginTransaction()
            .replace(android.R.id.content, PrefsFragment())
            .commit()
        title = "RAM Recents Settings"
    }

    class PrefsFragment : PreferenceFragment() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            // Use the module's own SharedPreferences
            preferenceManager.sharedPreferencesName = "ram_recents_prefs"
            addPreferencesFromResource(R.xml.preferences)
        }
    }
}

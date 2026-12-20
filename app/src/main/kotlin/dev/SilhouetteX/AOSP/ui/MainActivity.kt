package dev.SilhouetteX.AOSP.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import dev.SilhouetteX.AOSP.Prefs
import dev.SilhouetteX.AOSP.R

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val toolbar = MaterialToolbar(this).apply {
            title = getString(R.string.app_name)
            subtitle = "Android 12–17 Xposed Module"
        }
        root.addView(toolbar)

        val statusBanner = TextView(this).apply {
            text = if (isWorldReadableSupported()) {
                "LSPosed preferences bridge active. Restart SystemUI or Launcher after toggling."
            } else {
                "Enable SilhouetteX in LSPosed so toggle changes apply to SystemUI and Launcher."
            }
            setPadding(40, 12, 40, 12)
            textSize = 12.5f
        }
        root.addView(statusBanner)

        val fragmentContainer = android.widget.FrameLayout(this).apply {
            id = android.view.View.generateViewId()
        }
        root.addView(
            fragmentContainer,
            LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        val restartRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(32, 16, 32, 32)
        }
        val restartSystemUi = MaterialButton(this).apply {
            text = getString(R.string.restart_systemui)
            setOnClickListener { runShell("pkill -f com.android.systemui") }
        }
        val restartLauncher = MaterialButton(this).apply {
            text = getString(R.string.restart_launcher)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = 24
            }
            setOnClickListener {
                runShell("am force-stop com.android.launcher3; am force-stop com.google.android.apps.nexuslauncher")
            }
        }
        restartRow.addView(restartSystemUi)
        restartRow.addView(restartLauncher)
        root.addView(restartRow)

        setContentView(root)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(fragmentContainer.id, SettingsFragment())
                .commit()
        }
    }

    @SuppressLint("WorldReadableFiles")
    private fun isWorldReadableSupported(): Boolean {
        return try {
            @Suppress("DEPRECATION")
            getSharedPreferences(Prefs.PREFS_NAME, MODE_WORLD_READABLE)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun runShell(cmd: String) {
        try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            Toast.makeText(this, "Restarting target process…", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(this, "Root shell unavailable — reboot manually.", Toast.LENGTH_LONG).show()
        }
    }

    class SettingsFragment : PreferenceFragmentCompat() {
        @SuppressLint("WorldReadableFiles")
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.sharedPreferencesName = Prefs.PREFS_NAME
            try {
                @Suppress("DEPRECATION")
                preferenceManager.sharedPreferencesMode = MODE_WORLD_READABLE
            } catch (_: SecurityException) {
                // LSPosed hooks MODE_WORLD_READABLE when xposedsharedprefs=true
            }
            setPreferencesFromResource(R.xml.module_prefs, rootKey)
        }
    }
}

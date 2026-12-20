package io.StatusCraft.AOSP.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import io.StatusCraft.AOSP.R

class MainActivity : AppCompatActivity() {

    companion object {
        // Duplicated here intentionally so the launcher UI never loads compileOnly Xposed classes
        const val PREFS_NAME = "io.StatusCraft.AOSP_preferences"

        @SuppressLint("WorldReadableFiles")
        fun isWorldReadableSupported(context: Context): Boolean {
            return try {
                @Suppress("DEPRECATION")
                context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Keep toolbar and bottom button clear of system bars on Android 15+ edge-to-edge
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val toolbar = MaterialToolbar(this).apply {
            title = getString(R.string.app_name)
            subtitle = "Android 12–17 SystemUI Tweaks"
        }
        root.addView(toolbar)

        val bridgeActive = isWorldReadableSupported(this)
        val statusBanner = TextView(this).apply {
            text = if (bridgeActive) {
                "LSPosed preferences bridge active. Restart SystemUI after changing toggles."
            } else {
                "Enable StatusCraft in LSPosed (scope: com.android.systemui) and reboot so toggles apply."
            }
            setPadding(40, 12, 40, 12)
            textSize = 12.5f
        }
        root.addView(statusBanner)

        val fragmentContainer = FrameLayout(this).apply {
            id = View.generateViewId()
        }
        root.addView(
            fragmentContainer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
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
        restartRow.addView(restartSystemUi)
        root.addView(restartRow)

        setContentView(root)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(fragmentContainer.id, SettingsFragment())
                .commit()
        }
    }

    private fun runShell(cmd: String) {
        try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            Toast.makeText(this, "Restarting SystemUI…", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(this, "Root shell unavailable — reboot manually.", Toast.LENGTH_LONG).show()
        }
    }

    class SettingsFragment : PreferenceFragmentCompat() {
        @SuppressLint("WorldReadableFiles")
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.sharedPreferencesName = PREFS_NAME
            val worldReadable = isWorldReadableSupported(requireContext())
            @Suppress("DEPRECATION")
            preferenceManager.sharedPreferencesMode =
                if (worldReadable) Context.MODE_WORLD_READABLE else Context.MODE_PRIVATE

            try {
                setPreferencesFromResource(R.xml.module_prefs, rootKey)
            } catch (_: SecurityException) {
                // Lazy MODE_WORLD_READABLE failure — retry cleanly with MODE_PRIVATE
                preferenceManager.sharedPreferencesMode = Context.MODE_PRIVATE
                setPreferencesFromResource(R.xml.module_prefs, rootKey)
            }
        }
    }
}

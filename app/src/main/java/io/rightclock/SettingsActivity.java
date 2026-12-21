package io.rightclock;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Lightweight configuration UI launchable from the app drawer or directly inside
 * LSPosed Manager (via MODULE_SETTINGS intent filter).
 */
public class SettingsActivity extends Activity {

    private SharedPreferences mPrefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mPrefs = openWorldReadablePrefs();

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        addHeading(root, "Status Bar Clock");
        addSwitch(root, "Move clock to right side", ModuleConfig.KEY_ENABLE_RIGHT_CLOCK,
                ModuleConfig.DEFAULT_ENABLE_RIGHT_CLOCK);

        addLabel(root, "Placement");
        addPlacementSelector(root);

        addSeekBar(root, "Start padding (dp)", ModuleConfig.KEY_CLOCK_START_PADDING_DP,
                ModuleConfig.DEFAULT_CLOCK_START_PADDING_DP, 24);
        addSeekBar(root, "End padding (dp)", ModuleConfig.KEY_CLOCK_END_PADDING_DP,
                ModuleConfig.DEFAULT_CLOCK_END_PADDING_DP, 16);
        addSwitch(root, "Keep safe corner/cutout margin", ModuleConfig.KEY_RESPECT_CUTOUT,
                ModuleConfig.DEFAULT_RESPECT_CUTOUT);

        addHeading(root, "Quick Settings Seconds");
        addSwitch(root, "Show seconds in pulled-down QS panel", ModuleConfig.KEY_ENABLE_QS_SECONDS,
                ModuleConfig.DEFAULT_ENABLE_QS_SECONDS);
        addSwitch(root, "Tick only while shade is expanded", ModuleConfig.KEY_QS_SECONDS_EXPANDED_ONLY,
                ModuleConfig.DEFAULT_QS_SECONDS_EXPANDED_ONLY);
        addSwitch(root, "Show seconds on status bar clock too", ModuleConfig.KEY_STATUS_BAR_SECONDS_TOO,
                ModuleConfig.DEFAULT_STATUS_BAR_SECONDS_TOO);
        addSwitch(root, "Append AM/PM (12-hour mode)", ModuleConfig.KEY_SHOW_AM_PM,
                ModuleConfig.DEFAULT_SHOW_AM_PM);

        addLabel(root, "Time Format");
        addFormatSelector(root);

        addHeading(root, "Diagnostics");
        addSwitch(root, "Write hook logs to LSPosed", ModuleConfig.KEY_DEBUG_LOGS,
                ModuleConfig.DEFAULT_DEBUG_LOGS);

        TextView note = new TextView(this);
        note.setText("Changes to status bar clock placement require restarting System UI or rebooting the device.");
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        note.setPadding(0, dp(20), 0, dp(12));
        note.setAlpha(0.75f);
        root.addView(note);

        Button restartBtn = new Button(this);
        restartBtn.setText("Restart System UI");
        restartBtn.setAllCaps(false);
        restartBtn.setTextColor(Color.WHITE);
        restartBtn.setBackgroundColor(Color.parseColor("#1A73E8"));
        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        btnParams.topMargin = dp(4);
        btnParams.bottomMargin = dp(16);
        restartBtn.setOnClickListener(v -> restartSystemUi(restartBtn));
        root.addView(restartBtn, btnParams);

        setContentView(scroll);
    }

    private void restartSystemUi(Button button) {
        button.setEnabled(false);
        button.setText("Restarting System UI...");
        new Thread(() -> {
            boolean success = false;
            String errorDetail = null;
            try {
                // Works on Magisk, KernelSU, and APatch environments.
                Process p = Runtime.getRuntime().exec(
                        new String[]{"su", "-c", "pkill -f com.android.systemui || killall com.android.systemui"});
                int exitCode = p.waitFor();
                success = (exitCode == 0);
                if (!success) {
                    errorDetail = "Exit code " + exitCode;
                }
            } catch (Throwable t) {
                errorDetail = t.getMessage();
            }

            final boolean ok = success;
            final String err = errorDetail;
            runOnUiThread(() -> {
                button.setEnabled(true);
                button.setText("Restart System UI");
                if (ok) {
                    Toast.makeText(this, "System UI restarted.", Toast.LENGTH_SHORT).show();
                } else {
                    String msg = "Could not restart System UI (root required"
                            + (err != null ? ": " + err : "")
                            + "). Reboot to apply changes.";
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    @SuppressWarnings("deprecation")
    private SharedPreferences openWorldReadablePrefs() {
        try {
            // LSPosed intercepts MODE_WORLD_READABLE when xposedsharedprefs=true is set.
            return getSharedPreferences(ModuleConfig.PREFS_NAME, Context.MODE_WORLD_READABLE);
        } catch (SecurityException e) {
            Toast.makeText(this, "Enable this module in LSPosed to save live preferences.", Toast.LENGTH_LONG).show();
            return getSharedPreferences(ModuleConfig.PREFS_NAME, Context.MODE_PRIVATE);
        }
    }

    private void addHeading(LinearLayout parent, String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
        tv.setPadding(0, dp(16), 0, dp(8));
        parent.addView(tv);
    }

    private void addLabel(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setPadding(0, dp(10), 0, dp(4));
        tv.setAlpha(0.8f);
        parent.addView(tv);
    }

    private void addSwitch(LinearLayout parent, String label, String key, boolean defVal) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setChecked(mPrefs.getBoolean(key, defVal));
        sw.setPadding(0, dp(8), 0, dp(8));
        sw.setOnCheckedChangeListener((buttonView, isChecked) ->
                mPrefs.edit().putBoolean(key, isChecked).apply());
        parent.addView(sw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void addSeekBar(LinearLayout parent, String label, String key, int defVal, int max) {
        int current = mPrefs.getInt(key, defVal);
        TextView caption = new TextView(this);
        caption.setText(label + ": " + current + " dp");
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        caption.setPadding(0, dp(8), 0, dp(2));
        parent.addView(caption);

        SeekBar bar = new SeekBar(this);
        bar.setMax(max);
        bar.setProgress(current);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                caption.setText(label + ": " + progress + " dp");
                mPrefs.edit().putInt(key, progress).apply();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) { }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        parent.addView(bar);
    }

    private void addPlacementSelector(LinearLayout parent) {
        RadioGroup group = new RadioGroup(this);
        String current = mPrefs.getString(ModuleConfig.KEY_CLOCK_PLACEMENT, ModuleConfig.DEFAULT_CLOCK_PLACEMENT);

        addRadio(group, "Far right (after battery)", ModuleConfig.PLACEMENT_RIGHT_OF_BATTERY, current);
        addRadio(group, "Left of battery", ModuleConfig.PLACEMENT_LEFT_OF_BATTERY, current);
        addRadio(group, "Left of system icons", ModuleConfig.PLACEMENT_STATUS_BAR_END, current);

        group.setOnCheckedChangeListener((g, checkedId) -> {
            RadioButton selected = g.findViewById(checkedId);
            if (selected != null && selected.getTag() instanceof String) {
                mPrefs.edit().putString(ModuleConfig.KEY_CLOCK_PLACEMENT, (String) selected.getTag()).apply();
            }
        });
        parent.addView(group);
    }

    private void addFormatSelector(LinearLayout parent) {
        RadioGroup group = new RadioGroup(this);
        String current = mPrefs.getString(ModuleConfig.KEY_TIME_FORMAT, ModuleConfig.DEFAULT_TIME_FORMAT);

        addRadio(group, "Follow system (12/24h)", ModuleConfig.FORMAT_SYSTEM, current);
        addRadio(group, "Force 12-hour", ModuleConfig.FORMAT_12H, current);
        addRadio(group, "Force 24-hour", ModuleConfig.FORMAT_24H, current);

        group.setOnCheckedChangeListener((g, checkedId) -> {
            RadioButton selected = g.findViewById(checkedId);
            if (selected != null && selected.getTag() instanceof String) {
                mPrefs.edit().putString(ModuleConfig.KEY_TIME_FORMAT, (String) selected.getTag()).apply();
            }
        });
        parent.addView(group);
    }

    private void addRadio(RadioGroup group, String label, String value, String current) {
        RadioButton rb = new RadioButton(this);
        rb.setText(label);
        rb.setTag(value);
        rb.setChecked(value.equals(current));
        group.addView(rb);
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}

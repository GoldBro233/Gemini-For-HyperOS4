package io.github.fulu2778.geminimi.ui;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import io.github.fulu2778.geminimi.Constants;
import io.github.fulu2778.geminimi.ModuleConfig;
import io.github.fulu2778.geminimi.R;

import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.service.XposedService;

/**
 * Lightweight zero-dependency settings UI backed by libxposed API 102 RemotePreferences.
 */
public class SettingsActivity extends Activity implements XposedServiceBridge.Listener {

    private static final int STEP_LONG_PRESS_MS = 50;
    private static final int STEP_POWER_MENU_MS = 250;

    private TextView mStatusView;
    private Switch mPowerKeySwitch;
    private SeekBar mLongPressSeek;
    private TextView mLongPressValue;
    private SeekBar mPowerMenuSeek;
    private TextView mPowerMenuValue;
    private Switch mHapticSwitch;
    private Switch mCsSwitch;
    private Switch mSpoofSwitch;
    private Spinner mProfileSpinner;
    private Switch mVerboseSwitch;
    private Button mResetButton;

    private final List<View> mEditableControls = new ArrayList<>();
    private SharedPreferences mRemotePrefs;
    private boolean mBindingValues;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.app_name);
        setContentView(buildContentView());
        XposedServiceBridge.addListener(this);
    }

    @Override
    protected void onDestroy() {
        XposedServiceBridge.removeListener(this);
        super.onDestroy();
    }

    @Override
    public void onServiceChanged(final XposedService service) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) return;
                bindService(service);
            }
        });
    }

    private void bindService(XposedService service) {
        if (service == null) {
            mRemotePrefs = null;
            mStatusView.setText(R.string.status_inactive);
            setControlsEnabled(false);
            return;
        }
        try {
            mRemotePrefs = service.getRemotePreferences(Constants.PREFS_GROUP);
            String status = getString(
                    R.string.status_active,
                    service.getFrameworkName(),
                    service.getFrameworkVersion(),
                    service.getApiVersion());
            mStatusView.setText(status);
            setControlsEnabled(true);
            refreshControlsFromPrefs();
        } catch (Throwable t) {
            mRemotePrefs = null;
            mStatusView.setText(getString(R.string.status_prefs_error, String.valueOf(t.getMessage())));
            setControlsEnabled(false);
        }
    }

    private void setControlsEnabled(boolean enabled) {
        for (View v : mEditableControls) {
            v.setEnabled(enabled);
        }
    }

    private void refreshControlsFromPrefs() {
        if (mRemotePrefs == null) return;
        mBindingValues = true;
        try {
            boolean powerEnabled = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_POWER_KEY_ENABLED, ModuleConfig.DEFAULT_POWER_KEY_ENABLED);
            int longPressMs = ModuleConfig.clampLongPressMs(mRemotePrefs.getInt(
                    ModuleConfig.KEY_POWER_LONG_PRESS_MS, ModuleConfig.DEFAULT_POWER_LONG_PRESS_MS));
            int powerMenuMs = ModuleConfig.clampPowerMenuDelayMs(
                    mRemotePrefs.getInt(
                            ModuleConfig.KEY_POWER_MENU_DELAY_MS,
                            ModuleConfig.DEFAULT_POWER_MENU_DELAY_MS),
                    longPressMs);
            boolean haptic = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_HAPTIC_ENABLED, ModuleConfig.DEFAULT_HAPTIC_ENABLED);
            boolean csEnabled = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_CS_ENABLED, ModuleConfig.DEFAULT_CS_ENABLED);
            boolean spoofEnabled = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_SPOOF_ENABLED, ModuleConfig.DEFAULT_SPOOF_ENABLED);
            String profileId = mRemotePrefs.getString(
                    ModuleConfig.KEY_SPOOF_PROFILE, ModuleConfig.DEFAULT_SPOOF_PROFILE);
            boolean verbose = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_VERBOSE_LOGGING, ModuleConfig.DEFAULT_VERBOSE_LOGGING);

            mPowerKeySwitch.setChecked(powerEnabled);
            mLongPressSeek.setProgress((longPressMs - ModuleConfig.MIN_POWER_LONG_PRESS_MS) / STEP_LONG_PRESS_MS);
            mLongPressValue.setText(getString(R.string.value_ms, longPressMs));
            mPowerMenuSeek.setProgress((powerMenuMs - ModuleConfig.MIN_POWER_MENU_DELAY_MS) / STEP_POWER_MENU_MS);
            mPowerMenuValue.setText(getString(R.string.value_ms, powerMenuMs));
            mHapticSwitch.setChecked(haptic);
            mCsSwitch.setChecked(csEnabled);
            mSpoofSwitch.setChecked(spoofEnabled);
            mProfileSpinner.setSelection(ModuleConfig.profileIndex(profileId));
            mVerboseSwitch.setChecked(verbose);
        } finally {
            mBindingValues = false;
        }
    }

    private View buildContentView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mStatusView = new TextView(this);
        mStatusView.setTextSize(14f);
        mStatusView.setPadding(dp(12), dp(12), dp(12), dp(12));
        mStatusView.setText(R.string.status_inactive);
        root.addView(mStatusView, marginBottom(dp(12)));

        // Power Key section
        root.addView(makeSectionHeader(getString(R.string.section_power_key)));

        mPowerKeySwitch = makeSwitch(getString(R.string.pref_power_key_enabled),
                ModuleConfig.KEY_POWER_KEY_ENABLED);
        root.addView(mPowerKeySwitch, marginBottom(dp(8)));

        mLongPressValue = new TextView(this);
        mLongPressValue.setTextSize(13f);
        root.addView(makeSliderLabelRow(getString(R.string.pref_long_press_ms), mLongPressValue));
        mLongPressSeek = new SeekBar(this);
        mLongPressSeek.setMax(
                (ModuleConfig.MAX_POWER_LONG_PRESS_MS - ModuleConfig.MIN_POWER_LONG_PRESS_MS)
                        / STEP_LONG_PRESS_MS);
        mLongPressSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int ms = ModuleConfig.MIN_POWER_LONG_PRESS_MS + progress * STEP_LONG_PRESS_MS;
                mLongPressValue.setText(getString(R.string.value_ms, ms));
                if (fromUser && !mBindingValues && mRemotePrefs != null) {
                    int currentMenu = ModuleConfig.MIN_POWER_MENU_DELAY_MS
                            + mPowerMenuSeek.getProgress() * STEP_POWER_MENU_MS;
                    int clampedMenu = ModuleConfig.clampPowerMenuDelayMs(currentMenu, ms);
                    mRemotePrefs.edit()
                            .putInt(ModuleConfig.KEY_POWER_LONG_PRESS_MS, ms)
                            .putInt(ModuleConfig.KEY_POWER_MENU_DELAY_MS, clampedMenu)
                            .apply();
                    if (clampedMenu != currentMenu) {
                        mPowerMenuSeek.setProgress(
                                (clampedMenu - ModuleConfig.MIN_POWER_MENU_DELAY_MS)
                                        / STEP_POWER_MENU_MS);
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        mEditableControls.add(mLongPressSeek);
        root.addView(mLongPressSeek, marginBottom(dp(12)));

        mPowerMenuValue = new TextView(this);
        mPowerMenuValue.setTextSize(13f);
        root.addView(makeSliderLabelRow(getString(R.string.pref_power_menu_delay_ms), mPowerMenuValue));
        mPowerMenuSeek = new SeekBar(this);
        mPowerMenuSeek.setMax(
                (ModuleConfig.MAX_POWER_MENU_DELAY_MS - ModuleConfig.MIN_POWER_MENU_DELAY_MS)
                        / STEP_POWER_MENU_MS);
        mPowerMenuSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int longPressMs = ModuleConfig.MIN_POWER_LONG_PRESS_MS
                        + mLongPressSeek.getProgress() * STEP_LONG_PRESS_MS;
                int rawMs = ModuleConfig.MIN_POWER_MENU_DELAY_MS + progress * STEP_POWER_MENU_MS;
                int clamped = ModuleConfig.clampPowerMenuDelayMs(rawMs, longPressMs);
                mPowerMenuValue.setText(getString(R.string.value_ms, clamped));
                if (fromUser && !mBindingValues && mRemotePrefs != null) {
                    mRemotePrefs.edit().putInt(ModuleConfig.KEY_POWER_MENU_DELAY_MS, clamped).apply();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        mEditableControls.add(mPowerMenuSeek);
        root.addView(mPowerMenuSeek, marginBottom(dp(8)));

        mHapticSwitch = makeSwitch(getString(R.string.pref_haptic_enabled),
                ModuleConfig.KEY_HAPTIC_ENABLED);
        root.addView(mHapticSwitch, marginBottom(dp(16)));

        // Circle to Search section
        root.addView(makeSectionHeader(getString(R.string.section_circle_to_search)));

        mCsSwitch = makeSwitch(getString(R.string.pref_cs_enabled), ModuleConfig.KEY_CS_ENABLED);
        root.addView(mCsSwitch, marginBottom(dp(8)));

        mSpoofSwitch = makeSwitch(getString(R.string.pref_spoof_enabled),
                ModuleConfig.KEY_SPOOF_ENABLED);
        root.addView(mSpoofSwitch, marginBottom(dp(8)));

        TextView profileLabel = new TextView(this);
        profileLabel.setText(R.string.pref_spoof_profile);
        profileLabel.setTextSize(14f);
        root.addView(profileLabel, marginBottom(dp(4)));

        mProfileSpinner = new Spinner(this);
        List<String> profileLabels = new ArrayList<>();
        for (ModuleConfig.DeviceProfile p : ModuleConfig.DEVICE_PROFILES) {
            profileLabels.add(p.displayName);
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, profileLabels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mProfileSpinner.setAdapter(adapter);
        mProfileSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (mBindingValues || mRemotePrefs == null) return;
                if (position >= 0 && position < ModuleConfig.DEVICE_PROFILES.length) {
                    String selectedId = ModuleConfig.DEVICE_PROFILES[position].id;
                    mRemotePrefs.edit().putString(ModuleConfig.KEY_SPOOF_PROFILE, selectedId).apply();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        mEditableControls.add(mProfileSpinner);
        root.addView(mProfileSpinner, marginBottom(dp(4)));

        TextView spoofNote = new TextView(this);
        spoofNote.setText(R.string.note_spoof_restart);
        spoofNote.setTextSize(12f);
        root.addView(spoofNote, marginBottom(dp(16)));

        // Diagnostics section
        root.addView(makeSectionHeader(getString(R.string.section_diagnostics)));

        mVerboseSwitch = makeSwitch(getString(R.string.pref_verbose_logging),
                ModuleConfig.KEY_VERBOSE_LOGGING);
        root.addView(mVerboseSwitch, marginBottom(dp(16)));

        mResetButton = new Button(this);
        mResetButton.setText(R.string.action_reset_defaults);
        mResetButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mRemotePrefs == null) return;
                ModuleConfig.resetToDefaults(mRemotePrefs);
                refreshControlsFromPrefs();
                Toast.makeText(SettingsActivity.this, R.string.toast_reset_done, Toast.LENGTH_SHORT)
                        .show();
            }
        });
        mEditableControls.add(mResetButton);
        root.addView(mResetButton, marginBottom(dp(16)));

        setControlsEnabled(false);
        return scroll;
    }

    private TextView makeSectionHeader(String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(15f);
        tv.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lp = marginBottom(dp(8));
        lp.topMargin = dp(4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private Switch makeSwitch(String label, final String prefKey) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextSize(15f);
        sw.setPadding(0, dp(6), 0, dp(6));
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mBindingValues || mRemotePrefs == null) return;
            mRemotePrefs.edit().putBoolean(prefKey, isChecked).apply();
        });
        mEditableControls.add(sw);
        return sw;
    }

    private LinearLayout makeSliderLabelRow(String title, TextView valueView) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(this);
        label.setText(title);
        label.setTextSize(14f);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(label, leftLp);
        row.addView(valueView);
        return row;
    }

    private LinearLayout.LayoutParams marginBottom(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = px;
        return lp;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

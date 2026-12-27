package io.github.fulu2778.geminimi.ui;

import android.app.Activity;
import android.content.ComponentName;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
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

import io.github.fulu2778.geminimi.AssistBridgeClient;
import io.github.fulu2778.geminimi.Constants;
import io.github.fulu2778.geminimi.ModuleConfig;
import io.github.fulu2778.geminimi.R;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.service.HookedTarget;
import io.github.libxposed.service.HotReloadResult;
import io.github.libxposed.service.XposedService;

/**
 * Lightweight zero-dependency card settings UI backed by libxposed API 102 RemotePreferences,
 * featuring live self-check diagnostics, one-tap multi-process hot reload, and self-test triggers.
 */
public class SettingsActivity extends Activity implements XposedServiceBridge.Listener {

    private static final int STEP_LONG_PRESS_MS = 50;
    private static final int STEP_POWER_MENU_MS = 250;
    private static final int STEP_FLOATY_DELAY_MS = 10;
    private static final long HOT_RELOAD_TIMEOUT_MS = 3000L;
    private static final String LAUNCHER_ALIAS_CLASS =
            "io.github.fulu2778.geminimi.ui.SettingsLauncherAlias";

    private TextView mStatusView;
    private TextView mDiagView;
    private Button mHotReloadButton;
    private Button mTestGeminiButton;
    private Button mTestCsButton;

    private Switch mPowerKeySwitch;
    private Switch mAllowLockscreenSwitch;
    private SeekBar mLongPressSeek;
    private TextView mLongPressValue;
    private SeekBar mPowerMenuSeek;
    private TextView mPowerMenuValue;
    private Spinner mLaunchModeSpinner;
    private SeekBar mFloatyDelaySeek;
    private TextView mFloatyDelayValue;
    private Switch mHapticSwitch;

    private Switch mTakeoverAllSwitch;
    private Switch mTakeoverBtVoiceSwitch;
    private Switch mGuardXiaoAiKeysSwitch;
    private Switch mVisWarmupSwitch;

    private Switch mCsSwitch;
    private Switch mSpoofSwitch;
    private Spinner mProfileSpinner;
    private Switch mPixelFeaturesSwitch;

    private Switch mHideIconSwitch;
    private Switch mVerboseSwitch;
    private Button mResetButton;

    private final List<View> mRemoteControls = new ArrayList<>();
    private XposedService mService;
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
    protected void onResume() {
        super.onResume();
        refreshLocalControls();
        refreshDiagnostics();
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
        mService = service;
        if (service == null) {
            mRemotePrefs = null;
            mStatusView.setText(R.string.status_inactive);
            setRemoteControlsEnabled(false);
            refreshDiagnostics();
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
            setRemoteControlsEnabled(true);
            refreshControlsFromPrefs();
            refreshDiagnostics();
        } catch (Throwable t) {
            mRemotePrefs = null;
            mStatusView.setText(getString(R.string.status_prefs_error, String.valueOf(t.getMessage())));
            setRemoteControlsEnabled(false);
            refreshDiagnostics();
        }
    }

    private void setRemoteControlsEnabled(boolean enabled) {
        for (View v : mRemoteControls) {
            v.setEnabled(enabled);
        }
        if (enabled) {
            updateFloatyDelayEnabledState();
        }
    }

    private void updateFloatyDelayEnabledState() {
        boolean isVisOnly = mLaunchModeSpinner.getSelectedItemPosition() == 1;
        mFloatyDelaySeek.setEnabled(mRemotePrefs != null && !isVisOnly);
    }

    private void refreshLocalControls() {
        mBindingValues = true;
        try {
            mHideIconSwitch.setChecked(isLauncherIconHidden());
        } finally {
            mBindingValues = false;
        }
    }

    private void refreshDiagnostics() {
        List<String> lines = new ArrayList<>();

        if (mService != null) {
            try {
                List<String> scope = mService.getScope();
                Set<String> scopeSet = scope != null ? new HashSet<>(scope) : new HashSet<>();
                List<String> missing = new ArrayList<>();
                for (String req : Constants.REQUIRED_SCOPE) {
                    if (!scopeSet.contains(req)) {
                        missing.add(req);
                    }
                }
                if (missing.isEmpty()) {
                    lines.add(getString(R.string.diag_scope_ok,
                            Constants.REQUIRED_SCOPE.length, Constants.REQUIRED_SCOPE.length));
                } else {
                    lines.add(getString(R.string.diag_scope_missing, joinList(missing)));
                }
            } catch (Throwable ignored) {
            }
            try {
                List<HookedTarget> targets = mService.getRunningTargets();
                int count = targets != null ? targets.size() : 0;
                lines.add(getString(R.string.diag_targets, count));
            } catch (Throwable ignored) {
            }
        }

        try {
            String vis = Settings.Secure.getString(
                    getContentResolver(), Constants.SECURE_VOICE_INTERACT);
            if (Constants.GSB_ASSIST_SERVICE.equals(vis)) {
                lines.add(getString(R.string.diag_assistant_google));
            } else {
                lines.add(getString(R.string.diag_assistant_other, vis == null ? "null" : vis));
            }
        } catch (Throwable ignored) {
        }

        try {
            PackageInfo pi = getPackageManager().getPackageInfo(Constants.GSB_PKG, 0);
            lines.add(getString(R.string.diag_gsa_installed,
                    pi.versionName != null ? pi.versionName : String.valueOf(pi.getLongVersionCode())));
        } catch (Throwable ignored) {
            lines.add(getString(R.string.diag_gsa_missing));
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }
        mDiagView.setText(sb.toString());
    }

    private void refreshControlsFromPrefs() {
        if (mRemotePrefs == null) return;
        mBindingValues = true;
        try {
            boolean powerEnabled = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_POWER_KEY_ENABLED, ModuleConfig.DEFAULT_POWER_KEY_ENABLED);
            boolean allowLockscreen = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_ALLOW_LOCKSCREEN, ModuleConfig.DEFAULT_ALLOW_LOCKSCREEN);
            int longPressMs = ModuleConfig.clampLongPressMs(mRemotePrefs.getInt(
                    ModuleConfig.KEY_POWER_LONG_PRESS_MS, ModuleConfig.DEFAULT_POWER_LONG_PRESS_MS));
            int powerMenuMs = ModuleConfig.clampPowerMenuDelayMs(
                    mRemotePrefs.getInt(
                            ModuleConfig.KEY_POWER_MENU_DELAY_MS,
                            ModuleConfig.DEFAULT_POWER_MENU_DELAY_MS),
                    longPressMs);
            String launchMode = ModuleConfig.normalizeLaunchMode(mRemotePrefs.getString(
                    ModuleConfig.KEY_FLOATY_LAUNCH_MODE, ModuleConfig.DEFAULT_FLOATY_LAUNCH_MODE));
            int floatyDelayMs = ModuleConfig.clampFloatyDelayMs(mRemotePrefs.getInt(
                    ModuleConfig.KEY_FLOATY_DELAY_MS, ModuleConfig.DEFAULT_FLOATY_DELAY_MS));
            boolean haptic = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_HAPTIC_ENABLED, ModuleConfig.DEFAULT_HAPTIC_ENABLED);

            boolean takeoverAll = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_TAKEOVER_ALL_SHORTCUTS,
                    ModuleConfig.DEFAULT_TAKEOVER_ALL_SHORTCUTS);
            boolean takeoverBtVoice = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_TAKEOVER_BT_VOICE, ModuleConfig.DEFAULT_TAKEOVER_BT_VOICE);
            boolean guardXiaoAiKeys = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_GUARD_XIAOAI_SYSTEM_KEYS,
                    ModuleConfig.DEFAULT_GUARD_XIAOAI_SYSTEM_KEYS);
            boolean visWarmup = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_VIS_WARMUP_ENABLED, ModuleConfig.DEFAULT_VIS_WARMUP_ENABLED);

            boolean csEnabled = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_CS_ENABLED, ModuleConfig.DEFAULT_CS_ENABLED);
            boolean spoofEnabled = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_SPOOF_ENABLED, ModuleConfig.DEFAULT_SPOOF_ENABLED);
            String profileId = mRemotePrefs.getString(
                    ModuleConfig.KEY_SPOOF_PROFILE, ModuleConfig.DEFAULT_SPOOF_PROFILE);
            boolean pixelFeatures = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_PIXEL_FEATURES_ENABLED,
                    ModuleConfig.DEFAULT_PIXEL_FEATURES_ENABLED);

            boolean verbose = mRemotePrefs.getBoolean(
                    ModuleConfig.KEY_VERBOSE_LOGGING, ModuleConfig.DEFAULT_VERBOSE_LOGGING);

            mPowerKeySwitch.setChecked(powerEnabled);
            mAllowLockscreenSwitch.setChecked(allowLockscreen);
            mLongPressSeek.setProgress(
                    (longPressMs - ModuleConfig.MIN_POWER_LONG_PRESS_MS) / STEP_LONG_PRESS_MS);
            mLongPressValue.setText(getString(R.string.value_ms, longPressMs));
            mPowerMenuSeek.setProgress(
                    (powerMenuMs - ModuleConfig.MIN_POWER_MENU_DELAY_MS) / STEP_POWER_MENU_MS);
            mPowerMenuValue.setText(getString(R.string.value_ms, powerMenuMs));
            mLaunchModeSpinner.setSelection(
                    ModuleConfig.LAUNCH_MODE_VIS_ONLY.equals(launchMode) ? 1 : 0);
            mFloatyDelaySeek.setProgress(
                    (floatyDelayMs - ModuleConfig.MIN_FLOATY_DELAY_MS) / STEP_FLOATY_DELAY_MS);
            mFloatyDelayValue.setText(getString(R.string.value_ms, floatyDelayMs));
            mHapticSwitch.setChecked(haptic);

            mTakeoverAllSwitch.setChecked(takeoverAll);
            mTakeoverBtVoiceSwitch.setChecked(takeoverBtVoice);
            mGuardXiaoAiKeysSwitch.setChecked(guardXiaoAiKeys);
            mVisWarmupSwitch.setChecked(visWarmup);

            mCsSwitch.setChecked(csEnabled);
            mSpoofSwitch.setChecked(spoofEnabled);
            mProfileSpinner.setSelection(ModuleConfig.profileIndex(profileId));
            mPixelFeaturesSwitch.setChecked(pixelFeatures);

            mVerboseSwitch.setChecked(verbose);
        } finally {
            mBindingValues = false;
            updateFloatyDelayEnabledState();
        }
    }

    private void triggerHotReloadAll() {
        if (mService == null) return;
        try {
            List<HookedTarget> targets = mService.getRunningTargets();
            if (targets == null || targets.isEmpty()) {
                Toast.makeText(this, R.string.toast_hot_reload_none, Toast.LENGTH_SHORT).show();
                return;
            }
            mHotReloadButton.setEnabled(false);
            final int total = targets.size();
            final AtomicInteger completed = new AtomicInteger(0);
            final AtomicInteger succeeded = new AtomicInteger(0);
            final AtomicBoolean finished = new AtomicBoolean(false);
            final Handler mainHandler = new Handler(Looper.getMainLooper());

            final Runnable finishAction = new Runnable() {
                @Override
                public void run() {
                    if (!finished.compareAndSet(false, true)) return;
                    if (isFinishing() || isDestroyed()) return;
                    mHotReloadButton.setEnabled(mRemotePrefs != null);
                    refreshDiagnostics();
                    int done = completed.get();
                    int ok = succeeded.get();
                    if (done < total) {
                        Toast.makeText(
                                SettingsActivity.this,
                                getString(R.string.toast_hot_reload_partial,
                                        ok, total, total - done),
                                Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(
                                SettingsActivity.this,
                                getString(R.string.toast_hot_reload_result, ok, total),
                                Toast.LENGTH_SHORT).show();
                    }
                }
            };
            mainHandler.postDelayed(finishAction, HOT_RELOAD_TIMEOUT_MS);

            for (HookedTarget target : targets) {
                mService.hotReloadModule(target, null, new XposedService.HotReloadCallback() {
                    @Override
                    public void onHotReloadResult(HookedTarget t, HotReloadResult result) {
                        if (result != null && result.status() == HotReloadResult.Status.SUCCEEDED) {
                            succeeded.incrementAndGet();
                        }
                        if (completed.incrementAndGet() >= total) {
                            mainHandler.removeCallbacks(finishAction);
                            runOnUiThread(finishAction);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            mHotReloadButton.setEnabled(mRemotePrefs != null);
            Toast.makeText(this, getString(R.string.toast_test_failed, String.valueOf(t)),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void triggerSelfTest(final boolean circleToSearch) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    int action = circleToSearch
                            ? AssistBridgeClient.SELF_TEST_CIRCLE_TO_SEARCH
                            : AssistBridgeClient.SELF_TEST_GEMINI;
                    boolean ok = AssistBridgeClient.invokeSelfTestViaBinder(action);
                    if (!ok) {
                        showToastOnUi(getString(R.string.toast_test_failed, "returned false"));
                    }
                } catch (Throwable t) {
                    showToastOnUi(getString(R.string.toast_test_failed, String.valueOf(t.getMessage())));
                }
            }
        }, "GeminiMi-SelfTest").start();
    }

    private void showToastOnUi(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(SettingsActivity.this, text, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private boolean isLauncherIconHidden() {
        try {
            ComponentName cn = new ComponentName(this, LAUNCHER_ALIAS_CLASS);
            int state = getPackageManager().getComponentEnabledSetting(cn);
            return state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void setLauncherIconHidden(boolean hide) {
        try {
            ComponentName cn = new ComponentName(this, LAUNCHER_ALIAS_CLASS);
            int newState = hide
                    ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
            getPackageManager().setComponentEnabledSetting(
                    cn, newState, PackageManager.DONT_KILL_APP);
        } catch (Throwable t) {
            Toast.makeText(this, String.valueOf(t.getMessage()), Toast.LENGTH_SHORT).show();
        }
    }

    private View buildContentView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Card 1: Dashboard & Self-Check
        LinearLayout dashCard = makeCard(getString(R.string.section_dashboard));
        mStatusView = new TextView(this);
        mStatusView.setTextSize(14f);
        mStatusView.setTypeface(null, Typeface.BOLD);
        mStatusView.setText(R.string.status_inactive);
        dashCard.addView(mStatusView, marginBottom(dp(6)));

        mDiagView = new TextView(this);
        mDiagView.setTextSize(12.5f);
        mDiagView.setLineSpacing(dp(2), 1f);
        dashCard.addView(mDiagView, marginBottom(dp(10)));

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        mHotReloadButton = makeCompactButton(getString(R.string.action_hot_reload));
        mHotReloadButton.setOnClickListener(v -> triggerHotReloadAll());
        mRemoteControls.add(mHotReloadButton);

        mTestGeminiButton = makeCompactButton(getString(R.string.action_test_gemini));
        mTestGeminiButton.setOnClickListener(v -> triggerSelfTest(false));
        mRemoteControls.add(mTestGeminiButton);

        mTestCsButton = makeCompactButton(getString(R.string.action_test_cs));
        mTestCsButton.setOnClickListener(v -> triggerSelfTest(true));
        mRemoteControls.add(mTestCsButton);

        actionRow.addView(mHotReloadButton, equalWeight(dp(6)));
        actionRow.addView(mTestGeminiButton, equalWeight(dp(6)));
        actionRow.addView(mTestCsButton, equalWeight(0));
        dashCard.addView(actionRow);
        root.addView(dashCard, marginBottom(dp(12)));

        // Card 2: Power Key & Gemini Overlay
        LinearLayout powerCard = makeCard(getString(R.string.section_power_key));
        mPowerKeySwitch = makeRemoteSwitch(getString(R.string.pref_power_key_enabled),
                ModuleConfig.KEY_POWER_KEY_ENABLED);
        powerCard.addView(mPowerKeySwitch, marginBottom(dp(6)));

        mAllowLockscreenSwitch = makeRemoteSwitch(getString(R.string.pref_allow_lockscreen),
                ModuleConfig.KEY_ALLOW_LOCKSCREEN);
        powerCard.addView(mAllowLockscreenSwitch, marginBottom(dp(2)));
        powerCard.addView(makeHint(getString(R.string.pref_allow_lockscreen_desc)), marginBottom(dp(10)));

        mLongPressValue = new TextView(this);
        mLongPressValue.setTextSize(13f);
        powerCard.addView(makeSliderLabelRow(getString(R.string.pref_long_press_ms), mLongPressValue));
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
        mRemoteControls.add(mLongPressSeek);
        powerCard.addView(mLongPressSeek, marginBottom(dp(10)));

        mPowerMenuValue = new TextView(this);
        mPowerMenuValue.setTextSize(13f);
        powerCard.addView(makeSliderLabelRow(getString(R.string.pref_power_menu_delay_ms), mPowerMenuValue));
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
        mRemoteControls.add(mPowerMenuSeek);
        powerCard.addView(mPowerMenuSeek, marginBottom(dp(10)));

        TextView modeLabel = new TextView(this);
        modeLabel.setText(R.string.pref_launch_mode);
        modeLabel.setTextSize(14f);
        powerCard.addView(modeLabel, marginBottom(dp(4)));

        mLaunchModeSpinner = new Spinner(this);
        String[] modeLabels = new String[] {
                getString(R.string.launch_mode_vis_plus_floaty),
                getString(R.string.launch_mode_vis_only)
        };
        ArrayAdapter<String> modeAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, modeLabels);
        modeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mLaunchModeSpinner.setAdapter(modeAdapter);
        mLaunchModeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                updateFloatyDelayEnabledState();
                if (mBindingValues || mRemotePrefs == null) return;
                String mode = position == 1
                        ? ModuleConfig.LAUNCH_MODE_VIS_ONLY
                        : ModuleConfig.LAUNCH_MODE_VIS_PLUS_FLOATY;
                mRemotePrefs.edit().putString(ModuleConfig.KEY_FLOATY_LAUNCH_MODE, mode).apply();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        mRemoteControls.add(mLaunchModeSpinner);
        powerCard.addView(mLaunchModeSpinner, marginBottom(dp(10)));

        mFloatyDelayValue = new TextView(this);
        mFloatyDelayValue.setTextSize(13f);
        powerCard.addView(makeSliderLabelRow(getString(R.string.pref_floaty_delay_ms), mFloatyDelayValue));
        mFloatyDelaySeek = new SeekBar(this);
        mFloatyDelaySeek.setMax(
                (ModuleConfig.MAX_FLOATY_DELAY_MS - ModuleConfig.MIN_FLOATY_DELAY_MS)
                        / STEP_FLOATY_DELAY_MS);
        mFloatyDelaySeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int ms = ModuleConfig.MIN_FLOATY_DELAY_MS + progress * STEP_FLOATY_DELAY_MS;
                mFloatyDelayValue.setText(getString(R.string.value_ms, ms));
                if (fromUser && !mBindingValues && mRemotePrefs != null) {
                    mRemotePrefs.edit().putInt(ModuleConfig.KEY_FLOATY_DELAY_MS, ms).apply();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        mRemoteControls.add(mFloatyDelaySeek);
        powerCard.addView(mFloatyDelaySeek, marginBottom(dp(2)));
        powerCard.addView(makeHint(getString(R.string.pref_floaty_delay_desc)), marginBottom(dp(8)));

        mHapticSwitch = makeRemoteSwitch(getString(R.string.pref_haptic_enabled),
                ModuleConfig.KEY_HAPTIC_ENABLED);
        powerCard.addView(mHapticSwitch);
        root.addView(powerCard, marginBottom(dp(12)));

        // Card 3: Complete XiaoAi Replacement
        LinearLayout takeoverCard = makeCard(getString(R.string.section_takeover));
        mTakeoverAllSwitch = makeRemoteSwitch(getString(R.string.pref_takeover_all_shortcuts),
                ModuleConfig.KEY_TAKEOVER_ALL_SHORTCUTS);
        takeoverCard.addView(mTakeoverAllSwitch, marginBottom(dp(2)));
        takeoverCard.addView(makeHint(getString(R.string.pref_takeover_all_shortcuts_desc)),
                marginBottom(dp(8)));

        mTakeoverBtVoiceSwitch = makeRemoteSwitch(getString(R.string.pref_takeover_bt_voice),
                ModuleConfig.KEY_TAKEOVER_BT_VOICE);
        takeoverCard.addView(mTakeoverBtVoiceSwitch, marginBottom(dp(2)));
        takeoverCard.addView(makeHint(getString(R.string.pref_takeover_bt_voice_desc)),
                marginBottom(dp(8)));

        mGuardXiaoAiKeysSwitch = makeRemoteSwitch(getString(R.string.pref_guard_xiaoai_keys),
                ModuleConfig.KEY_GUARD_XIAOAI_SYSTEM_KEYS);
        takeoverCard.addView(mGuardXiaoAiKeysSwitch, marginBottom(dp(6)));

        mVisWarmupSwitch = makeRemoteSwitch(getString(R.string.pref_vis_warmup),
                ModuleConfig.KEY_VIS_WARMUP_ENABLED);
        takeoverCard.addView(mVisWarmupSwitch);
        root.addView(takeoverCard, marginBottom(dp(12)));

        // Card 4: Circle to Search & Pixel Experience
        LinearLayout csCard = makeCard(getString(R.string.section_circle_to_search));
        mCsSwitch = makeRemoteSwitch(getString(R.string.pref_cs_enabled), ModuleConfig.KEY_CS_ENABLED);
        csCard.addView(mCsSwitch, marginBottom(dp(8)));

        mSpoofSwitch = makeRemoteSwitch(getString(R.string.pref_spoof_enabled),
                ModuleConfig.KEY_SPOOF_ENABLED);
        csCard.addView(mSpoofSwitch, marginBottom(dp(2)));
        csCard.addView(makeHint(getString(R.string.pref_spoof_enabled_desc)), marginBottom(dp(8)));

        TextView profileLabel = new TextView(this);
        profileLabel.setText(R.string.pref_spoof_profile);
        profileLabel.setTextSize(14f);
        csCard.addView(profileLabel, marginBottom(dp(4)));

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
        mRemoteControls.add(mProfileSpinner);
        csCard.addView(mProfileSpinner, marginBottom(dp(10)));

        mPixelFeaturesSwitch = makeRemoteSwitch(getString(R.string.pref_pixel_features_enabled),
                ModuleConfig.KEY_PIXEL_FEATURES_ENABLED);
        csCard.addView(mPixelFeaturesSwitch, marginBottom(dp(2)));
        csCard.addView(makeHint(getString(R.string.pref_pixel_features_desc)), marginBottom(dp(8)));
        csCard.addView(makeHint(getString(R.string.note_spoof_restart)));
        root.addView(csCard, marginBottom(dp(12)));

        // Card 5: App & Maintenance
        LinearLayout maintCard = makeCard(getString(R.string.section_diagnostics));

        mHideIconSwitch = new Switch(this);
        mHideIconSwitch.setText(R.string.pref_hide_launcher_icon);
        mHideIconSwitch.setTextSize(14.5f);
        mHideIconSwitch.setPadding(0, dp(4), 0, dp(4));
        mHideIconSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mBindingValues) return;
            setLauncherIconHidden(isChecked);
        });
        maintCard.addView(mHideIconSwitch, marginBottom(dp(2)));
        maintCard.addView(makeHint(getString(R.string.pref_hide_launcher_icon_desc)),
                marginBottom(dp(8)));

        mVerboseSwitch = makeRemoteSwitch(getString(R.string.pref_verbose_logging),
                ModuleConfig.KEY_VERBOSE_LOGGING);
        maintCard.addView(mVerboseSwitch, marginBottom(dp(12)));

        mResetButton = new Button(this);
        mResetButton.setText(R.string.action_reset_defaults);
        mResetButton.setOnClickListener(v -> {
            if (mRemotePrefs == null) return;
            ModuleConfig.resetToDefaults(mRemotePrefs);
            refreshControlsFromPrefs();
            Toast.makeText(SettingsActivity.this, R.string.toast_reset_done, Toast.LENGTH_SHORT)
                    .show();
        });
        mRemoteControls.add(mResetButton);
        maintCard.addView(mResetButton);
        root.addView(maintCard, marginBottom(dp(16)));

        setRemoteControlsEnabled(false);
        return scroll;
    }

    private LinearLayout makeCard(String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = dp(14);
        card.setPadding(p, p, p, p);

        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(night ? 0xFF1F2229 : 0xFFF4F6FA);
        bg.setStroke(dp(1), night ? 0xFF313642 : 0xFFE0E5EE);
        card.setBackground(bg);

        TextView header = new TextView(this);
        header.setText(title);
        header.setTextSize(15f);
        header.setTypeface(null, Typeface.BOLD);
        header.setTextColor(night ? 0xFF8AB4F8 : 0xFF1A73E8);
        card.addView(header, marginBottom(dp(10)));
        return card;
    }

    private Switch makeRemoteSwitch(String label, final String prefKey) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextSize(14.5f);
        sw.setPadding(0, dp(4), 0, dp(4));
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (mBindingValues || mRemotePrefs == null) return;
            mRemotePrefs.edit().putBoolean(prefKey, isChecked).apply();
        });
        mRemoteControls.add(sw);
        return sw;
    }

    private TextView makeHint(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12f);
        tv.setAlpha(0.72f);
        return tv;
    }

    private Button makeCompactButton(String label) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(12.5f);
        btn.setPadding(dp(8), dp(6), dp(8), dp(6));
        return btn;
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

    private LinearLayout.LayoutParams equalWeight(int rightMarginPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = rightMarginPx;
        return lp;
    }

    private static String joinList(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

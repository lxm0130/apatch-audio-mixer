package com.local.volumemixer;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Region;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class VolumeMixerHook implements IXposedHookLoadPackage {
    private static final String TAG = "[VolumeMixer] ";
    private static final String TARGET_PKG = "com.android.systemui";
    private static final String VDI_CLASS = "com.android.systemui.volume.VolumeDialogImpl";
    private static final String PREFS_NAME = "apatch_volume_mixer";
    private static final int PLAYER_STATE_STARTED = 2;
    private static final int PLAYER_STATE_PAUSED = 3;

    private static volatile boolean sHooksInstalled = false;
    private static volatile boolean sCallbackRegistered = false;
    private static volatile boolean sLoggedProxyError = false;
    private static volatile boolean sLoggedLayoutInfo = false;

    private static Context sContext;
    private static AudioManager sAudioManager;
    private static SharedPreferences sPrefs;
    private static Object sCurrentDialog;
    private static HorizontalScrollView sMixerPanel;
    private static LinearLayout sColumns;
    private static String sLastSignature = "";
    private static final Map<Integer, SeekBar> sSeekBars = new HashMap<>();
    // LSPosed loads this class before the main looper exists.
    private static Handler sMain;

    private static Method sGetClientUid;
    private static Method sGetPlayerState;
    private static Method sGetPlayerProxy;
    private static Method sSetVolume;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;
        if (sHooksInstalled) return;
        sHooksInstalled = true;

        try {
            Class<?> vdiClass = XposedHelpers.findClass(VDI_CLASS, lpparam.classLoader);
            initReflection();
            // Landscape reserves space for the ringer drawer, excluding extra app columns.
            try {
                XposedHelpers.findAndHookMethod(vdiClass, "unionViewBoundstoTouchableRegion",
                        View.class, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject != sCurrentDialog || sMixerPanel == null
                                || !sMixerPanel.isShown()) return;
                        View parent = (View) param.args[0];
                        if (parent != XposedHelpers.getObjectField(param.thisObject, "mTopContainer")) return;
                        Region region = (Region) XposedHelpers.getObjectField(param.thisObject, "mTouchableRegion");
                        int[] xy = new int[2];
                        sMixerPanel.getLocationInWindow(xy);
                        region.op(xy[0], xy[1], xy[0] + sMixerPanel.getWidth(),
                                xy[1] + sMixerPanel.getHeight(), Region.Op.UNION);
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "Optional touch region hook unavailable: " + t);
            }

            XposedHelpers.findAndHookMethod(vdiClass, "initDialog", int.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        attachPanel(param.thisObject);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "initDialog hook error: " + t);
                    }
                }
            });

            // Hook static bridge -$$Nest$mshowH(VolumeDialogImpl, int, boolean, int)
            boolean hookedShow = false;
            try {
                XposedHelpers.findAndHookMethod(vdiClass, "-$$Nest$mshowH",
                        vdiClass, int.class, boolean.class, int.class, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    Object vdi = param.args[0];
                                    ensurePanel(vdi);
                                    refreshUi(true);
                                } catch (Throwable t) {
                                    XposedBridge.log(TAG + "showH hook error: " + t);
                                }
                            }
                        });
                hookedShow = true;
            } catch (Throwable t) {
                XposedBridge.log(TAG + "Could not hook -$$Nest$mshowH: " + t);
            }

            // Also hook onStateChangedH as refresh trigger (and fallback if showH signature changes)
            try {
                Class<?> stateClass = XposedHelpers.findClass(
                        "com.android.systemui.plugins.VolumeDialogController$State", lpparam.classLoader);
                XposedHelpers.findAndHookMethod(vdiClass, "onStateChangedH", stateClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object vdi = param.thisObject;
                            if (XposedHelpers.getBooleanField(vdi, "mShowing")) {
                                ensurePanel(vdi);
                                refreshUi(false);
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "onStateChangedH hook error: " + t);
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "Could not hook onStateChangedH: " + t);
            }

            XposedHelpers.findAndHookMethod(vdiClass, "dismissH", int.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    sLastSignature = "";
                }
            });

            XposedBridge.log(TAG + "Hooks installed on " + VDI_CLASS + " (showH=" + hookedShow + ")");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Failed to install hooks: " + t);
        }
    }

    private static void initReflection() {
        try {
            sGetClientUid = AudioPlaybackConfiguration.class.getMethod("getClientUid");
            sGetPlayerState = AudioPlaybackConfiguration.class.getMethod("getPlayerState");
            sGetPlayerProxy = AudioPlaybackConfiguration.class.getMethod("getPlayerProxy");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "Reflection init warning: " + t);
        }
    }

    private static void ensureAudioInitialized(Object vdi) {
        if (sContext == null) {
            sContext = (Context) XposedHelpers.getObjectField(vdi, "mContext");
        }
        if (sContext == null) return;
        if (sAudioManager == null) {
            sAudioManager = (AudioManager) sContext.getSystemService(Context.AUDIO_SERVICE);
        }
        if (sPrefs == null) {
            sPrefs = sContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
        if (sAudioManager != null && !sCallbackRegistered) {
            Looper main = Looper.getMainLooper();
            if (main == null) return;
            if (sMain == null) sMain = new Handler(main);
            sCallbackRegistered = true;
            try {
                sAudioManager.registerAudioPlaybackCallback(new AudioManager.AudioPlaybackCallback() {
                    @Override
                    public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                        reapplySavedVolumes(configs);
                        if (sCurrentDialog != null) {
                            try {
                                if (XposedHelpers.getBooleanField(sCurrentDialog, "mShowing")) {
                                    sMain.post(() -> refreshUi(false));
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                }, sMain);
                XposedBridge.log(TAG + "Registered AudioPlaybackCallback in SystemUI");
            } catch (Throwable t) {
                sCallbackRegistered = false;
                XposedBridge.log(TAG + "Failed to register AudioPlaybackCallback: " + t);
            }
        }
    }

    private static void ensurePanel(Object vdi) {
        // A configuration change can replace the dialog hierarchy between shows.
        View root = (View) XposedHelpers.getObjectField(vdi, "mDialogView");
        if (root != null && (sCurrentDialog != vdi || sMixerPanel == null
                || sMixerPanel.getParent() == null || sMixerPanel.getRootView() != root.getRootView())) {
            attachPanel(vdi);
        }
    }

    private static void attachPanel(Object vdi) {
        sCurrentDialog = vdi;
        ensureAudioInitialized(vdi);
        if (sContext == null) return;

        ViewGroup dialogView = (ViewGroup) XposedHelpers.getObjectField(vdi, "mDialogView");
        if (dialogView == null) return;

        if (!sLoggedLayoutInfo) {
            sLoggedLayoutInfo = true;
            String orient = (dialogView instanceof LinearLayout)
                    ? String.valueOf(((LinearLayout) dialogView).getOrientation()) : "n/a";
            XposedBridge.log(TAG + "mDialogView=" + dialogView.getClass().getName()
                    + " children=" + dialogView.getChildCount()
                    + " orientation=" + orient);
        }

        // Remove previous panel if initDialog is re-run
        if (sMixerPanel != null && sMixerPanel.getParent() instanceof ViewGroup) {
            ((ViewGroup) sMixerPanel.getParent()).removeView(sMixerPanel);
        }
        sSeekBars.clear();
        sLastSignature = "";

        // Add a sibling of the native stream sliders, not another row below the dialog.
        Resources res = dialogView.getResources();
        int id = res.getIdentifier("volume_dialog_rows", "id", TARGET_PKG);
        View host = id == 0 ? null : dialogView.findViewById(id);
        boolean beside = host instanceof LinearLayout
                && ((LinearLayout) host).getOrientation() == LinearLayout.HORIZONTAL;
        HorizontalScrollView panel = new HorizontalScrollView(dialogView.getContext());
        panel.setTag("apatch_volume_mixer_panel");
        panel.setOverScrollMode(View.OVER_SCROLL_NEVER);
        panel.setHorizontalScrollBarEnabled(false);
        panel.setVisibility(View.GONE);
        LinearLayout columns = new LinearLayout(panel.getContext());
        columns.setOrientation(LinearLayout.HORIZONTAL);
        panel.addView(columns, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int height = dimension(res, "volume_row_slider_height", 192)
                + 2 * dimension(res, "volume_dialog_ringer_rows_padding", 7);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, height);
        if (beside && dialogView instanceof LinearLayout
                && res.getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE) {
            // Stand alongside the entire native column, never stretch its stream row.
            LinearLayout outer = (LinearLayout) dialogView;
            outer.setOrientation(LinearLayout.HORIZONTAL);
            lp.height = height + dp(76);
            lp.gravity = Gravity.CENTER_VERTICAL;
            lp.setMarginEnd(dp(7));
            outer.addView(panel, 0, lp);
            // The native top container reserves invisible space for its ringer drawer.
            // Align to the stream row itself, not the outside of that container.
            int[] rowPos = new int[2];
            int[] panelPos = new int[2];
            outer.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
                if (panel.getVisibility() != View.VISIBLE || panel.getWidth() == 0) return;
                host.getLocationInWindow(rowPos);
                panel.getLocationInWindow(panelPos);
                boolean rtl = outer.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                int target = rtl ? rowPos[0] + host.getWidth() + dp(7)
                        : rowPos[0] - dp(7) - panel.getWidth();
                int delta = target - panelPos[0];
                if (delta != 0) panel.setTranslationX(panel.getTranslationX() + delta);
            });
        } else if (beside) {
            lp.setMarginEnd(dp(7));
            ((LinearLayout) host).addView(panel, 0, lp);
        } else {
            // ROMs with a different row layout can still use vertical faders.
            lp.topMargin = dp(6);
            lp.gravity = Gravity.END;
            dialogView.addView(panel, lp);
        }
        sMixerPanel = panel;
        sColumns = columns;
        XposedBridge.log(TAG + "Vertical mixer: beside=" + beside + ", height=" + lp.height);
    }

    private static int dimension(Resources res, String name, int fallbackDp) {
        int id = res.getIdentifier(name, "dimen", TARGET_PKG);
        return id == 0 ? dp(fallbackDp) : res.getDimensionPixelSize(id);
    }

    private static void refreshUi(boolean force) {
        if (sMixerPanel == null || sColumns == null || sAudioManager == null || sContext == null) return;
        List<AppAudio> apps = queryActiveApps();
        if (force) android.util.Log.i("VolumeMixer", "show: apps=" + apps.size()
                + ", attached=" + sMixerPanel.isAttachedToWindow());
        if (apps.isEmpty()) {
            sLastSignature = "";
            sMixerPanel.setVisibility(View.GONE);
            return;
        }

        StringBuilder sigBuilder = new StringBuilder();
        for (AppAudio app : apps) {
            sigBuilder.append(app.uid).append(':').append(app.volume).append(',');
        }
        String sig = sigBuilder.toString();
        if (!force && sig.equals(sLastSignature)) {
            sMixerPanel.setVisibility(View.VISIBLE);
            return;
        }
        sLastSignature = sig;

        // If only volumes changed for the exact same UIDs, update in place without rebuilding SeekBars
        if (sSeekBars.size() == apps.size() && sameUids(apps)) {
            for (AppAudio app : apps) {
                SeekBar sb = sSeekBars.get(app.uid);
                if (sb != null && !sb.isPressed()) sb.setProgress(app.volume);
            }
            sMixerPanel.setVisibility(View.VISIBLE);
            return;
        }

        sColumns.removeAllViews();
        sSeekBars.clear();

        PackageManager pm = sContext.getPackageManager();
        int width = dp(56);
        int gap = dp(7);
        for (AppAudio app : apps) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    width, ViewGroup.LayoutParams.MATCH_PARENT);
            if (sColumns.getChildCount() > 0) lp.setMarginStart(gap);
            sColumns.addView(buildAppColumn(pm, app), lp);
        }
        // Reserve room for native stream controls. Extra apps scroll horizontally.
        int screen = sContext.getResources().getDisplayMetrics().widthPixels;
        int visible = Math.min(apps.size(), Math.max(1, Math.min(3, (screen - dp(160)) / (width + gap))));
        ViewGroup.LayoutParams panelLp = sMixerPanel.getLayoutParams();
        panelLp.width = visible * (width + gap) - gap;
        sMixerPanel.setLayoutParams(panelLp);
        sMixerPanel.scrollTo(0, 0);
        sMixerPanel.setVisibility(View.VISIBLE);
    }

    private static boolean sameUids(List<AppAudio> apps) {
        for (AppAudio app : apps) {
            if (!sSeekBars.containsKey(app.uid)) return false;
        }
        return true;
    }

    private static View buildAppColumn(PackageManager pm, AppAudio app) {
        Context context = sColumns.getContext();
        boolean dark = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        boolean compact = context.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        column.setPadding(0, dp(compact ? 6 : 8), 0, dp(compact ? 8 : 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(dark ? 0xFF303134 : 0xFFEDEDED);
        bg.setCornerRadius(dp(28));
        column.setBackground(bg);

        TextView pct = new TextView(context);
        pct.setText(app.volume + "%");
        pct.setTextColor(dark ? 0xFFE6E8EA : 0xFF424446);
        pct.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        pct.setTypeface(Typeface.DEFAULT_BOLD);
        pct.setGravity(Gravity.CENTER);
        pct.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        column.addView(pct, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(compact ? 22 : 24)));

        SeekBar sb = new Fader(context, dark);
        sb.setContentDescription(app.label + " 应用音量");
        sb.setMax(100);
        sb.setProgress(app.volume);
        column.addView(new VerticalSlot(context, sb), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        ImageView icon = new ImageView(context);
        Drawable drawable = resolveIcon(pm, app.packageName);
        if (drawable != null) icon.setImageDrawable(drawable);
        else icon.setImageResource(android.R.drawable.ic_media_play);
        icon.setTooltipText(app.label);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(compact ? 28 : 30), dp(compact ? 28 : 30));
        iconLp.topMargin = dp(compact ? 4 : 6);
        column.addView(icon, iconLp);

        final int uid = app.uid;
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                pct.setText(progress + "%");
                if (fromUser) {
                    saveVolume(uid, progress);
                    applyVolumeToUid(uid, progress);
                    rescheduleTimeout();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                rescheduleTimeout();
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                rescheduleTimeout();
            }
        });

        sSeekBars.put(uid, sb);
        return column;
    }

    // Rotate the actual SeekBar so Android also maps touches and accessibility bounds.
    private static final class VerticalSlot extends ViewGroup {
        private final SeekBar bar;

        VerticalSlot(Context context, SeekBar bar) {
            super(context);
            this.bar = bar;
            bar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
            bar.setPivotX(0);
            bar.setPivotY(0);
            bar.setRotation(-90);
            addView(bar);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec);
            int h = MeasureSpec.getSize(heightSpec);
            setMeasuredDimension(w, h);
            bar.measure(MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY));
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            bar.layout(0, 0, b - t, r - l);
            bar.setTranslationY(b - t);
        }
    }

    private static final class Fader extends SeekBar {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int track, fill, grip;
        private final int radius;
        private final int mark = dp(2);

        Fader(Context context, boolean dark) {
            super(context);
            radius = dp(20);
            track = dark ? 0xFF525458 : 0xFFC7C8CA;
            fill = dark ? 0xFFB9F1C6 : 0xFF30664D;
            grip = dark ? 0xFF163924 : Color.WHITE;
            setPadding(radius, 0, radius, 0);
            setBackground(null);
            setThumb(null);
        }

        @Override protected void onDraw(Canvas canvas) {
            float cy = getHeight() / 2f;
            float x = radius + (getWidth() - 2f * radius) * getProgress() / getMax();
            paint.setColor(track);
            canvas.drawRoundRect(0, cy - radius, getWidth(), cy + radius, radius, radius, paint);
            paint.setColor(fill);
            canvas.drawRoundRect(0, cy - radius, x + radius, cy + radius, radius, radius, paint);
            paint.setColor(grip);
            canvas.drawRoundRect(x - mark, cy - radius / 2f, x + mark, cy + radius / 2f,
                    mark, mark, paint);
        }
    }

    private static void rescheduleTimeout() {
        if (sCurrentDialog == null) return;
        try {
            XposedHelpers.callMethod(sCurrentDialog, "rescheduleTimeoutH");
        } catch (Throwable ignored) {}
    }

    private static List<AppAudio> queryActiveApps() {
        if (sAudioManager == null || sContext == null) return Collections.emptyList();
        List<AudioPlaybackConfiguration> configs;
        try {
            configs = sAudioManager.getActivePlaybackConfigurations();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "getActivePlaybackConfigurations failed: " + t);
            return Collections.emptyList();
        }
        if (configs == null || configs.isEmpty()) return Collections.emptyList();

        PackageManager pm = sContext.getPackageManager();
        Map<Integer, AppAudio> byUid = new LinkedHashMap<>();
        int myUid = android.os.Process.myUid();

        for (AudioPlaybackConfiguration cfg : configs) {
            int state = getPlayerState(cfg);
            if (state != PLAYER_STATE_STARTED && state != PLAYER_STATE_PAUSED) continue;
            int uid = getClientUid(cfg);
            if (uid < 10000 || uid == myUid) continue;

            AudioAttributes attrs = cfg.getAudioAttributes();
            if (attrs != null) {
                int usage = attrs.getUsage();
                if (usage == AudioAttributes.USAGE_VOICE_COMMUNICATION
                        || usage == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING) {
                    continue;
                }
            }
            if (byUid.containsKey(uid)) continue;

            String[] pkgs = pm.getPackagesForUid(uid);
            String pkg = (pkgs != null && pkgs.length > 0) ? pkgs[0] : ("uid:" + uid);
            String label = resolveLabel(pm, pkg, uid);
            int vol = getSavedVolume(uid);
            byUid.put(uid, new AppAudio(uid, pkg, label, vol));
        }

        List<AppAudio> list = new ArrayList<>(byUid.values());
        Collections.sort(list, Comparator.comparing(a -> a.label.toLowerCase()));
        return list;
    }

    private static void reapplySavedVolumes(List<AudioPlaybackConfiguration> configs) {
        if (configs == null || sPrefs == null) return;
        for (AudioPlaybackConfiguration cfg : configs) {
            int uid = getClientUid(cfg);
            if (uid < 10000) continue;
            int vol = getSavedVolume(uid);
            if (vol < 100) {
                setConfigVolume(cfg, vol / 100f);
            }
        }
    }

    private static void applyVolumeToUid(int targetUid, int percent) {
        if (sAudioManager == null) return;
        float gain = Math.max(0f, Math.min(1f, percent / 100f));
        try {
            List<AudioPlaybackConfiguration> configs = sAudioManager.getActivePlaybackConfigurations();
            if (configs == null) return;
            for (AudioPlaybackConfiguration cfg : configs) {
                if (getClientUid(cfg) == targetUid) {
                    setConfigVolume(cfg, gain);
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "applyVolumeToUid failed: " + t);
        }
    }

    private static void setConfigVolume(AudioPlaybackConfiguration cfg, float gain) {
        try {
            if (sGetPlayerProxy == null) return;
            Object proxy = sGetPlayerProxy.invoke(cfg);
            if (proxy == null) return;
            if (sSetVolume == null) {
                sSetVolume = proxy.getClass().getMethod("setVolume", float.class);
            }
            sSetVolume.invoke(proxy, gain);
        } catch (Throwable t) {
            if (!sLoggedProxyError) {
                sLoggedProxyError = true;
                XposedBridge.log(TAG + "PlayerProxy.setVolume failed: " + t);
            }
        }
    }

    private static int getClientUid(AudioPlaybackConfiguration cfg) {
        try {
            if (sGetClientUid != null) {
                return (Integer) sGetClientUid.invoke(cfg);
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static int getPlayerState(AudioPlaybackConfiguration cfg) {
        try {
            if (sGetPlayerState != null) {
                return (Integer) sGetPlayerState.invoke(cfg);
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static int getSavedVolume(int uid) {
        if (sPrefs == null) return 100;
        return Math.max(0, Math.min(100, sPrefs.getInt("uid_" + uid, 100)));
    }

    private static void saveVolume(int uid, int volume) {
        if (sPrefs == null) return;
        if (volume >= 100) {
            sPrefs.edit().remove("uid_" + uid).apply();
        } else {
            sPrefs.edit().putInt("uid_" + uid, volume).apply();
        }
    }

    private static String resolveLabel(PackageManager pm, String pkg, int uid) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) return cs.toString();
        } catch (Throwable ignored) {}
        return pkg.startsWith("uid:") ? ("应用 " + uid) : pkg;
    }

    private static Drawable resolveIcon(PackageManager pm, String pkg) {
        try {
            return pm.getApplicationIcon(pkg);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, sContext.getResources().getDisplayMetrics()));
    }

    private static final class AppAudio {
        final int uid;
        final String packageName;
        final String label;
        final int volume;

        AppAudio(int uid, String packageName, String label, int volume) {
            this.uid = uid;
            this.packageName = packageName;
            this.label = label;
            this.volume = volume;
        }
    }
}

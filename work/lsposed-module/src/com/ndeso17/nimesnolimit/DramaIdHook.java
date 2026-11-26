package com.ndeso17.nimesnolimit;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Runtime support for the native "Drama ID" app (com.stream.newdrakorid).
 *
 * Drama ID has no client-side VIP/premium subscription: monetisation is ads
 * (IronSource/LevelPlay + Unity Ads + Mintegral + Vungle) plus server-side
 * points. The app does, however, ship an internal "ads free" mode:
 *
 *     ff.n0 = UserSession.isAdmin(ctx) && prefs.getBoolean("admin_ads_free", false)
 *
 * Once n0 is true the ad manager (defpackage.ff) skips banner, native,
 * interstitial and rewarded paths and never initialises LevelPlay. We force
 * that switch (both through the app's own isAdmin/admin_ads_free inputs and by
 * setting the field after ff.L()), so the app itself treats the device as a
 * no-ads/admin build.
 *
 * The same app also blocks rooted / hooked / sideloaded / integrity-failing
 * devices from Security.getTamperCode() and IntegrityGuard. Those checks are
 * neutralised here so the untouched, originally signed APK keeps working.
 */
public final class DramaIdHook {

    private static final String TAG = "NimeNoLimit";
    private static final String PKG = "com.stream.newdrakorid";

    /**
     * Set while ActivityStreamPlayer's HD button handler runs, so the
     * isLoggedIn() override only applies to that one call site and never to
     * account/description requests that expect a real session.
     */
    private static final ThreadLocal<Boolean> HD_TAP = new ThreadLocal<>();

    /** EncryptedPrefs boolean keys forced at read time. */
    private static final Map<String, Boolean> BOOL_OVERRIDES = new HashMap<>();
    /** EncryptedPrefs int keys forced at read time. */
    private static final Map<String, Integer> INT_OVERRIDES = new HashMap<>();
    /** EncryptedPrefs String keys forced at read time. */
    private static final Map<String, String> STRING_OVERRIDES = new HashMap<>();

    static {
        // --- account: report the highest client role ----------------------
        // UserSession.isAdmin() = isLoggedIn() && "admin".equals(role), so
        // this only takes effect for signed-in users and never fakes a
        // session when the app is logged out.
        STRING_OVERRIDES.put("account_role", "admin");

        // --- ad monetisation: switch every placement off -------------------
        BOOL_OVERRIDES.put("admin_ads_free", Boolean.TRUE);
        BOOL_OVERRIDES.put("ads_banner_enable", Boolean.FALSE);
        BOOL_OVERRIDES.put("ads_banner_player_enable", Boolean.FALSE);
        BOOL_OVERRIDES.put("ads_banner_chat_enable", Boolean.FALSE);
        BOOL_OVERRIDES.put("ads_interstitial_enable", Boolean.FALSE);
        BOOL_OVERRIDES.put("ads_native_enable", Boolean.FALSE);
        // --- anti-tamper / distribution gates ------------------------------
        BOOL_OVERRIDES.put("root_check_enable", Boolean.FALSE);
        BOOL_OVERRIDES.put("installFromStore_enable", Boolean.FALSE);
        BOOL_OVERRIDES.put("integrity_enable", Boolean.FALSE);
        BOOL_OVERRIDES.put("force_update", Boolean.FALSE);
        // --- let the downloads menu stay available -------------------------
        BOOL_OVERRIDES.put("allow_download", Boolean.TRUE);

        // --- clear operator block banners pushed into local prefs ----------
        STRING_OVERRIDES.put("offline_block_title", "");
        STRING_OVERRIDES.put("offline_block_reason", "");

        // --- ad pacing / ad-break / limits ---------------------------------
        INT_OVERRIDES.put("ads_every_play", 0);
        INT_OVERRIDES.put("ads_every_nextprev", 0);
        INT_OVERRIDES.put("ads_every_category_tap", 0);
        INT_OVERRIDES.put("ads_download_every", 0);
        INT_OVERRIDES.put("ads_daily_cap", 0);
        INT_OVERRIDES.put("ads_new_user_free_minutes", 0);
        INT_OVERRIDES.put("ads_interstitial_cooldown", 0);
        INT_OVERRIDES.put("ads_interstitial_interval", 1);
        INT_OVERRIDES.put("ads_native_interval", 9999);
        INT_OVERRIDES.put("ad_break_minutes", 0);
        INT_OVERRIDES.put("ad_break_after", 0);
        INT_OVERRIDES.put("ad_break_offers_per_day", 0);
        INT_OVERRIDES.put("ad_break_offer_gap_minutes", 0);
        // DownloadLimiter.canDownload(): max <= 0 means unlimited.
        INT_OVERRIDES.put("max_download", 0);
    }

    public void install(ClassLoader cl) {
        log("installing Drama ID hooks for " + PKG);
        hookPrefs(cl);
        hookAdminAndAds(cl);
        hookSecurity(cl);
        hookTamperRuntime(cl);
        hookIntegrity(cl);
        hookHdWithoutLogin(cl);
        hookDefaultHd(cl);
        hookNotificationPrompts(cl);
    }

    // ------------------------------------------------------------------
    // SharedPreferences (EncryptedPrefs) overrides
    // ------------------------------------------------------------------

    private void hookPrefs(ClassLoader cl) {
        try {
            Class<?> prefs = XposedHelpers.findClass(
                    "com.stream.newdrakorid.security.EncryptedPrefs", cl);

            XposedHelpers.findAndHookMethod(prefs, "getBoolean", String.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Boolean forced = boolFor(key(param));
                            if (forced != null) param.setResult(forced);
                        }
                    });

            XposedHelpers.findAndHookMethod(prefs, "getInt", String.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Integer forced = intFor(key(param));
                            if (forced != null) param.setResult(forced);
                        }
                    });

            XposedHelpers.findAndHookMethod(prefs, "getString", String.class, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            String forced = stringFor(key(param));
                            if (forced != null) param.setResult(forced);
                        }
                    });

            log("hooked EncryptedPrefs getBoolean/getInt/getString");
        } catch (Throwable t) {
            log("EncryptedPrefs hook failed: " + t);
        }
    }

    private static String key(XC_MethodHook.MethodHookParam param) {
        return (param.args.length > 0 && param.args[0] instanceof String)
                ? (String) param.args[0] : null;
    }

    private static Boolean boolFor(String key) {
        return key == null ? null : BOOL_OVERRIDES.get(key);
    }

    private static Integer intFor(String key) {
        return key == null ? null : INT_OVERRIDES.get(key);
    }

    private static String stringFor(String key) {
        return key == null ? null : STRING_OVERRIDES.get(key);
    }

    // ------------------------------------------------------------------
    // Admin role + ad manager (defpackage.ff)
    // ------------------------------------------------------------------

    private void hookAdminAndAds(ClassLoader cl) {
        // UserSession.isAdmin() = isLoggedIn() && "admin".equals(account_role)
        // and both inputs are EncryptedPrefs reads, which hookPrefs() already
        // overrides. That keeps admin UI limited to signed-in sessions while
        // still making ff.L() compute n0 = true.

        Class<?> ff = XposedHelpers.findClassIfExists("defpackage.ff", cl);
        if (ff == null) {
            log("defpackage.ff not found; relying on account_role/admin_ads_free");
            return;
        }

        // Direct, app-native kill switch. Runs after ff.L(Context) so n0 is
        // already true before ff.r() decides whether to init LevelPlay.
        try {
            XposedHelpers.findAndHookMethod(ff, "L", Context.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        XposedHelpers.setStaticBooleanField(ff, "n0", true);
                    } catch (Throwable t) {
                        log("set ff.n0 failed: " + t);
                    }
                }
            });
            log("hooked ff.L -> n0 = true");
        } catch (Throwable t) {
            log("ff.L hook failed: " + t);
        }

        // Belt and suspenders for every ad entry point.
        hookVoid(ff, "h", Activity.class);             // banner view / load
        hookVoid(ff, "G", Activity.class);             // native preload
        hookVoid(ff, "e", int.class, View.class);      // native bind
        hookFalse(ff, "z");                            // master ads switch
        hookFalse(ff, "f");                            // rewarded ready
        hookFalse(ff, "A");                            // interstitial ready
        hookFalse(ff, "B");                            // download interstitial ready
        hookFalse(ff, "E", Activity.class, String.class); // rewarded allowed
        hookFalse(ff, "T", "androidx.appcompat.app.AppCompatActivity");
        hookFalse(ff, "U", Activity.class);            // interstitial show
        log("hooked ad entry points on defpackage.ff");
    }

    // ------------------------------------------------------------------
    // Security (root / hook / debug / sideload / version)
    // ------------------------------------------------------------------

    private void hookSecurity(ClassLoader cl) {
        Class<?> sec = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.security.Security", cl);
        if (sec == null) {
            log("Security class not found");
            return;
        }
        hookResult(sec, "blockIfTampered", Boolean.FALSE, Activity.class);
        hookResult(sec, "getTamperCode", null, Context.class);
        hookResult(sec, "getTamperReason", null, Context.class);
        hookResult(sec, "isDeviceRooted", Boolean.FALSE, Context.class);
        hookResult(sec, "isHooked", Boolean.FALSE, Context.class);
        hookResult(sec, "isBeingDebugged", Boolean.FALSE, Context.class);
        hookResult(sec, "isVersionPatched", Boolean.FALSE, Context.class);
        hookResult(sec, "isSignerAllowed", Boolean.TRUE, Context.class);
        hookResult(sec, "verifyInstallerId", Boolean.TRUE, Context.class);
        log("neutralised Security tamper checks");
    }

    // ------------------------------------------------------------------
    // Background tamper scanners
    // ------------------------------------------------------------------

    private void hookTamperRuntime(ClassLoader cl) {
        Class<?> tamper = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.security.TamperState", cl);
        if (tamper != null) {
            hookResult(tamper, "isCompromised", Boolean.FALSE);
            hookVoid(tamper, "mark", Context.class, String.class);
            hookVoid(tamper, "recheck", Context.class);
            hookVoid(tamper, "reportProxyTool", Context.class, String.class);
            log("neutralised TamperState");
        }

        Class<?> nativeGuard = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.security.NativeGuard", cl);
        if (nativeGuard != null) {
            hookResult(nativeGuard, "scan", null);
            hookResult(nativeGuard, "weakScan", null);
            // videoAuth() is left untouched: it signs the stream URL for the
            // player, so replacing its result would break playback.
            log("neutralised NativeGuard scan/weakScan");
        }

        Class<?> frida = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.security.FridaDetector", cl);
        if (frida != null) {
            try {
                Class<?> resultCls = XposedHelpers.findClass(
                        "com.stream.newdrakorid.security.FridaDetector$Result", cl);
                final Object clean = XposedHelpers.newInstance(resultCls,
                        new Object[]{Boolean.FALSE, null});
                XposedHelpers.findAndHookMethod(frida, "scan", Context.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                param.setResult(clean);
                            }
                        });
                hookResult(frida, "isInstrumented", Boolean.FALSE, Context.class);
                log("neutralised FridaDetector.scan/isInstrumented");
            } catch (Throwable t) {
                log("FridaDetector hook failed: " + t);
            }
        }

        Class<?> proxy = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.security.ProxyTools", cl);
        if (proxy != null) {
            hookResult(proxy, "scanTrustedCas", null);
            log("neutralised ProxyTools.scanTrustedCas");
        }
    }

    // ------------------------------------------------------------------
    // Play Integrity guard
    // ------------------------------------------------------------------

    private void hookIntegrity(ClassLoader cl) {
        Class<?> guard = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.security.IntegrityGuard", cl);
        if (guard == null) {
            log("IntegrityGuard not found");
            return;
        }
        hookVoid(guard, "ensure", Context.class);
        hookVoid(guard, "reportStatusIfDue", Context.class);
        hookVoid(guard, "reportStatus", boolean.class);
        hookVoid(guard, "failed", String.class, Throwable.class, int.class);
        hookVoid(guard, "onRejected", String.class);
        hookVoid(guard, "onTicketMissing");
        hookVoid(guard, "setFrontActivity", Activity.class);
        hookResult(guard, "refusedToken", Boolean.FALSE, "retrofit2.Response");
        log("neutralised IntegrityGuard");
    }

    // ------------------------------------------------------------------
    // HD quality without an account
    // ------------------------------------------------------------------

    private void hookHdWithoutLogin(ClassLoader cl) {
        Class<?> player = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.activities.ActivityStreamPlayer", cl);
        if (player != null) {
            try {
                XposedHelpers.findAndHookMethod(player, "lambda$onCreate$1", View.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Object hd = XposedHelpers.getObjectField(
                                        param.thisObject, "str_url_hd");
                                if (!(hd instanceof String) || ((String) hd).trim().isEmpty()) {
                                    // No HD source for this episode: stay on SD
                                    // instead of letting Uri.parse(null) crash.
                                    param.setResult(null);
                                    return;
                                }
                                HD_TAP.set(Boolean.TRUE);
                            }

                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                HD_TAP.remove();
                            }
                        });
                log("hooked ActivityStreamPlayer HD button");
            } catch (Throwable t) {
                log("HD button hook failed: " + t);
            }
            hookHdFlagUnlock(player, true);
        }

        Class<?> detail = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.activities.ActivityDetailNew", cl);
        if (detail != null) {
            // Keeps the HD download option and the extra handed to the player
            // consistent with the (possibly guest) HD URL we unlocked.
            hookHdFlagUnlock(detail, false);
        }

        Class<?> userSession = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.utils.UserSession", cl);
        if (userSession == null) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(userSession, "isLoggedIn", Context.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(HD_TAP.get())
                                    && !Boolean.TRUE.equals(param.getResult())) {
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    });
            log("HD login gate bypassed for the player only");
        } catch (Throwable t) {
            log("isLoggedIn hook failed: " + t);
        }
    }

    /**
     * Server-driven "HD available" flag also hides the quality switch for
     * guests. When a decrypted HD URL is present we flip the flag back on and,
     * for the player, re-show the quality pill so HD is reachable.
     */
    private void hookHdFlagUnlock(Class<?> cls, final boolean showQualityButton) {
        try {
            XposedHelpers.findAndHookMethod(cls, "onCreate", Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object hd = XposedHelpers.getObjectField(
                                        param.thisObject, "str_url_hd");
                                if (!(hd instanceof String)
                                        || ((String) hd).trim().isEmpty()) {
                                    return;
                                }
                                Field flag = XposedHelpers.findField(
                                        param.thisObject.getClass(), "is_hd_available");
                                if (flag.getType() == boolean.class) {
                                    flag.setBoolean(param.thisObject, true);
                                } else {
                                    flag.set(param.thisObject, Boolean.TRUE);
                                }
                                if (!showQualityButton
                                        || !XposedHelpers.getBooleanField(
                                                param.thisObject, "position_in_sd")) {
                                    return;
                                }
                                Activity activity = (Activity) param.thisObject;
                                int id = activity.getResources()
                                        .getIdentifier("load_sd", "id", PKG);
                                View pill = id == 0 ? null : activity.findViewById(id);
                                if (pill != null) {
                                    pill.setVisibility(View.VISIBLE);
                                    pill.setEnabled(true);
                                    pill.setAlpha(1.0f);
                                }
                            } catch (Throwable t) {
                                log("HD flag unlock failed: " + t);
                            }
                        }
                    });
            log("HD flag unlock installed on " + cls.getSimpleName());
        } catch (Throwable t) {
            log("HD flag hook failed for " + cls.getName() + ": " + t);
        }
    }

    // ------------------------------------------------------------------
    // Default stream quality (HD) + fallback toast
    // ------------------------------------------------------------------

    private void hookDefaultHd(ClassLoader cl) {
        Class<?> player = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.activities.ActivityStreamPlayer", cl);
        if (player == null) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(player, "initVideo", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object self = param.thisObject;
                        if (XposedHelpers.getBooleanField(self, "isLocal")) {
                            return;
                        }
                        String sd = stringField(self, "str_url");
                        String hd = stringField(self, "str_url_hd");
                        if (hd.isEmpty() || hd.equals(sd)) {
                            toast(self, "Stream HD tidak ditemukan, memutar SD");
                            return;
                        }
                        if (!XposedHelpers.getBooleanField(self, "position_in_sd")) {
                            return;
                        }
                        // Run the app's own HD path once, right after the SD
                        // player is created, so the first frame is already HD.
                        HD_TAP.set(Boolean.TRUE);
                        try {
                            XposedHelpers.callMethod(self, "lambda$onCreate$1",
                                    new Object[]{new View((Context) self)});
                        } finally {
                            HD_TAP.remove();
                        }
                        log("started playback in HD by default");
                    } catch (Throwable t) {
                        log("default HD switch failed: " + t);
                    }
                }
            });
            log("hooked ActivityStreamPlayer#initVideo for default HD");
        } catch (Throwable t) {
            log("initVideo hook failed: " + t);
        }
        hookHdErrorFallback(cl);
    }

    /**
     * When the HD source is present but unplayable (dead/expired CDN URL),
     * resume on SD with a toast instead of dumping the user into the error
     * dialog. Expired-link errors are left to the app's own refresh flow.
     */
    private void hookHdErrorFallback(ClassLoader cl) {
        Class<?> listener = XposedHelpers.findClassIfExists("defpackage.pc", cl);
        if (listener == null) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(listener, "onPlayerError", "defpackage.iw2",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object activity = XposedHelpers.getObjectField(
                                        param.thisObject, "c");
                                if (activity == null
                                        || XposedHelpers.getBooleanField(activity, "isLocal")
                                        || XposedHelpers.getBooleanField(
                                                activity, "position_in_sd")) {
                                    return;
                                }
                                boolean expired = false;
                                try {
                                    expired = Boolean.TRUE.equals(
                                            XposedHelpers.callStaticMethod(
                                                    activity.getClass(), "isExpiredLink",
                                                    param.args[0]));
                                } catch (Throwable ignored) {
                                    // If the helper is missing, prefer the SD
                                    // fallback over the error dialog.
                                }
                                if (expired && !XposedHelpers.getBooleanField(
                                        activity, "linkRefreshed")) {
                                    return;
                                }
                                log("HD playback failed, falling back to SD");
                                toast(activity, "Stream HD gagal diputar, beralih ke SD");
                                XposedHelpers.callMethod(activity, "lambda$onCreate$0",
                                        new Object[]{new View((Context) activity)});
                                param.setResult(null);
                            } catch (Throwable t) {
                                log("HD fallback failed: " + t);
                            }
                        }
                    });
            log("hooked pc#onPlayerError for HD to SD fallback");
        } catch (Throwable t) {
            log("HD error fallback hook failed: " + t);
        }
    }

    private static String stringField(Object obj, String name) {
        Object value = XposedHelpers.getObjectField(obj, name);
        return value instanceof String ? ((String) value).trim() : "";
    }

    private static void toast(Object activity, String message) {
        try {
            Toast.makeText((Context) activity, message, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            log("toast failed: " + t);
        }
    }

    // ------------------------------------------------------------------
    // Notification prompts
    // ------------------------------------------------------------------

    private void hookNotificationPrompts(ClassLoader cl) {
        Class<?> main = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.activities.MainActivity", cl);
        if (main != null) {
            hookVoid(main, "askNotificationPermission");
            log("disabled MainActivity notification permission dialog");
        }

        Class<?> notif = XposedHelpers.findClassIfExists(
                "com.stream.newdrakorid.utils.NotifPrompt", cl);
        if (notif != null) {
            hookFalse(notif, "shouldShow", Context.class);
            hookVoid(notif, "enable", Activity.class, "defpackage.qa");
            hookVoid(notif, "onResult", Activity.class, boolean.class);
            log("disabled NotifPrompt card/permission request");
        }
    }

    // ------------------------------------------------------------------
    // Small hook helpers
    // ------------------------------------------------------------------

    /** Replace a method's result before it runs. Pass null for void methods. */
    private void hookResult(Class<?> cls, String method, final Object forced, Object... paramTypes) {
        try {
            Object[] args = new Object[paramTypes.length + 1];
            System.arraycopy(paramTypes, 0, args, 0, paramTypes.length);
            args[paramTypes.length] = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(forced);
                }
            };
            XposedHelpers.findAndHookMethod(cls, method, args);
        } catch (Throwable t) {
            log("hook " + cls.getName() + "#" + method + " failed: " + t);
        }
    }

    private void hookVoid(Class<?> cls, String method, Object... paramTypes) {
        hookResult(cls, method, null, paramTypes);
    }

    private void hookFalse(Class<?> cls, String method, Object... paramTypes) {
        hookResult(cls, method, Boolean.FALSE, paramTypes);
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + ": " + msg);
    }
}

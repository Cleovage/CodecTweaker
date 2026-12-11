package com.lhdcprobe;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.LocaleList;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import java.util.Locale;

/**
 * Manages app language selection (English / Chinese):
 * - On first launch, detects device system language and sets Chinese ("zh") or English ("en").
 * - Allows runtime toggling via Settings and applies locales through AppCompatDelegate.
 * - Provides localized context lookup so background services and Core also format strings
 *   in the selected app language on all API levels (26+).
 */
public final class LocaleHelper {

    public static final String LANG_EN = "en";
    public static final String LANG_ZH = "zh";
    public static final String KEY_APP_LANGUAGE = "app_language";

    private LocaleHelper() {
    }

    /** Returns true if the device system locale is Chinese. */
    public static boolean isSystemChinese() {
        Locale sys = getSystemLocale();
        return sys != null && "zh".equalsIgnoreCase(sys.getLanguage());
    }

    private static Locale getSystemLocale() {
        try {
            LocaleList locales = Resources.getSystem().getConfiguration().getLocales();
            if (locales != null && !locales.isEmpty()) {
                return locales.get(0);
            }
        } catch (Throwable ignored) {
        }
        return Locale.getDefault();
    }

    /**
     * Initializes language preference on first app open by detecting the device language:
     * Chinese if the device language is Chinese, otherwise English.
     */
    public static String initAndGetLanguage(Context context) {
        SharedPreferences sp = Config.sp(context);
        String saved = sp.getString(KEY_APP_LANGUAGE, null);
        if (saved == null || (!LANG_EN.equals(saved) && !LANG_ZH.equals(saved))) {
            saved = isSystemChinese() ? LANG_ZH : LANG_EN;
            sp.edit().putString(KEY_APP_LANGUAGE, saved).apply();
        }
        return saved;
    }

    /** Returns the saved app language ("en" or "zh"), initializing from device locale if unset. */
    public static String getLanguage(Context context) {
        return initAndGetLanguage(context);
    }

    public static boolean isChinese(Context context) {
        return LANG_ZH.equals(getLanguage(context));
    }

    /** Persists the selected language and updates AppCompat application locales. */
    public static void setLanguage(Context context, String lang) {
        String normalized = LANG_ZH.equals(lang) ? LANG_ZH : LANG_EN;
        Config.sp(context).edit().putString(KEY_APP_LANGUAGE, normalized).apply();
        apply(normalized);
    }

    /** Applies the given language tag via AppCompatDelegate. */
    public static void apply(String lang) {
        String normalized = LANG_ZH.equals(lang) ? LANG_ZH : LANG_EN;
        LocaleListCompat desired = LocaleListCompat.forLanguageTags(normalized);
        LocaleListCompat current = AppCompatDelegate.getApplicationLocales();
        if (!desired.equals(current)) {
            AppCompatDelegate.setApplicationLocales(desired);
        }
    }

    /**
     * Returns a Context configured with the currently selected app language,
     * ensuring Services and Application-context callers resolve the right strings on API 26-32+.
     */
    public static Context localizedContext(Context context) {
        String lang = getLanguage(context);
        Locale target = LANG_ZH.equals(lang) ? Locale.SIMPLIFIED_CHINESE : Locale.ENGLISH;
        Configuration config = new Configuration(context.getResources().getConfiguration());
        config.setLocale(target);
        return context.createConfigurationContext(config);
    }

    /** Returns a Context configured for the device system language (for System Settings UI matching). */
    public static Context systemLocalizedContext(Context context) {
        Locale target = isSystemChinese() ? Locale.SIMPLIFIED_CHINESE : Locale.ENGLISH;
        Configuration config = new Configuration(context.getResources().getConfiguration());
        config.setLocale(target);
        return context.createConfigurationContext(config);
    }

    public static String getString(Context context, int resId) {
        return localizedContext(context).getString(resId);
    }

    public static String getString(Context context, int resId, Object... args) {
        return localizedContext(context).getString(resId, args);
    }
}

package android.content.res;

import java.util.Locale;

public class Configuration {
    public static final int UI_MODE_NIGHT_MASK = 0x30;
    public static final int UI_MODE_NIGHT_NO = 0x10;
    public static final int UI_MODE_NIGHT_YES = 0x20;

    public int uiMode;
    public int densityDpi;
    public int orientation;
    public float fontScale;
    public Locale locale;
    // Explicit mutable diagnostic member: models Configuration-owned nested state.
    public int[] bounds = new int[] { 0, 0, 1080, 2400 };

    public Configuration() {}

    public Configuration(Configuration other) {
        uiMode = other.uiMode;
        densityDpi = other.densityDpi;
        orientation = other.orientation;
        fontScale = other.fontScale;
        locale = other.locale;
        bounds = other.bounds.clone();
    }

    public int updateFrom(Configuration other) {
        if (other.uiMode != 0) uiMode = other.uiMode;
        if (other.densityDpi != 0) densityDpi = other.densityDpi;
        if (other.orientation != 0) orientation = other.orientation;
        if (other.fontScale != 0) fontScale = other.fontScale;
        if (other.locale != null) locale = other.locale;
        bounds = other.bounds.clone();
        return 1;
    }

    public void setLocale(Locale locale) { this.locale = locale; }
}

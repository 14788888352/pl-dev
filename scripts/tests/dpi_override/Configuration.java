package android.content.res;

import java.util.Locale;

public class Configuration {
    public int densityDpi = 320;
    public int screenWidthDp = 540;
    public int screenHeightDp = 1200;
    public int smallestScreenWidthDp = 540;
    public int orientation = 1;
    public float fontScale = 1f;
    public Locale locale = Locale.SIMPLIFIED_CHINESE;

    public Configuration() {}
    public Configuration(Configuration other) {
        densityDpi = other.densityDpi;
        screenWidthDp = other.screenWidthDp;
        screenHeightDp = other.screenHeightDp;
        smallestScreenWidthDp = other.smallestScreenWidthDp;
        orientation = other.orientation;
        fontScale = other.fontScale;
        locale = other.locale;
    }
}

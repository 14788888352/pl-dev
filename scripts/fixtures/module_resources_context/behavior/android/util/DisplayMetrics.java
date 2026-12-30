package android.util;

public class DisplayMetrics {
    public int widthPixels = 1080;
    public int heightPixels = 2400;
    public int densityDpi = 420;
    public float density = 2.625f;
    public float scaledDensity = 2.625f;
    public float xdpi = 420f;
    public float ydpi = 420f;

    public void setTo(DisplayMetrics other) {
        widthPixels = other.widthPixels;
        heightPixels = other.heightPixels;
        densityDpi = other.densityDpi;
        density = other.density;
        scaledDensity = other.scaledDensity;
        xdpi = other.xdpi;
        ydpi = other.ydpi;
    }
}

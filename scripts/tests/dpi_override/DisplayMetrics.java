package android.util;

public class DisplayMetrics {
    public int densityDpi = 320;
    public float density = 2f;
    public float scaledDensity = 2f;
    public float xdpi = 411.5f;
    public float ydpi = 412.5f;
    public int widthPixels = 1080;
    public int heightPixels = 2400;

    public void setTo(DisplayMetrics other) {
        densityDpi = other.densityDpi;
        density = other.density;
        scaledDensity = other.scaledDensity;
        xdpi = other.xdpi;
        ydpi = other.ydpi;
        widthPixels = other.widthPixels;
        heightPixels = other.heightPixels;
    }
}

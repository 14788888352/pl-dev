package android.graphics;
public class Color {
    public static final int RED=0xffff0000;
    public static int parseColor(String s) {
        String v=s.startsWith("#")?s.substring(1):s;
        if(v.length()!=6&&v.length()!=8) throw new IllegalArgumentException(s);
        long n=Long.parseLong(v,16); return (int)(v.length()==6?(0xff000000L|n):n);
    }
    public static int alpha(int c) { return c>>>24; }
    public static int red(int c) { return c>>16&255; }
    public static int green(int c) { return c>>8&255; }
    public static int blue(int c) { return c&255; }
    public static int argb(int a,int r,int g,int b) { return a<<24|r<<16|g<<8|b; }
}

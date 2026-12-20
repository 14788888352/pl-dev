package android.content;
public class Intent {
    public static final int FLAG_ACTIVITY_CLEAR_TOP=0x04000000, FLAG_ACTIVITY_NEW_TASK=0x10000000;
    public ComponentName component;
    public int flags;
    public final java.util.Map<String,Object> extras = new java.util.HashMap<>();
    public Intent setComponent(ComponentName c) { component=c; return this; }
    public Intent putExtra(String k, String v) { extras.put(k,v); return this; }
    public Intent putExtra(String k, int v) { extras.put(k,v); return this; }
    public Intent addFlags(int v) { flags|=v; return this; }
}

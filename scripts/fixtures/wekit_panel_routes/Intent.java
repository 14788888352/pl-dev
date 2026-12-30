package android.content;
public class Intent {
    public static final String ACTION_VIEW = "android.intent.action.VIEW";
    public String target, action;
    public android.net.Uri uri;
    public final java.util.Map<String,Object> extras = new java.util.HashMap<>();
    public Intent() {}
    public Intent(String action, android.net.Uri uri) { this.action=action; this.uri=uri; }
    public Intent setClassName(Context context, String name) { target=name; return this; }
    public Intent putExtra(String key,String value) { extras.put(key,value); return this; }
    public Intent putExtra(String key,boolean value) { extras.put(key,value); return this; }
}

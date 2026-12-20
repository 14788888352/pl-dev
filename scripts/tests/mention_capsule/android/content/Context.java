package android.content;
import android.content.res.Resources;
public class Context {
    private final Resources resources = new Resources();
    public final java.util.List<Intent> started = new java.util.ArrayList<>();
    public Resources getResources() { return resources; }
    public String getPackageName() { return "com.tencent.mm"; }
    public void startActivity(Intent intent) { started.add(intent); }
}

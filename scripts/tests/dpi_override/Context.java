package android.content;

import android.content.res.Resources;

public class Context {
    private final String packageName;
    private final Resources resources;
    public Context() { this("com.tencent.mm", new Resources()); }
    public Context(String packageName, Resources resources) {
        this.packageName = packageName;
        this.resources = resources;
    }
    public String getPackageName() { return packageName; }
    public Resources getResources() { return resources; }
}

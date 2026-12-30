package t.mma.resources.fixture;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class Fixture {
    public static ApplicationInfo trustedInfo() {
        ApplicationInfo info = new ApplicationInfo();
        info.packageName = "t.mma";
        info.sourceDir = "/data/app/trusted/base.apk";
        info.publicSourceDir = "/data/app/trusted/public.apk";
        info.splitNames = new String[] { "config.zh" };
        info.splitSourceDirs = new String[] { "/data/app/trusted/split.apk" };
        info.splitPublicSourceDirs = new String[] { "/data/app/trusted/public-split.apk" };
        info.sharedLibraryFiles = new String[] { "/system/framework/shared.jar" };
        info.processName = "t.mma";
        info.uid = 10234;
        return info;
    }

    public static Resources resources(String owner) {
        Configuration config = new Configuration();
        config.uiMode = Configuration.UI_MODE_NIGHT_NO;
        config.fontScale = 1.1f;
        config.densityDpi = 420;
        config.orientation = 1;
        config.locale = Locale.SIMPLIFIED_CHINESE;
        return new Resources(new AssetManager(owner), new DisplayMetrics(), config);
    }

    public static final class PM extends PackageManager {
        public final PackageInfo info = new PackageInfo();
        public Resources moduleResources = resources("t.mma");
        public final List<ApplicationInfo> receivedInfo = new ArrayList<>();
        public final List<String> resourceNames = new ArrayList<>();
        public final List<String> packageQueries = new ArrayList<>();
        public final List<String> applicationQueries = new ArrayList<>();
        public boolean hidden;
        public boolean poisonReceivedArrays;
        public RuntimeException infoFailure;
        public RuntimeException versionFailure;

        @Override public Resources getResourcesForApplication(ApplicationInfo app) {
            receivedInfo.add(app);
            if (infoFailure != null) throw infoFailure;
            if (poisonReceivedArrays) {
                if (app.splitNames != null) app.splitNames[0] = "pm.mutated.split";
                if (app.splitSourceDirs != null) app.splitSourceDirs[0] = "/pm/mutated-source.apk";
                if (app.splitPublicSourceDirs != null) app.splitPublicSourceDirs[0] = "/pm/mutated-public.apk";
                if (app.sharedLibraryFiles != null) app.sharedLibraryFiles[0] = "/pm/mutated-library.jar";
                app.sourceDir = "/pm/mutated-base.apk";
            }
            return moduleResources;
        }

        @Override public Resources getResourcesForApplication(String name) throws NameNotFoundException {
            resourceNames.add(name);
            if (hidden) throw new NameNotFoundException("module-hidden-to-name-resource-query");
            return moduleResources;
        }

        @Override public PackageInfo getPackageInfo(String name, int flags) {
            packageQueries.add(name);
            if (versionFailure != null) throw versionFailure;
            return info;
        }

        @Override public ApplicationInfo getApplicationInfo(String name, int flags) throws NameNotFoundException {
            applicationQueries.add(name);
            throw new NameNotFoundException("module-metadata-name-query-is-never-trusted");
        }
    }

    public static final class Host extends Context {
        public String name = "com.tencent.mm";
        public final PM pm = new PM();
        public final Resources hostResources = resources("com.tencent.mm");
        public final Resources.Theme hostTheme = hostResources.newTheme();
        public final Context application = this;
        public final Object service = new Object();
        public final SharedPreferences preferences = new SharedPreferences() {};
        public final File directory = new File("/host/files");
        public final ClassLoader loader = new ClassLoader() {};
        public int packageCalls;
        public int applicationCalls;
        public int configurationCalls;
        public String requestedPackage;
        public int requestedFlags;
        public int applicationFlags;
        public Throwable packageFailure;
        public RuntimeException resourcesFailure;
        public Context visibleModule;
        public Snapshot createdApplicationContext;

        public Host() {
            visibleModule = new Snapshot(this, "t.mma", pm.moduleResources,
                new Configuration(pm.moduleResources.getConfiguration()));
        }

        @Override public String getPackageName() { return name; }
        @Override public PM getPackageManager() { return pm; }
        @Override public Resources getResources() {
            if (resourcesFailure != null) throw resourcesFailure;
            return hostResources;
        }
        @Override public Resources.Theme getTheme() { return hostTheme; }
        @Override public Context getApplicationContext() { return application; }
        @Override public ClassLoader getClassLoader() { return loader; }
        @Override public Object getSystemService(String name) { return service; }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) { return preferences; }
        @Override public File getFilesDir() { return directory; }
        @Override public Context createPackageContext(String name, int flags) throws PackageManager.NameNotFoundException {
            packageCalls++;
            requestedPackage = name;
            requestedFlags = flags;
            if (packageFailure instanceof PackageManager.NameNotFoundException) {
                if (packageCalls > 1) throw new PackageManager.NameNotFoundException("module-hidden-to-package-name-context");
                throw (PackageManager.NameNotFoundException) packageFailure;
            }
            if (packageFailure instanceof RuntimeException) throw (RuntimeException) packageFailure;
            if (packageFailure instanceof Error) throw (Error) packageFailure;
            if (packageFailure != null) throw new AssertionError("fixture unsupported failure", packageFailure);
            return visibleModule;
        }
        @Override public Context createConfigurationContext(Configuration configuration) {
            configurationCalls++;
            return new Snapshot(this, name, hostResources, configuration);
        }
        @Override public Context createApplicationContext(ApplicationInfo info, int flags) {
            applicationCalls++;
            applicationFlags = flags;
            Resources loaded = pm.getResourcesForApplication(info);
            createdApplicationContext = new Snapshot(this, info.packageName, loaded, loaded.getConfiguration());
            return createdApplicationContext;
        }
    }

    public static final class Snapshot extends ContextWrapper {
        public final String name;
        public final Resources owned;
        public final Resources.Theme ownedTheme;
        public int configurationCalls;
        public Configuration receivedConfiguration;
        public Snapshot configuredContext;
        public final Object configuredService = new Object();

        public Snapshot(Context host, String name, Resources source, Configuration configuration) {
            super(host);
            this.name = name;
            DisplayMetrics metrics = new DisplayMetrics();
            metrics.setTo(source.getDisplayMetrics());
            owned = new Resources(source.getAssets().isolatedConfiguration(), metrics, new Configuration(configuration));
            ownedTheme = owned.newTheme();
            boolean dark = (configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            ownedTheme.applyStyle(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar, true);
        }
        @Override public String getPackageName() { return name; }
        @Override public Resources getResources() { return owned; }
        @Override public AssetManager getAssets() { return owned.getAssets(); }
        @Override public Resources.Theme getTheme() { return ownedTheme; }
        @Override public Object getSystemService(String name) { return configuredService; }
        @Override public Context createConfigurationContext(Configuration configuration) {
            configurationCalls++;
            receivedConfiguration = configuration;
            configuredContext = new Snapshot(getBaseContext(), name, owned, configuration);
            return configuredContext;
        }
    }
}

package android.content.res;

import android.util.DisplayMetrics;
import java.util.ArrayList;
import java.util.List;

public class Resources {
    private final AssetManager assets;
    private final DisplayMetrics metrics;
    private final Configuration configuration;
    public int themesCreated;

    public Resources(AssetManager assets, DisplayMetrics metrics, Configuration configuration) {
        // Retain arguments so the helper, rather than the fixture, must copy them.
        this.assets = assets;
        this.metrics = metrics;
        this.configuration = configuration;
        // Models the native AssetManager configuration state shared by bare Resources.
        if (configuration.locale != null) assets.selectedLanguage = configuration.locale.getLanguage();
    }

    public AssetManager getAssets() { return assets; }
    public DisplayMetrics getDisplayMetrics() { return metrics; }
    public Configuration getConfiguration() { return configuration; }

    public String getResourcePackageName(int id) {
        assets.lookedUpIds.add(id);
        if (assets.lookupFailure != null) throw assets.lookupFailure;
        if (id != t.mma.R.string.app_name && id != t.mma.R.string.feature_home_side_panel_name)
            throw new NotFoundException("unexpected-id:" + id);
        return assets.owner;
    }

    public String getString(int id) {
        if (id != t.mma.R.string.app_name) throw new NotFoundException("unexpected-string:" + id);
        return "zh".equals(assets.selectedLanguage) ? "模块中文" : "Module English";
    }

    public Theme newTheme() {
        themesCreated++;
        return new Theme(this);
    }

    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String message) { super(message); }
    }

    public static final class Theme {
        private final Resources resources;
        public final List<Integer> styles = new ArrayList<>();
        public boolean forced;

        Theme(Resources resources) { this.resources = resources; }
        public Resources getResources() { return resources; }
        public void applyStyle(int style, boolean force) {
            styles.add(style);
            forced = force;
        }
    }
}

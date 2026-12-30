package android.view;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Resources;

public class ContextThemeWrapper extends ContextWrapper {
    private final int style;
    private Resources.Theme theme;

    public ContextThemeWrapper(Context base, int style) {
        super(base);
        this.style = style;
    }

    @Override public Resources.Theme getTheme() {
        if (theme == null) {
            theme = getResources().newTheme();
            theme.applyStyle(style, true);
        }
        return theme;
    }
}

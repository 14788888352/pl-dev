package t.mma.hooks.api.ui;

public final class WeChatLifecycleApi {
    public interface Listener { void onActivityEvent(ActivityEvent event); }
    public static final class ActivityEvent {
        public android.app.Activity activity;
        public boolean isResume() { return false; }
        public boolean isPause() { return false; }
        public boolean isDestroy() { return false; }
    }
    public final class Subscription { public void unsubscribe() {} }
    public Subscription subscribe(Listener listener) { return null; }
}

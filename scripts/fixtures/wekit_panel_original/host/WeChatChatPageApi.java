package t.mma.hooks.api.ui;

public final class WeChatChatPageApi {
    public interface Listener { void onChatPageChanged(ChatPageEvent event); }
    public static final class ChatPageEvent { public boolean isEnter() { return false; } }
    public final class Subscription { public void unsubscribe() {} }
    public Subscription subscribe(Listener listener) { return null; }
    public boolean isInChatPage() { return false; }
}

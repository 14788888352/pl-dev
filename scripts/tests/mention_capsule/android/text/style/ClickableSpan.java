package android.text.style;
public abstract class ClickableSpan extends CharacterStyle {
    public abstract void onClick(android.view.View view);
    public void updateDrawState(android.text.TextPaint paint) { paint.setUnderlineText(true); }
}

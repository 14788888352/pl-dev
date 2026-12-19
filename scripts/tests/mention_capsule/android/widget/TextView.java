package android.widget;
import android.content.Context;
import android.text.Layout;
import android.text.TextPaint;
public class TextView extends android.view.View {
    private CharSequence text="";
    private Layout layout;
    private final TextPaint paint=new TextPaint();
    public TextView(Context context) { super(context); }
    public CharSequence getText() { return text; }
    public void setText(CharSequence value) { text=value; }
    public Layout getLayout() { return layout; }
    public void setLayout(Layout value) { layout=value; }
    public TextPaint getPaint() { return paint; }
    public int getTotalPaddingLeft() { return getPaddingLeft(); }
    public int getTotalPaddingTop() { return getPaddingTop(); }
    public int getExtendedPaddingTop() { return getPaddingTop(); }
    protected void onDraw(android.graphics.Canvas c) { super.onDraw(c); }
    public enum BufferType { NORMAL, SPANNABLE, EDITABLE }
}

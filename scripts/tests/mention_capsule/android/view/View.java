package android.view;
import android.content.Context;
import android.content.res.Resources;
public class View {
    private final Context context;
    private int paddingLeft, paddingTop, scrollX, scrollY;
    public View(Context context) { this.context=context; }
    public Context getContext() { return context; }
    public Resources getResources() { return context.getResources(); }
    public int getPaddingLeft() { return paddingLeft; }
    public int getPaddingTop() { return paddingTop; }
    public void setPadding(int l,int t,int r,int b) { paddingLeft=l; paddingTop=t; }
    public int getScrollX() { return scrollX; }
    public int getScrollY() { return scrollY; }
    public void scrollTo(int x,int y) { scrollX=x; scrollY=y; }
    protected void onDraw(android.graphics.Canvas c) {}
}

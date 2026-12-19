package android.graphics;
public class Path {
    public RectF bounds=new RectF();
    public void computeBounds(RectF out,boolean exact) { out.left=bounds.left;out.top=bounds.top;out.right=bounds.right;out.bottom=bounds.bottom; }
}

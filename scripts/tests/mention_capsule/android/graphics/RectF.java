package android.graphics;
public class RectF {
    public float left,top,right,bottom;
    public RectF() {}
    public RectF(float l,float t,float r,float b) { left=l;top=t;right=r;bottom=b; }
    public RectF(RectF r) { this(r.left,r.top,r.right,r.bottom); }
    public boolean contains(float x,float y) { return x>=left&&x<right&&y>=top&&y<bottom; }
    public boolean isEmpty() { return left>=right||top>=bottom; }
    public float height() { return bottom-top; }
    public String toString() { return "RectF("+left+","+top+","+right+","+bottom+")"; }
}

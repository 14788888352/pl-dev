package android.graphics;
public class Canvas {
    public static class Round {
        public final RectF rect; public final float rx,ry; public final int color;
        Round(RectF r,float x,float y,int c) { rect=r;rx=x;ry=y;color=c; }
    }
    private final java.util.ArrayList<float[]> stack=new java.util.ArrayList<>();
    private float x,y;
    public boolean failDraw=false;
    public final java.util.List<Round> rounds=new java.util.ArrayList<>();
    public int save() { int count=stack.size()+1;stack.add(new float[]{x,y});return count; }
    public void restoreToCount(int count) { while(stack.size()>=count) { float[] xy=stack.remove(stack.size()-1);x=xy[0];y=xy[1]; } }
    public void translate(float dx,float dy) { x+=dx;y+=dy; }
    public int getSaveCount() { return stack.size()+1; }
    public float getTranslateX() { return x; }
    public float getTranslateY() { return y; }
    public void drawRoundRect(RectF rect,float rx,float ry,Paint paint) {
        if(failDraw) throw new IllegalStateException("draw failed");
        rounds.add(new Round(new RectF(rect.left+x,rect.top+y,rect.right+x,rect.bottom+y),rx,ry,paint.getColor()));
    }
}

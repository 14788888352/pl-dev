package android.view;
public class MotionEvent {
    public static final int ACTION_DOWN=0,ACTION_UP=1,ACTION_MOVE=2,ACTION_CANCEL=3;
    private final int action; private final float x,y; private final long time;
    public MotionEvent(int a,float x,float y,long t) { action=a; this.x=x; this.y=y; time=t; }
    public int getActionMasked() { return action; }
    public float getX() { return x; }
    public float getY() { return y; }
    public long getEventTime() { return time; }
}

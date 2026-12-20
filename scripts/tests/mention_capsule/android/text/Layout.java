package android.text;
import android.graphics.Path;
import android.graphics.RectF;
public class Layout {
    private final CharSequence text;
    private final int[] starts;
    private final float width;
    public boolean rtl=false;
    public Layout(CharSequence text,int[] lineStarts,float charWidth) { this.text=text;starts=lineStarts;width=charWidth; }
    public CharSequence getText() { return text; }
    public int getLineCount() { return starts.length; }
    public int getHeight() { return starts.length*20; }
    public int getLineForOffset(int offset) { for(int i=starts.length-1;i>=0;i--) if(offset>=starts[i]) return i;return 0; }
    public int getLineForVertical(int y) { return Math.max(0,Math.min(starts.length-1,y/20)); }
    public int getLineStart(int line) { return starts[line]; }
    public int getLineEnd(int line) { return line+1<starts.length?starts[line+1]:text.length(); }
    public int getLineTop(int line) { return line*20; }
    public int getLineBottom(int line) { return (line+1)*20; }
    public float getLineLeft(int line) { return 0; }
    public float getLineRight(int line) { return (getLineEnd(line)-getLineStart(line))*width; }
    public int getOffsetForHorizontal(int line,float x) { return Math.max(getLineStart(line),Math.min(getLineEnd(line),(int)(x/width)+getLineStart(line))); }
    public void getSelectionPath(int start,int end,Path path) {
        if(start<0||end>text.length()) throw new IndexOutOfBoundsException();
        int line=getLineForOffset(start);
        float left=(start-starts[line])*width,right=(end-starts[line])*width;
        if(rtl) { float endX=getLineRight(line);path.bounds=new RectF(endX-right,getLineTop(line),endX-left,getLineBottom(line)); }
        else path.bounds=new RectF(left,getLineTop(line),right,getLineBottom(line));
    }
}

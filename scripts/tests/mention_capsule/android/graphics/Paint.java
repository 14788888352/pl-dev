package android.graphics;
public class Paint {
    public static final int ANTI_ALIAS_FLAG=1;
    public enum Style { FILL, STROKE }
    private float textSize=14f;
    private Object typeface,shader;
    private int color;
    private Style style=Style.FILL;
    private boolean underline;
    public Paint() {}
    public Paint(int flags) {}
    public float getTextSize() { return textSize; }
    public void setTextSize(float value) { textSize=value; }
    public Object getTypeface() { return typeface; }
    public void setTypeface(Object v) { typeface=v; }
    public Object getShader() { return shader; }
    public void setShader(Object v) { shader=v; }
    public int getColor() { return color; }
    public void setColor(int v) { color=v; }
    public Style getStyle() { return style; }
    public void setStyle(Style s) { style=s; }
    public boolean isUnderlineText() { return underline; }
    public void setUnderlineText(boolean value) { underline=value; }
}

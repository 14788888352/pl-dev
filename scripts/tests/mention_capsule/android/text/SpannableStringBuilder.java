package android.text;
public class SpannableStringBuilder implements Spanned {
    private static class Span { Object value;int start,end,flags;Span(Object v,int s,int e,int f) { value=v;start=s;end=e;flags=f; } }
    private final String text;
    private final java.util.List<Span> spans=new java.util.ArrayList<>();
    public SpannableStringBuilder(CharSequence source) {
        text=source.toString();
        if(source instanceof Spanned s) for(Object span:s.getSpans(0,s.length(),Object.class))
            setSpan(span,s.getSpanStart(span),s.getSpanEnd(span),s.getSpanFlags(span));
    }
    public int length() { return text.length(); }
    public char charAt(int i) { return text.charAt(i); }
    public CharSequence subSequence(int s,int e) { return text.substring(s,e); }
    public String toString() { return text; }
    public void setSpan(Object value,int start,int end,int flags) { removeSpan(value);spans.add(new Span(value,start,end,flags)); }
    public void removeSpan(Object value) { spans.removeIf(s->s.value==value); }
    @SuppressWarnings("unchecked") public <T> T[] getSpans(int start,int end,Class<T> kind) {
        java.util.List<T> found=new java.util.ArrayList<>();
        for(Span s:spans) if(kind.isInstance(s.value)&&s.start<=end&&s.end>=start&&
            (start==end||s.start<end&&s.end>start)) found.add(kind.cast(s.value));
        return found.toArray((T[])java.lang.reflect.Array.newInstance(kind,found.size()));
    }
    public int getSpanStart(Object value) { return spans.stream().filter(s->s.value==value).map(s->s.start).findFirst().orElse(-1); }
    public int getSpanEnd(Object value) { return spans.stream().filter(s->s.value==value).map(s->s.end).findFirst().orElse(-1); }
    public int getSpanFlags(Object value) { return spans.stream().filter(s->s.value==value).map(s->s.flags).findFirst().orElse(0); }
}

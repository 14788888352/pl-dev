package android.text;
public interface Spanned extends CharSequence {
    int SPAN_EXCLUSIVE_EXCLUSIVE=33;
    <T> T[] getSpans(int start,int end,Class<T> kind);
    int getSpanStart(Object span);
    int getSpanEnd(Object span);
    int getSpanFlags(Object span);
}

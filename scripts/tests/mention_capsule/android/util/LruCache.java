package android.util;
public class LruCache<K,V> {
    private final int max;
    private final java.util.LinkedHashMap<K,V> values = new java.util.LinkedHashMap<>(16,0.75f,true);
    public LruCache(int maximum) { max=maximum; }
    public V get(K key) { return values.get(key); }
    public V put(K key, V value) {
        V old=values.put(key,value);
        while(values.size()>max) values.remove(values.keySet().iterator().next());
        return old;
    }
}

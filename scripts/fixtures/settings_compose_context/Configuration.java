package android.content.res;
public class Configuration {
 public int generation;
 public Configuration() {}
 public Configuration(Configuration other) { generation=other.generation; }
 @Override public boolean equals(Object other) { return other instanceof Configuration && ((Configuration)other).generation==generation; }
 @Override public int hashCode() { return generation; }
}

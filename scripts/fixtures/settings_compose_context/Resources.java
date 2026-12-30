package android.content.res;
public class Resources {
 public final String owner; public final Configuration configuration;
 public Resources(String owner, Configuration config) { this.owner=owner; configuration=config; }
 public Configuration getConfiguration() { return configuration; }
 public static class Theme { public final String owner; public Theme(String value) { owner=value; } }
}

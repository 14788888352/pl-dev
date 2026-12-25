package bsh.loader;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public class BshLoaderHelper {
    private static final ConcurrentMap<GeneratedClassKey, Class<?>> clazzMap = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, ClassLoader> loaderMap = new ConcurrentHashMap<>();

    /** Generated classes belong to an exact loader, not its possibly colliding id. */
    private static final class GeneratedClassKey {
        private final String name;
        private final String md5;
        private final ClassLoader parentLoader;

        private GeneratedClassKey(String name, String md5, ClassLoader parentLoader) {
            this.name = name;
            this.md5 = md5;
            this.parentLoader = parentLoader;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * name.hashCode() + md5.hashCode()) + System.identityHashCode(parentLoader);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof GeneratedClassKey)) return false;
            GeneratedClassKey key = (GeneratedClassKey) other;
            return parentLoader == key.parentLoader && name.equals(key.name) && md5.equals(key.md5);
        }
    }

    private static String buildLoaderKey(String type, String md5, ClassLoader parentLoader) {
        final int parentId = System.identityHashCode(parentLoader);
        return type + "#" + md5 + "#" + parentId;
    }

    public static Class<?> getClassByCode(String name, byte[] code, ClassLoader parentLoader) {
        final String md5 = DataUtil.getMd5ByBytes(code);
        if (md5 == null) {
            throw new bsh.InterpreterError("generated class " + name + ": bytecode fingerprint unavailable");
        }
        final GeneratedClassKey key = new GeneratedClassKey(name, md5, parentLoader);
        return clazzMap.computeIfAbsent(key, k -> {
            try {
                ClassLoader classLoader = new BshConvertHelper().convertClassToLoader(name, code, parentLoader);
                return classLoader.loadClass(name);
            } catch (Exception | LinkageError e) {
                // Preserve the dex/ART failure instead of turning it into a later
                // ConcurrentHashMap null-value failure in ClassManagerImpl.
                throw new bsh.InterpreterError("generated class " + name + ": conversion or loading failed", e);
            }
        });
    }

    public static Class<?> getClassByCode(String name, byte[] code) {
        return getClassByCode(name, code, BshLoaderHelper.class.getClassLoader());
    }

    /**
     * Drop only generated classes owned by this exact parent. The caller must
     * first stop that owner's generation; independent owners remain usable.
     * External Dex/Jar/Aar loader caching is deliberately unaffected.
     */
    public static Class<?>[] releaseGeneratedClasses(ClassLoader parentLoader) {
        List<Class<?>> released = new ArrayList<>();
        clazzMap.forEach((key, value) -> {
            if (key.parentLoader == parentLoader && clazzMap.remove(key, value)) released.add(value);
        });
        return released.toArray(new Class<?>[0]);
    }

    public static ClassLoader getLoaderByDex(String dexPath, ClassLoader parentLoader) {
        final String md5 = DataUtil.getMd5ByFilePath(dexPath);
        if (md5 == null) return null;
        final String key = buildLoaderKey("dex", md5, parentLoader);
        return loaderMap.computeIfAbsent(key, k -> {
            try {
                return new BshConvertHelper().convertDexToLoader(dexPath, parentLoader);
            } catch (Exception e) {
                System.err.println("[BeanShell] GetLoaderByDex: " + e);
                return null;
            }
        });
    }

    public static ClassLoader getLoaderByJar(String jarPath, ClassLoader parentLoader) {
        final String md5 = DataUtil.getMd5ByFilePath(jarPath);
        if (md5 == null) return null;
        final String key = buildLoaderKey("jar", md5, parentLoader);
        return loaderMap.computeIfAbsent(key, k -> {
            try {
                return new BshConvertHelper().convertJarToLoader(jarPath, parentLoader);
            } catch (Exception e) {
                System.err.println("[BeanShell] GetLoaderByJar: " + e);
                return null;
            }
        });
    }

    public static ClassLoader getLoaderByAar(String aarPath, ClassLoader parentLoader) {
        final String md5 = DataUtil.getMd5ByFilePath(aarPath);
        if (md5 == null) return null;
        final String key = buildLoaderKey("aar", md5, parentLoader);
        return loaderMap.computeIfAbsent(key, k -> {
            try {
                return new BshConvertHelper().convertAarToLoader(aarPath, parentLoader);
            } catch (Exception e) {
                System.err.println("[BeanShell] GetLoaderByAar: " + e);
                return null;
            }
        });
    }
}

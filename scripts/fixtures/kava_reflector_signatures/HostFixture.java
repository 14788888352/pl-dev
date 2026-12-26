package t.mma.reflector.fixture;

/** Small JVM-only host model with overloads and exact primitive signatures. */
public final class HostFixture {
    private HostFixture() {
    }

    public static class Database {
        // Match the actual host descriptor; the native member is never invoked.
        // Reflection enumeration order is deliberately not part of this test.
        private static native boolean isOpened(long nativeHandle);

        public boolean isOpened() {
            return true;
        }
    }

    public static class OnlyParameterHost {
        public boolean isOpened(long nativeHandle) {
            return nativeHandle != 0L;
        }
    }

    public static class Parent {
        public String inherited() {
            return "inherited";
        }

        protected String recursiveProtected() {
            return "protected";
        }
    }

    public static final class Child extends Parent {
        public String declared() {
            return "declared";
        }
    }

    public static final class SignatureHost {
        public static final IllegalStateException ORIGINAL_CAUSE =
                new IllegalStateException("fixture-cause");

        private final int value;
        private final int[] values;

        public SignatureHost(int[] values) {
            this.value = -1;
            this.values = values;
        }

        public SignatureHost(int value) {
            this.value = value;
            this.values = null;
        }

        public int takesInt(int input) {
            return value + input;
        }

        public int takesIntArray(int[] input) {
            return input == null ? -1 : input.length;
        }

        private int hidden(int input) {
            return input * 2;
        }

        public void throwOriginalCause() {
            throw ORIGINAL_CAUSE;
        }

        public int value() {
            return value;
        }

        public int[] values() {
            return values;
        }
    }
}

package sim;

/** Minimal assertion helper for the main-method test classes. */
final class Check {

    private static int failures = 0;

    private Check() {}

    static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + name);
        if (!cond) failures++;
    }

    /** True if r throws a RuntimeException; prints its message. */
    static boolean throwsOn(Runnable r) {
        try {
            r.run();
            return false;
        } catch (RuntimeException e) {
            System.out.println("     (expected error: " + e.getMessage() + ")");
            return true;
        }
    }

    /** Message of the RuntimeException r throws, or null if it doesn't throw. */
    static String errorOf(Runnable r) {
        try {
            r.run();
            return null;
        } catch (RuntimeException e) {
            System.out.println("     (expected error: " + e.getMessage() + ")");
            return e.getMessage();
        }
    }

    static Buffer buf(int... bytes) {
        byte[] data = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) data[i] = (byte) bytes[i];
        return new Buffer(data);
    }

    /** Print a summary and exit non-zero if any check failed. */
    static void finish(String suite) {
        System.out.println("==================");
        System.out.println(failures == 0 ? "ALL " + suite + " TESTS PASSED" : failures + " " + suite + " TEST(S) FAILED");
        if (failures != 0) System.exit(1);
    }
}

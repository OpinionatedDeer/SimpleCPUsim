package sim;

/** Minimal assertion helper for the main-method test classes. */
final class Check {

    private static int failures = 0;
    private static int knownBugs = 0;

    private Check() {}

    static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + name);
        if (!cond) failures++;
    }

    /**
     * A check for a confirmed, unfixed bug: cond is the correct behaviour.
     * Prints XFAIL while the bug is present (not a failure). Once it is fixed
     * this prints XPASS and fails, so the line gets turned into a check().
     */
    static void knownBug(String name, boolean cond) {
        if (cond) {
            System.out.println("XPASS " + name + "  <- bug fixed? change knownBug to check");
            failures++;
        } else {
            System.out.println("XFAIL " + name);
            knownBugs++;
        }
    }

    /** Whatever r throws, including java.lang.Error, or null if it doesn't throw. */
    static Throwable thrown(Runnable r) {
        try {
            r.run();
            return null;
        } catch (Throwable t) {
            System.out.println("     (thrown: " + t + ")");
            return t;
        }
    }

    /** What s returns, or null if it throws anything (printed, as in thrown). */
    static <T> T orNull(java.util.function.Supplier<T> s) {
        try {
            return s.get();
        } catch (Throwable t) {
            System.out.println("     (thrown: " + t + ")");
            return null;
        }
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
        if (knownBugs > 0) System.out.println(knownBugs + " known bug(s) still present (XFAIL)");
        System.out.println(failures == 0 ? "ALL " + suite + " TESTS PASSED" : failures + " " + suite + " TEST(S) FAILED");
        if (failures != 0) System.exit(1);
    }
}

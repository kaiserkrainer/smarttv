package android.os;

/** Desktop stand-in for Android's SystemClock. */
public final class SystemClock {
    private SystemClock() { }
    /** Milliseconds on a clock that never jumps (good for timing things). */
    public static long elapsedRealtime() { return System.nanoTime() / 1_000_000L; }
    public static long uptimeMillis() { return elapsedRealtime(); }
}

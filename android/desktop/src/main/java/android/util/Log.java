package android.util;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/** Desktop stand-in for Android's Log: writes to the console (stderr). */
public final class Log {
    private static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss");
    private Log() { }

    private static int print(String level, String tag, String msg, Throwable tr) {
        System.err.println(LocalTime.now().format(HMS) + " " + level + "/" + tag + ": " + msg);
        if (tr != null) tr.printStackTrace();
        return 0;
    }
    public static int v(String tag, String msg) { return print("V", tag, msg, null); }
    public static int d(String tag, String msg) { return print("D", tag, msg, null); }
    public static int i(String tag, String msg) { return print("I", tag, msg, null); }
    public static int w(String tag, String msg) { return print("W", tag, msg, null); }
    public static int e(String tag, String msg) { return print("E", tag, msg, null); }
    public static int d(String tag, String msg, Throwable tr) { return print("D", tag, msg, tr); }
    public static int i(String tag, String msg, Throwable tr) { return print("I", tag, msg, tr); }
    public static int w(String tag, String msg, Throwable tr) { return print("W", tag, msg, tr); }
    public static int e(String tag, String msg, Throwable tr) { return print("E", tag, msg, tr); }
    public static int w(String tag, Throwable tr) { return print("W", tag, "", tr); }
}

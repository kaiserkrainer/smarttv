package android.database.sqlite;

/** Desktop stand-in: a database error. */
public class SQLiteException extends RuntimeException {
    public SQLiteException(String message) { super(message); }
    public SQLiteException(String message, Throwable cause) { super(message, cause); }
}

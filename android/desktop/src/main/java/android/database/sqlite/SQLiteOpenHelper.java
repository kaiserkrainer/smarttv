package android.database.sqlite;

import android.content.Context;
import java.io.File;

/** Desktop stand-in for Android's SQLiteOpenHelper: opens the database file and creates or upgrades its tables. */
public abstract class SQLiteOpenHelper {
    private final File file;
    private final int version;
    private volatile SQLiteDatabase db;

    public SQLiteOpenHelper(Context ctx, String name, SQLiteDatabase.CursorFactory factory, int version) {
        this.file = new File(ctx.getFilesDir(), name);
        this.version = version;
    }

    public void onConfigure(SQLiteDatabase db) { }
    public abstract void onCreate(SQLiteDatabase db);
    public abstract void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion);
    public void onOpen(SQLiteDatabase db) { }

    public SQLiteDatabase getWritableDatabase() {
        SQLiteDatabase d = db;
        if (d != null) return d;
        synchronized (this) {
            if (db == null) db = open();
            return db;
        }
    }

    public SQLiteDatabase getReadableDatabase() { return getWritableDatabase(); }

    private SQLiteDatabase open() {
        SQLiteDatabase d = new SQLiteDatabase(file.getPath());
        onConfigure(d);
        int v = d.getVersion();
        if (v != version) {
            d.beginTransaction();
            try {
                if (v == 0) onCreate(d);
                else if (v < version) onUpgrade(d, v, version);
                else throw new SQLiteException("the database is from a newer version of the app (" + v + " > " + version + ")");
                d.setVersion(version);
                d.setTransactionSuccessful();
            } finally { d.endTransaction(); }
        }
        onOpen(d);
        return d;
    }

    public synchronized void close() { if (db != null) { db.close(); db = null; } }
}

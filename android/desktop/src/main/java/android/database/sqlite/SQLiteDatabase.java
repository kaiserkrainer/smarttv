package android.database.sqlite;

import android.content.ContentValues;
import android.database.Cursor;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Desktop stand-in for Android's SQLiteDatabase, on SQLite through JDBC (sqlite-jdbc).
 * Like Android it is safe to use from many threads: one connection writes (one thread at a time, and a whole
 * transaction at a time), and another reads what has been saved, so reading never waits for a long guide refresh.
 */
public final class SQLiteDatabase {
    public static final int CONFLICT_NONE = 0, CONFLICT_ROLLBACK = 1, CONFLICT_ABORT = 2, CONFLICT_FAIL = 3,
        CONFLICT_IGNORE = 4, CONFLICT_REPLACE = 5;
    private static final String[] CONFLICT = {"", " OR ROLLBACK", " OR ABORT", " OR FAIL", " OR IGNORE", " OR REPLACE"};

    /** Not used on the desktop; here so the shared code compiles unchanged. */
    public interface CursorFactory {}

    private final Connection writer, reader;
    private final ReentrantLock writeLock = new ReentrantLock(true);
    private final Object readLock = new Object();
    private final ArrayDeque<Boolean> levels = new ArrayDeque<>();   // one entry per open (nested) transaction: marked successful?
    private boolean failed;

    SQLiteDatabase(String path) {
        try {
            writer = open(path);
            reader = open(path);
        } catch (SQLException e) { throw new SQLiteException("can't open " + path, e); }
    }

    private static Connection open(String path) throws SQLException {
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + path);
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA busy_timeout = 120000");
            s.execute("PRAGMA foreign_keys = OFF");
        }
        return c;
    }

    // ---------- reading ----------

    public Cursor rawQuery(String sql, String[] args) {
        // inside its own transaction a thread must read through the writer, to see what it has just written
        if (writeLock.isHeldByCurrentThread()) return query(writer, sql, args);
        synchronized (readLock) { return query(reader, sql, args); }
    }

    private static Cursor query(Connection c, String sql, Object[] args) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            if (!ps.execute()) return new Cursor(new String[0], new ArrayList<>());
            try (ResultSet rs = ps.getResultSet()) {
                ResultSetMetaData md = rs.getMetaData();
                int n = md.getColumnCount();
                String[] cols = new String[n];
                for (int i = 0; i < n; i++) cols[i] = md.getColumnLabel(i + 1);
                List<Object[]> rows = new ArrayList<>();
                while (rs.next()) {
                    Object[] row = new Object[n];
                    for (int i = 0; i < n; i++) row[i] = rs.getObject(i + 1);
                    rows.add(row);
                }
                return new Cursor(cols, rows);
            }
        } catch (SQLException e) { throw new SQLiteException(e.getMessage() + " in: " + sql, e); }
    }

    private static void bind(PreparedStatement ps, Object[] args) throws SQLException {
        if (args == null) return;
        for (int i = 0; i < args.length; i++) {
            Object v = args[i];
            if (v instanceof Boolean) v = ((Boolean) v) ? 1 : 0;
            if (v instanceof Float) v = ((Float) v).doubleValue();
            if (v == null) ps.setNull(i + 1, java.sql.Types.NULL); else ps.setObject(i + 1, v);
        }
    }

    // ---------- writing ----------

    private long write(String sql, Object[] args, boolean wantRowId) {
        writeLock.lock();
        try (PreparedStatement ps = writer.prepareStatement(sql)) {
            bind(ps, args);
            int changed = ps.executeUpdate();
            if (!wantRowId) return changed;
            if (changed == 0) return -1;
            try (Statement s = writer.createStatement(); ResultSet rs = s.executeQuery("SELECT last_insert_rowid()")) {
                return rs.next() ? rs.getLong(1) : -1;
            }
        } catch (SQLException e) {
            throw new SQLiteException(e.getMessage() + " in: " + sql, e);
        } finally { writeLock.unlock(); }
    }

    public void execSQL(String sql) { execSQL(sql, null); }

    public void execSQL(String sql, Object[] args) {
        writeLock.lock();
        try {
            if (args == null || args.length == 0) {
                try (Statement s = writer.createStatement()) { s.execute(sql); }
            } else write(sql, args, false);
        } catch (SQLException e) {
            throw new SQLiteException(e.getMessage() + " in: " + sql, e);
        } finally { writeLock.unlock(); }
    }

    public long insert(String table, String nullColumnHack, ContentValues values) {
        try { return insertWithOnConflict(table, nullColumnHack, values, CONFLICT_NONE); }
        catch (SQLiteException e) { android.util.Log.e("SQLiteDatabase", "insert into " + table + " failed", e); return -1; }
    }

    public long insertOrThrow(String table, String nullColumnHack, ContentValues values) {
        return insertWithOnConflict(table, nullColumnHack, values, CONFLICT_NONE);
    }

    public long replace(String table, String nullColumnHack, ContentValues values) {
        try { return insertWithOnConflict(table, nullColumnHack, values, CONFLICT_REPLACE); }
        catch (SQLiteException e) { android.util.Log.e("SQLiteDatabase", "replace into " + table + " failed", e); return -1; }
    }

    public long insertWithOnConflict(String table, String nullColumnHack, ContentValues values, int conflict) {
        StringBuilder sql = new StringBuilder("INSERT").append(CONFLICT[conflict]).append(" INTO ").append(table);
        List<Object> args = new ArrayList<>();
        if (values == null || values.size() == 0) {
            if (nullColumnHack != null) sql.append(" (").append(nullColumnHack).append(") VALUES (NULL)");
            else sql.append(" DEFAULT VALUES");
        } else {
            StringBuilder cols = new StringBuilder(), marks = new StringBuilder();
            for (Map.Entry<String, Object> e : values.valueSet()) {
                if (cols.length() > 0) { cols.append(", "); marks.append(", "); }
                cols.append(e.getKey()); marks.append('?'); args.add(e.getValue());
            }
            sql.append(" (").append(cols).append(") VALUES (").append(marks).append(')');
        }
        return write(sql.toString(), args.toArray(), true);
    }

    public int update(String table, ContentValues values, String where, String[] whereArgs) {
        return updateWithOnConflict(table, values, where, whereArgs, CONFLICT_NONE);
    }

    public int updateWithOnConflict(String table, ContentValues values, String where, String[] whereArgs, int conflict) {
        StringBuilder sql = new StringBuilder("UPDATE").append(CONFLICT[conflict]).append(' ').append(table).append(" SET ");
        List<Object> args = new ArrayList<>();
        boolean first = true;
        for (Map.Entry<String, Object> e : values.valueSet()) {
            if (!first) sql.append(", ");
            sql.append(e.getKey()).append("=?"); args.add(e.getValue()); first = false;
        }
        if (where != null && !where.isEmpty()) sql.append(" WHERE ").append(where);
        if (whereArgs != null) for (String a : whereArgs) args.add(a);
        return (int) write(sql.toString(), args.toArray(), false);
    }

    public int delete(String table, String where, String[] whereArgs) {
        String sql = "DELETE FROM " + table + (where != null && !where.isEmpty() ? " WHERE " + where : "");
        return (int) write(sql, whereArgs, false);
    }

    // ---------- transactions (nested, as on Android: any level not marked successful undoes the whole thing) ----------

    public void beginTransaction() {
        writeLock.lock();
        if (levels.isEmpty()) {
            failed = false;
            try (Statement s = writer.createStatement()) { s.execute("BEGIN IMMEDIATE"); }
            catch (SQLException e) { writeLock.unlock(); throw new SQLiteException("can't begin a transaction", e); }
        }
        levels.push(Boolean.FALSE);
    }

    public void beginTransactionNonExclusive() { beginTransaction(); }

    public void setTransactionSuccessful() {
        if (!writeLock.isHeldByCurrentThread() || levels.isEmpty()) throw new IllegalStateException("no transaction is open");
        levels.pop(); levels.push(Boolean.TRUE);
    }

    public boolean inTransaction() { return writeLock.isHeldByCurrentThread() && !levels.isEmpty(); }

    public void endTransaction() {
        if (!writeLock.isHeldByCurrentThread() || levels.isEmpty()) throw new IllegalStateException("no transaction is open");
        try {
            if (!levels.pop()) failed = true;
            if (levels.isEmpty()) {
                try (Statement s = writer.createStatement()) { s.execute(failed ? "ROLLBACK" : "COMMIT"); }
                catch (SQLException e) { throw new SQLiteException("can't finish a transaction", e); }
            }
        } finally { writeLock.unlock(); }
    }

    // ---------- settings ----------

    public boolean enableWriteAheadLogging() {
        writeLock.lock();
        try (Statement s = writer.createStatement()) {
            s.execute("PRAGMA journal_mode = WAL");
            s.execute("PRAGMA synchronous = NORMAL");
            return true;
        } catch (SQLException e) { return false; }
        finally { writeLock.unlock(); }
    }

    public int getVersion() {
        try (Cursor c = rawQuery("PRAGMA user_version", null)) { return c.moveToFirst() ? c.getInt(0) : 0; }
    }

    public void setVersion(int v) { execSQL("PRAGMA user_version = " + v); }

    public boolean isOpen() { return true; }

    public void close() {
        try { writer.close(); reader.close(); } catch (SQLException ignored) { }
    }
}

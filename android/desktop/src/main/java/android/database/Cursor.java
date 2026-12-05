package android.database;

import java.io.Closeable;
import java.util.List;

/** Desktop stand-in for Android's Cursor: the rows of a query, already read into memory. */
public final class Cursor implements Closeable {
    private final String[] columns;
    private final List<Object[]> rows;
    private int pos = -1;
    private boolean closed;

    public Cursor(String[] columns, List<Object[]> rows) { this.columns = columns; this.rows = rows; }

    public int getCount() { return rows.size(); }
    public int getPosition() { return pos; }
    public boolean moveToPosition(int p) {
        if (p < -1) p = -1;
        if (p > rows.size()) p = rows.size();
        pos = p;
        return p >= 0 && p < rows.size();
    }
    public boolean moveToFirst() { return moveToPosition(0); }
    public boolean moveToLast() { return moveToPosition(rows.size() - 1); }
    public boolean moveToNext() { return moveToPosition(pos + 1); }
    public boolean moveToPrevious() { return moveToPosition(pos - 1); }
    public boolean isAfterLast() { return rows.isEmpty() || pos >= rows.size(); }
    public boolean isBeforeFirst() { return rows.isEmpty() || pos < 0; }

    public int getColumnCount() { return columns.length; }
    public String[] getColumnNames() { return columns.clone(); }
    public String getColumnName(int i) { return columns[i]; }
    public int getColumnIndex(String name) {
        for (int i = 0; i < columns.length; i++) if (columns[i].equalsIgnoreCase(name)) return i;
        return -1;
    }
    public int getColumnIndexOrThrow(String name) {
        int i = getColumnIndex(name);
        if (i < 0) throw new IllegalArgumentException("column '" + name + "' does not exist");
        return i;
    }

    private Object value(int i) {
        if (pos < 0 || pos >= rows.size()) throw new IllegalStateException("cursor is not on a row");
        return rows.get(pos)[i];
    }
    public boolean isNull(int i) { return value(i) == null; }
    public String getString(int i) {
        Object v = value(i);
        if (v == null) return null;
        if (v instanceof byte[]) return new String((byte[]) v, java.nio.charset.StandardCharsets.UTF_8);
        return v.toString();
    }
    public long getLong(int i) {
        Object v = value(i);
        if (v == null) return 0;
        if (v instanceof Number) return ((Number) v).longValue();
        String s = v.toString().trim();
        try { return Long.parseLong(s); } catch (NumberFormatException e) {
            try { return (long) Double.parseDouble(s); } catch (NumberFormatException e2) { return 0; }
        }
    }
    public int getInt(int i) { return (int) getLong(i); }
    public short getShort(int i) { return (short) getLong(i); }
    public double getDouble(int i) {
        Object v = value(i);
        if (v == null) return 0;
        if (v instanceof Number) return ((Number) v).doubleValue();
        try { return Double.parseDouble(v.toString().trim()); } catch (NumberFormatException e) { return 0; }
    }
    public float getFloat(int i) { return (float) getDouble(i); }
    public byte[] getBlob(int i) {
        Object v = value(i);
        if (v == null) return null;
        if (v instanceof byte[]) return (byte[]) v;
        return v.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override public void close() { closed = true; }
    public boolean isClosed() { return closed; }
}

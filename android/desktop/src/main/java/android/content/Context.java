package android.content;

import android.content.res.AssetManager;
import java.io.File;

/** Desktop stand-in for Android's Context: just the app's files folder and its built-in files. */
public class Context {
    private final File filesDir;
    private final AssetManager assets = new AssetManager();

    public Context(File filesDir) { this.filesDir = filesDir; filesDir.mkdirs(); }

    public File getFilesDir() { return filesDir; }
    public AssetManager getAssets() { return assets; }
    public Context getApplicationContext() { return this; }
}

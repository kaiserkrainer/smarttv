package android.content.res;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

/** Desktop stand-in: files built into the app, read from the "assets" folder on the classpath. */
public class AssetManager {
    public InputStream open(String name) throws IOException {
        InputStream in = AssetManager.class.getResourceAsStream("/assets/" + name);
        if (in == null) throw new FileNotFoundException(name);
        return in;
    }
}

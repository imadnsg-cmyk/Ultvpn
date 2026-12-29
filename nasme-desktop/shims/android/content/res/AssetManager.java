package android.content.res;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Cross-platform AssetManager shim for NASME Desktop (Windows & Linux Mint).
 * Loads assets from an optional folder on disk, falling back to embedded JAR resources under /assets/.
 */
public class AssetManager {
    private final File assetsDir;

    public AssetManager(File assetsDir) {
        this.assetsDir = assetsDir;
    }

    public InputStream open(String fileName) throws IOException {
        if (assetsDir != null) {
            File file = new File(assetsDir, fileName);
            if (file.isFile()) {
                return new FileInputStream(file);
            }
        }
        String clean = fileName.startsWith("/") ? fileName : "/assets/" + fileName;
        InputStream in = AssetManager.class.getResourceAsStream(clean);
        if (in != null) {
            return in;
        }
        throw new IOException("Asset not found (disk or JAR): " + fileName);
    }
}

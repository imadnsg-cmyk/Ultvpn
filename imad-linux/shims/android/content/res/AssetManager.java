package android.content.res;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Minimal Linux AssetManager shim so imadlibrary-release.aar runs unmodified on desktop Linux. */
public class AssetManager {
    private final File assetsDir;

    public AssetManager(File assetsDir) {
        this.assetsDir = assetsDir;
    }

    public InputStream open(String fileName) throws IOException {
        File file = new File(assetsDir, fileName);
        if (!file.isFile()) {
            throw new IOException("Asset not found: " + file.getAbsolutePath());
        }
        return new FileInputStream(file);
    }
}

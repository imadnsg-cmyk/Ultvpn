package android.content;

import android.content.res.AssetManager;
import java.io.File;

/** Minimal Linux Context shim providing assets directory access to Imadlibrary. */
public class Context {
    private final AssetManager assetManager;

    public Context(File assetsDir) {
        this.assetManager = new AssetManager(assetsDir);
    }

    public AssetManager getAssets() {
        return assetManager;
    }
}

package android.content;

import android.content.res.AssetManager;
import java.io.File;

/** Minimal desktop Context shim for running Imadlibrary unmodified on Windows and Linux Mint. */
public class Context {
    private final AssetManager assetManager;

    public Context() {
        this(null);
    }

    public Context(File assetsDir) {
        this.assetManager = new AssetManager(assetsDir);
    }

    public AssetManager getAssets() {
        return assetManager;
    }
}

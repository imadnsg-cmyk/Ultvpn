package android.util;

/** Minimal Linux Base64 shim backed by java.util.Base64. */
public final class Base64 {
    public static final int DEFAULT = 0;

    private Base64() {}

    public static byte[] decode(String str, int flags) {
        return java.util.Base64.getMimeDecoder().decode(str);
    }
}

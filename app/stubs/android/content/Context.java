package android.content;

public class Context {
    public static final String CAMERA_SERVICE = "camera";

    public Object getSystemService(String name) {
        throw new UnsupportedOperationException("compile-only stub");
    }

    public int checkSelfPermission(String permission) {
        throw new UnsupportedOperationException("compile-only stub");
    }
}

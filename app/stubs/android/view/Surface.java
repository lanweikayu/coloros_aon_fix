package android.view;

public class Surface implements AutoCloseable {
    public void release() {}

    public void close() {
        release();
    }
}

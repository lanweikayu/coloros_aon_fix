package android.os;

public class HandlerThread extends Thread {
    public HandlerThread(String name) {
        super(name);
    }

    public Looper getLooper() {
        throw new UnsupportedOperationException("compile-only stub");
    }

    public boolean quitSafely() {
        return true;
    }
}

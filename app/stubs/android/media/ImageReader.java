package android.media;

import android.os.Handler;
import android.view.Surface;

public class ImageReader implements AutoCloseable {
    public static ImageReader newInstance(int width, int height, int format, int maxImages) {
        throw new UnsupportedOperationException("compile-only stub");
    }

    public void setOnImageAvailableListener(OnImageAvailableListener listener, Handler handler) {}

    public Image acquireLatestImage() {
        throw new UnsupportedOperationException("compile-only stub");
    }

    public Surface getSurface() {
        throw new UnsupportedOperationException("compile-only stub");
    }

    public void close() {}

    public interface OnImageAvailableListener {
        void onImageAvailable(ImageReader reader);
    }
}

package android.hardware.camera2;

import android.view.Surface;

public final class CaptureRequest extends CameraMetadata<CaptureRequest.Key<?>> {
    public static final Key<Integer> CONTROL_MODE = new Key<Integer>();
    public static final Key<Integer> STATISTICS_FACE_DETECT_MODE = new Key<Integer>();

    public static final class Key<T> {
        private Key() {}
    }

    public static final class Builder {
        public void addTarget(Surface outputTarget) {}

        public <T> void set(Key<T> key, T value) {}

        public CaptureRequest build() {
            throw new UnsupportedOperationException("compile-only stub");
        }
    }
}

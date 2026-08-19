package android.hardware.camera2;

import android.hardware.camera2.params.Face;

public class CaptureResult extends CameraMetadata<CaptureResult.Key<?>> {
    public static final Key<Face[]> STATISTICS_FACES = new Key<Face[]>();

    public <T> T get(Key<T> key) {
        throw new UnsupportedOperationException("compile-only stub");
    }

    public static final class Key<T> {
        private Key() {}
    }
}

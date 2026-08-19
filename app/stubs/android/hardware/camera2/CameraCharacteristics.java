package android.hardware.camera2;

import android.hardware.camera2.params.StreamConfigurationMap;

public final class CameraCharacteristics extends CameraMetadata<CameraCharacteristics.Key<?>> {
    public static final int LENS_FACING_FRONT = 0;
    public static final Key<Integer> LENS_FACING = new Key<Integer>();
    public static final Key<int[]> STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES = new Key<int[]>();
    public static final Key<StreamConfigurationMap> SCALER_STREAM_CONFIGURATION_MAP =
            new Key<StreamConfigurationMap>();

    public <T> T get(Key<T> key) {
        throw new UnsupportedOperationException("compile-only stub");
    }

    public static final class Key<T> {
        private Key() {}
    }
}

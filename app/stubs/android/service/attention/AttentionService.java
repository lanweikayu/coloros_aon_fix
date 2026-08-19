package android.service.attention;

import android.app.Service;

/** Compile-only declaration. The APK uses the framework implementation at runtime. */
public abstract class AttentionService extends Service {
    public static final int ATTENTION_SUCCESS_ABSENT = 0;
    public static final int ATTENTION_SUCCESS_PRESENT = 1;
    public static final int ATTENTION_FAILURE_UNKNOWN = 2;
    public static final int ATTENTION_FAILURE_CANCELLED = 3;
    public static final int ATTENTION_FAILURE_PREEMPTED = 4;
    public static final int ATTENTION_FAILURE_TIMED_OUT = 5;
    public static final int ATTENTION_FAILURE_CAMERA_PERMISSION_ABSENT = 6;

    public abstract void onCheckAttention(AttentionCallback callback);

    public abstract void onCancelAttentionCheck(AttentionCallback callback);

    public static final class AttentionCallback {
        private AttentionCallback() {}

        public void onSuccess(int result, long timestamp) {
            throw new UnsupportedOperationException("compile-only stub");
        }

        public void onFailure(int error) {
            throw new UnsupportedOperationException("compile-only stub");
        }
    }
}

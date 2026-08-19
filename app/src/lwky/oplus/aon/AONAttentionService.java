package lwky.oplus.aon;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.Face;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.service.attention.AttentionService;
import android.util.Log;
import android.util.Size;
import android.view.Surface;

import java.util.Collections;

public final class AONAttentionService extends AttentionService {
    private static final String TAG = "OplusAON";
    private static final int TARGET_WIDTH = 640;
    private static final int TARGET_HEIGHT = 480;
    private static final int NO_FACE_FRAMES = 20;
    private static final long MIN_ABSENT_TIME_MS = 1800;
    private static final long HARD_TIMEOUT_MS = 3000;
    private static final long PRESENT_GRACE_MS = 20000;
    private static final long FORCE_PRESENT_DELAY_MS = 2100;
    private static boolean FORCE_PRESENT_FOR_TEST = false;

    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraManager cameraManager;
    private Request currentRequest;
    private long lastFaceDetectedAt;

    @Override
    public void onCreate() {
        super.onCreate();
        cameraManager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        cameraThread = new HandlerThread("OplusAONCamera");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
        Log.i(TAG, "service created");
    }

    @Override
    public void onCheckAttention(final AttentionCallback callback) {
        if (callback == null) {
            return;
        }
        cameraHandler.post(new Runnable() {
            @Override
            public void run() {
                startCheck(callback);
            }
        });
    }

    @Override
    public void onCancelAttentionCheck(AttentionCallback ignoredCallback) {
        cameraHandler.post(new Runnable() {
            @Override
            public void run() {
                if (currentRequest != null) {
                    finishFailure(currentRequest, ATTENTION_FAILURE_CANCELLED);
                }
            }
        });
    }

    @Override
    public void onDestroy() {
        final Handler handler = cameraHandler;
        final HandlerThread thread = cameraThread;
        if (handler != null && thread != null) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (currentRequest != null) {
                        closeRequest(currentRequest);
                        currentRequest = null;
                    }
                    thread.quitSafely();
                }
            });
        }
        super.onDestroy();
    }

    private void startCheck(AttentionCallback callback) {
        if (currentRequest != null) {
            finishFailure(currentRequest, ATTENTION_FAILURE_PREEMPTED);
        }

        if (FORCE_PRESENT_FOR_TEST) {
            Log.w(TAG, "force-present test variant scheduled PRESENT without opening camera");
            cameraHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    Log.w(TAG, "attention result=1 simulated=true delayedMs="
                            + FORCE_PRESENT_DELAY_MS);
                    try {
                        callback.onSuccess(
                                ATTENTION_SUCCESS_PRESENT,
                                SystemClock.uptimeMillis());
                    } catch (RuntimeException e) {
                        Log.w(TAG, "force-present callback failed", e);
                    }
                }
            }, FORCE_PRESENT_DELAY_MS);
            return;
        }

        if (checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "CAMERA permission is not granted");
            safeFailure(callback, ATTENTION_FAILURE_CAMERA_PERMISSION_ABSENT);
            return;
        }

        final Request request = new Request(callback);
        currentRequest = request;
        request.timeout = new Runnable() {
            @Override
            public void run() {
                if (!isCurrent(request)) {
                    return;
                }
                if (request.completedFrames > 0) {
                    Log.i(TAG, "deadline reached without a face; applying no-face policy");
                    finishNoFace(request);
                } else {
                    Log.w(TAG, "deadline reached before any capture result");
                    finishFailure(request, ATTENTION_FAILURE_TIMED_OUT);
                }
            }
        };
        cameraHandler.postDelayed(request.timeout, HARD_TIMEOUT_MS);

        try {
            CameraSelection selection = selectFrontCamera();
            if (selection == null) {
                Log.e(TAG, "no front camera with face detection was found");
                finishFailure(request, ATTENTION_FAILURE_UNKNOWN);
                return;
            }
            request.cameraId = selection.cameraId;
            request.faceMode = selection.faceMode;
            request.size = selection.size;
            request.reader = ImageReader.newInstance(
                    selection.size.getWidth(),
                    selection.size.getHeight(),
                    ImageFormat.YUV_420_888,
                    2);
            request.reader.setOnImageAvailableListener(
                    new ImageReader.OnImageAvailableListener() {
                        @Override
                        public void onImageAvailable(ImageReader reader) {
                            Image image = null;
                            try {
                                image = reader.acquireLatestImage();
                            } catch (IllegalStateException e) {
                                Log.w(TAG, "failed to drain preview image", e);
                            } finally {
                                if (image != null) {
                                    image.close();
                                }
                            }
                        }
                    },
                    cameraHandler);
            Log.i(TAG, "opening front camera " + selection.cameraId
                    + " at " + selection.size
                    + " faceMode=" + selection.faceMode);
            cameraManager.openCamera(
                    selection.cameraId,
                    new DeviceCallback(request),
                    cameraHandler);
        } catch (SecurityException e) {
            Log.e(TAG, "camera permission rejected", e);
            finishFailure(request, ATTENTION_FAILURE_CAMERA_PERMISSION_ABSENT);
        } catch (CameraAccessException | IllegalArgumentException e) {
            Log.e(TAG, "unable to open the front camera", e);
            finishFailure(request, ATTENTION_FAILURE_UNKNOWN);
        }
    }

    private CameraSelection selectFrontCamera() throws CameraAccessException {
        CameraSelection fallback = null;
        for (String cameraId : cameraManager.getCameraIdList()) {
            CameraCharacteristics characteristics =
                    cameraManager.getCameraCharacteristics(cameraId);
            Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
            if (facing == null || facing != CameraCharacteristics.LENS_FACING_FRONT) {
                continue;
            }

            int faceMode = chooseFaceMode(
                    characteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES));
            if (faceMode == CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF) {
                continue;
            }

            StreamConfigurationMap map =
                    characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size size = map == null ? null : choosePreviewSize(
                    map.getOutputSizes(ImageFormat.YUV_420_888));
            if (size == null) {
                continue;
            }

            CameraSelection candidate = new CameraSelection(cameraId, faceMode, size);
            if (size.getWidth() == TARGET_WIDTH && size.getHeight() == TARGET_HEIGHT) {
                return candidate;
            }
            if (fallback == null) {
                fallback = candidate;
            }
        }
        return fallback;
    }

    private static int chooseFaceMode(int[] modes) {
        if (modes == null) {
            return CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF;
        }
        boolean fullAvailable = false;
        for (int mode : modes) {
            if (mode == CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE) {
                return mode;
            }
            if (mode == CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL) {
                fullAvailable = true;
            }
        }
        return fullAvailable
                ? CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL
                : CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF;
    }

    private static Size choosePreviewSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) {
            return null;
        }
        Size best = sizes[0];
        long targetArea = (long) TARGET_WIDTH * TARGET_HEIGHT;
        long bestDistance = Math.abs(area(best) - targetArea);
        for (Size size : sizes) {
            if (size.getWidth() == TARGET_WIDTH && size.getHeight() == TARGET_HEIGHT) {
                return size;
            }
            long distance = Math.abs(area(size) - targetArea);
            if (distance < bestDistance) {
                best = size;
                bestDistance = distance;
            }
        }
        return best;
    }

    private static long area(Size size) {
        return (long) size.getWidth() * size.getHeight();
    }

    private void createSession(final Request request) {
        if (!isCurrent(request) || request.device == null || request.reader == null) {
            return;
        }
        final Surface surface = request.reader.getSurface();
        try {
            request.device.createCaptureSession(
                    Collections.singletonList(surface),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (!isCurrent(request)) {
                                session.close();
                                return;
                            }
                            request.session = session;
                            try {
                                CaptureRequest.Builder builder = request.device.createCaptureRequest(
                                        CameraDevice.TEMPLATE_PREVIEW);
                                builder.addTarget(surface);
                                builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                                builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, request.faceMode);
                                session.setRepeatingRequest(
                                        builder.build(),
                                        new ResultCallback(request),
                                        cameraHandler);
                            } catch (CameraAccessException | IllegalStateException e) {
                                Log.e(TAG, "failed to start attention capture", e);
                                finishFailure(request, ATTENTION_FAILURE_UNKNOWN);
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            Log.e(TAG, "front camera session configuration failed");
                            if (isCurrent(request)) {
                                request.session = session;
                                finishFailure(request, ATTENTION_FAILURE_UNKNOWN);
                            } else {
                                session.close();
                            }
                        }
                    },
                    cameraHandler);
        } catch (CameraAccessException | IllegalStateException e) {
            Log.e(TAG, "unable to create front camera session", e);
            finishFailure(request, ATTENTION_FAILURE_UNKNOWN);
        }
    }

    private boolean isCurrent(Request request) {
        return currentRequest == request && !request.finished;
    }

    private void finishNoFace(Request request) {
        long sinceLastFace = SystemClock.uptimeMillis() - lastFaceDetectedAt;
        if (lastFaceDetectedAt > 0 && sinceLastFace <= PRESENT_GRACE_MS) {
            Log.i(TAG, "using recent-face grace after transient miss; sinceLastFaceMs="
                    + sinceLastFace);
            finishSuccess(request, ATTENTION_SUCCESS_PRESENT);
        } else {
            finishSuccess(request, ATTENTION_SUCCESS_ABSENT);
        }
    }

    private void finishSuccess(Request request, int result) {
        if (!isCurrent(request)) {
            return;
        }
        request.finished = true;
        currentRequest = null;
        cameraHandler.removeCallbacks(request.timeout);
        closeRequest(request);
        Log.i(TAG, "attention result=" + result + " frames=" + request.completedFrames
                + " elapsedMs=" + (SystemClock.uptimeMillis() - request.startedAt));
        try {
            request.callback.onSuccess(result, SystemClock.uptimeMillis());
        } catch (RuntimeException e) {
            Log.w(TAG, "attention success callback failed", e);
        }
    }

    private void finishFailure(Request request, int failure) {
        if (!isCurrent(request)) {
            return;
        }
        request.finished = true;
        currentRequest = null;
        cameraHandler.removeCallbacks(request.timeout);
        closeRequest(request);
        Log.w(TAG, "attention failure=" + failure + " frames=" + request.completedFrames
                + " elapsedMs=" + (SystemClock.uptimeMillis() - request.startedAt));
        safeFailure(request.callback, failure);
    }

    private static void safeFailure(AttentionCallback callback, int failure) {
        try {
            callback.onFailure(failure);
        } catch (RuntimeException e) {
            Log.w(TAG, "attention failure callback failed", e);
        }
    }

    private static void closeRequest(Request request) {
        if (request.session != null) {
            try {
                request.session.stopRepeating();
            } catch (CameraAccessException | IllegalStateException ignored) {
                // The camera may already be disconnected.
            }
            try {
                request.session.abortCaptures();
            } catch (CameraAccessException | IllegalStateException ignored) {
                // The camera may already be disconnected.
            }
            request.session.close();
            request.session = null;
        }
        if (request.device != null) {
            request.device.close();
            request.device = null;
        }
        if (request.reader != null) {
            request.reader.close();
            request.reader = null;
        }
    }

    private final class DeviceCallback extends CameraDevice.StateCallback {
        private final Request request;

        DeviceCallback(Request request) {
            this.request = request;
        }

        @Override
        public void onOpened(CameraDevice camera) {
            if (!isCurrent(request)) {
                camera.close();
                return;
            }
            request.device = camera;
            createSession(request);
        }

        @Override
        public void onDisconnected(CameraDevice camera) {
            camera.close();
            if (isCurrent(request)) {
                request.device = null;
                finishFailure(request, ATTENTION_FAILURE_UNKNOWN);
            }
        }

        @Override
        public void onError(CameraDevice camera, int error) {
            camera.close();
            if (!isCurrent(request)) {
                return;
            }
            request.device = null;
            int failure = (error == CameraDevice.StateCallback.ERROR_CAMERA_IN_USE
                    || error == CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE)
                    ? ATTENTION_FAILURE_PREEMPTED
                    : ATTENTION_FAILURE_UNKNOWN;
            Log.e(TAG, "front camera error=" + error);
            finishFailure(request, failure);
        }
    }

    private final class ResultCallback extends CameraCaptureSession.CaptureCallback {
        private final Request request;

        ResultCallback(Request request) {
            this.request = request;
        }

        @Override
        public void onCaptureCompleted(
                CameraCaptureSession session,
                CaptureRequest captureRequest,
                TotalCaptureResult result) {
            if (!isCurrent(request)) {
                return;
            }
            request.completedFrames++;
            Face[] faces = result.get(CaptureResult.STATISTICS_FACES);
            if (faces != null && faces.length > 0) {
                lastFaceDetectedAt = SystemClock.uptimeMillis();
                finishSuccess(request, ATTENTION_SUCCESS_PRESENT);
                return;
            }
            request.noFaceFrames++;
            long elapsed = SystemClock.uptimeMillis() - request.startedAt;
            if (request.noFaceFrames >= NO_FACE_FRAMES && elapsed >= MIN_ABSENT_TIME_MS) {
                finishNoFace(request);
            }
        }
    }

    private static final class CameraSelection {
        final String cameraId;
        final int faceMode;
        final Size size;

        CameraSelection(String cameraId, int faceMode, Size size) {
            this.cameraId = cameraId;
            this.faceMode = faceMode;
            this.size = size;
        }
    }

    private static final class Request {
        final AttentionCallback callback;
        final long startedAt = SystemClock.uptimeMillis();
        String cameraId;
        int faceMode;
        Size size;
        int completedFrames;
        int noFaceFrames;
        boolean finished;
        Runnable timeout;
        ImageReader reader;
        CameraDevice device;
        CameraCaptureSession session;

        Request(AttentionCallback callback) {
            this.callback = callback;
        }
    }
}

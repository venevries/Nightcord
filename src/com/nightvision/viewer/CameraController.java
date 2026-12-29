package com.nightvision.viewer;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Handler;
import android.os.Looper;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import java.util.Collections;

/** Back camera preview. All calls and callbacks happen on the main thread. */
final class CameraController {

    interface Listener {
        void onReady(int width, int height, boolean swapAxes);
        void onError(String message);
    }

    private final CameraManager manager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Listener listener;

    private CameraDevice device;
    private CameraCaptureSession session;
    private CaptureRequest.Builder request;
    private Surface surface;
    private boolean opening;
    private int generation;

    // Capabilities, valid after open().
    Range<Integer> evRange;
    float evStep = 0;
    Range<Integer> isoRange;
    Range<Long> shutterRange;
    private Range<Integer> fpsRange;

    // Settings.
    int evIndex = 0;
    boolean manual = false;
    int iso = 800;
    long shutterNs = 33_000_000L;

    CameraController(Context context, Listener listener) {
        this.manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        this.listener = listener;
    }

    boolean isOpen() {
        return device != null || opening;
    }

    boolean supportsManual() {
        return isoRange != null && shutterRange != null;
    }

    @SuppressWarnings("MissingPermission")
    void open(final SurfaceTexture texture) {
        if (isOpen()) return;
        try {
            String id = backCamera();
            if (id == null) {
                listener.onError("No camera found on this device.");
                return;
            }
            CameraCharacteristics info = manager.getCameraCharacteristics(id);
            readCapabilities(info);

            StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            final Size size = choose(map.getOutputSizes(SurfaceTexture.class));
            Integer orientation = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
            final boolean swap = orientation != null && (orientation % 180) != 0;

            opening = true;
            final int mine = ++generation;
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    if (mine != generation) {
                        camera.close();
                        return;
                    }
                    opening = false;
                    device = camera;
                    texture.setDefaultBufferSize(size.getWidth(), size.getHeight());
                    listener.onReady(size.getWidth(), size.getHeight(), swap);
                    startPreview(texture, mine);
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    if (mine == generation) close();
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    camera.close();
                    if (mine != generation) return;
                    close();
                    listener.onError("The camera stopped (error " + error + "). Close other camera apps and reopen.");
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException e) {
            opening = false;
            listener.onError("Could not open the camera: " + e.getMessage());
        }
    }

    private void startPreview(SurfaceTexture texture, final int mine) {
        try {
            surface = new Surface(texture);
            request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(surface);
            device.createCaptureSession(Collections.singletonList(surface),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession s) {
                            if (mine != generation) return;
                            session = s;
                            apply();
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession s) {
                            listener.onError("The camera preview could not start.");
                        }
                    }, handler);
        } catch (CameraAccessException | RuntimeException e) {
            listener.onError("The camera preview could not start: " + e.getMessage());
        }
    }

    /** Pushes the current settings to the running preview. */
    void apply() {
        if (session == null || request == null) return;
        try {
            request.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
            request.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            if (manual && supportsManual()) {
                request.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
                request.set(CaptureRequest.SENSOR_SENSITIVITY, isoRange.clamp(iso));
                long t = shutterRange.clamp(shutterNs);
                request.set(CaptureRequest.SENSOR_EXPOSURE_TIME, t);
                request.set(CaptureRequest.SENSOR_FRAME_DURATION, Math.max(t, 33_333_333L));
            } else {
                request.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON);
                if (evRange != null) {
                    request.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evRange.clamp(evIndex));
                }
                // A low minimum frame rate lets auto exposure hold the shutter open longer.
                if (fpsRange != null) {
                    request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange);
                }
            }
            session.setRepeatingRequest(request.build(), null, handler);
        } catch (CameraAccessException | RuntimeException e) {
            listener.onError("This camera rejected that setting.");
        }
    }

    void close() {
        generation++;
        opening = false;
        if (session != null) {
            try { session.close(); } catch (RuntimeException ignored) { }
            session = null;
        }
        if (device != null) {
            device.close();
            device = null;
        }
        if (surface != null) {
            surface.release();
            surface = null;
        }
        request = null;
    }

    private String backCamera() throws CameraAccessException {
        String[] ids = manager.getCameraIdList();
        for (String id : ids) {
            Integer facing = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraMetadata.LENS_FACING_BACK) return id;
        }
        return ids.length > 0 ? ids[0] : null;
    }

    private void readCapabilities(CameraCharacteristics info) {
        evRange = info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
        android.util.Rational step = info.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
        evStep = step == null ? 0 : step.floatValue();

        isoRange = null;
        shutterRange = null;
        int[] caps = info.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (caps != null) {
            for (int c : caps) {
                if (c == CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) {
                    isoRange = info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
                    shutterRange = info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
                }
            }
        }

        // Lowest minimum frame rate, but still a reasonably smooth maximum.
        fpsRange = null;
        Range<Integer>[] ranges = info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges != null) {
            for (Range<Integer> r : ranges) {
                if (r.getUpper() < 15 || r.getUpper() > 30) continue;
                if (fpsRange == null || r.getLower() < fpsRange.getLower()
                        || (r.getLower().equals(fpsRange.getLower()) && r.getUpper() > fpsRange.getUpper())) {
                    fpsRange = r;
                }
            }
        }
    }

    /** Largest size up to 1280x960: enough detail, and light on the GPU. */
    private static Size choose(Size[] sizes) {
        Size best = null;
        Size smallest = sizes[0];
        for (Size s : sizes) {
            long area = (long) s.getWidth() * s.getHeight();
            if (area < (long) smallest.getWidth() * smallest.getHeight()) smallest = s;
            if (s.getWidth() <= 1280 && s.getHeight() <= 960
                    && (best == null || area > (long) best.getWidth() * best.getHeight())) {
                best = s;
            }
        }
        return best != null ? best : smallest;
    }
}

package com.tacoma.trailcam;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.Surface;

import com.herohan.uvcapp.CameraException;
import com.herohan.uvcapp.CameraHelper;
import com.herohan.uvcapp.ICameraHelper;
import com.serenegiant.usb.Size;
import com.serenegiant.usb.UVCCamera;

import java.io.File;
import java.io.IOException;
import java.util.List;

/** Owns the camera and records loop clips, with or without the screen open. */
public class RecorderService extends Service {
    private static final String TAG = "TrailCam";
    private static final int VENDOR_ID = 0x0c45;
    private static final int PRODUCT_ID = 0x6366;
    private static final long WATCHDOG_MS = 12 * 1000;
    private static final long MIN_GROWTH_BYTES = 100 * 1024;
    private static final int TRIES_PER_SIZE = 4;
    private static final int[][] SIZES = {{1280, 720}, {640, 480}};

    class LocalBinder extends Binder {
        RecorderService service() {
            return RecorderService.this;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final IBinder binder = new LocalBinder();
    private ICameraHelper camera;
    private PowerManager.WakeLock wakeLock;
    private Surface preview;
    private Recorder recorder;
    private Stamper stamper;
    private final Position position = new Position();
    private long lastLength;
    private int sizeIndex;
    private int failures;
    private boolean cameraOpen;
    private String status = "Looking for camera";

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (recorder == null) {
                return;
            }
            long length = recorder.bytesWritten();
            if (recorder.failed() || length - lastLength < MIN_GROWTH_BYTES) {
                restartCamera("No video arriving");
                return;
            }
            failures = 0;
            lastLength = length;
            main.postDelayed(this, WATCHDOG_MS);
        }
    };

    private final ICameraHelper.StateCallback callback = new ICameraHelper.StateCallback() {
        @Override
        public void onAttach(UsbDevice device) {
            if (device.getVendorId() == VENDOR_ID && device.getProductId() == PRODUCT_ID) {
                camera.selectDevice(device);
            }
        }

        @Override
        public void onDeviceOpen(UsbDevice device, boolean isFirstOpen) {
            camera.openCamera();
        }

        @Override
        public void onCameraOpen(UsbDevice device) {
            cameraOpen = true;
            Size size = pickSize(camera.getSupportedSizeList());
            if (size != null) {
                camera.setPreviewSize(size);
            }
            camera.startPreview();
            if (preview != null) {
                camera.addSurface(preview, false);
            }
            status = "Starting";
            main.postDelayed(RecorderService.this::startRecorder, 500);
        }

        @Override
        public void onCameraClose(UsbDevice device) {
            cameraClosed();
        }

        @Override
        public void onDeviceClose(UsbDevice device) {
        }

        @Override
        public void onDetach(UsbDevice device) {
            cameraClosed();
            status = "Camera disconnected";
        }

        @Override
        public void onCancel(UsbDevice device) {
            status = "USB permission was declined. Tap Restart camera.";
        }

        @Override
        public void onError(UsbDevice device, CameraException e) {
            Log.e(TAG, "camera error " + e.getCode(), e);
            status = "Camera error " + e.getCode();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(1, notification());
        wakeLock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "trailcam:record");
        wakeLock.acquire();
        position.start(this);
        openHelper();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        closeHelper();
        position.stop(this);
        wakeLock.release();
        super.onDestroy();
    }

    String status() {
        File clip = recorder == null ? null : recorder.clip();
        if (clip != null) {
            Size s = camera.getPreviewSize();
            return "REC " + (s == null ? "" : s.width + "x" + s.height + "  ")
                    + clip.getName() + "  " + clip.length() / 1024 / 1024 + " MB"
                    + (recorder.lockRequested() ? "  (will be locked)" : "")
                    + "\n" + clip.getParent();
        }
        return status;
    }
    void setPreview(Surface surface) {
        if (camera != null && preview != null && cameraOpen) {
            camera.removeSurface(preview);
        }
        preview = surface;
        if (camera != null && preview != null && cameraOpen) {
            camera.addSurface(preview, false);
        }
    }

    /** Protects the clip being recorded from loop deletion. */
    void lockCurrentClip() {
        if (recorder != null) {
            recorder.lockCurrentClip();
        }
    }
    void restartCamera() {
        sizeIndex = 0;
        failures = 0;
        restartCamera("Restarting camera");
    }

    private void restartCamera(String why) {
        Log.w(TAG, why + "; reopening camera");
        // A dead stream is often a one-off: retry the same size before stepping down.
        if (recorder != null && ++failures >= TRIES_PER_SIZE && sizeIndex < SIZES.length - 1) {
            sizeIndex++;
            failures = 0;
        }
        closeHelper();
        status = why;
        main.postDelayed(this::openHelper, 2000);
    }

    private void openHelper() {
        if (camera != null) {
            return;
        }
        camera = new CameraHelper();
        camera.setStateCallback(callback);
    }

    private void closeHelper() {
        main.removeCallbacksAndMessages(null);
        if (camera != null) {
            stopRecorder();
            camera.release();
            camera = null;
        }
        cameraOpen = false;
    }

    private void cameraClosed() {
        main.removeCallbacks(watchdog);
        stopRecorder();
        cameraOpen = false;
    }

    private Size pickSize(List<Size> supported) {
        if (supported == null) {
            return null;
        }
        Log.i(TAG, "camera sizes: " + supported);
        for (int i = sizeIndex; i < SIZES.length; i++) {
            Size found = null;
            for (Size s : supported) {
                if (s.width != SIZES[i][0] || s.height != SIZES[i][1]) {
                    continue;
                }
                // Compressed video needs far less USB bandwidth than raw.
                if (s.type == UVCCamera.UVC_VS_FRAME_MJPEG) {
                    return s;
                }
                if (found == null) {
                    found = s;
                }
            }
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private void startRecorder() {
        if (camera == null || !cameraOpen || recorder != null) {
            return;
        }
        Size size = camera.getPreviewSize();
        try {
            int width = size == null ? 640 : size.width;
            int height = size == null ? 480 : size.height;
            recorder = new Recorder(width, height);
            stamper = new Stamper(recorder.surface(), width, height, position::stamp);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "cannot start encoder", e);
            status = "Cannot start recording";
            stopRecorder();
            main.postDelayed(this::startRecorder, 5000);
            return;
        }
        camera.addSurface(stamper.surface(), true);
        lastLength = 0;
        main.postDelayed(watchdog, WATCHDOG_MS);
    }

    private void stopRecorder() {
        if (recorder == null) {
            return;
        }
        if (stamper != null) {
            if (camera != null) {
                camera.removeSurface(stamper.surface());
            }
            stamper.release();
            stamper = null;
        }
        recorder.stop();
        recorder = null;
    }
    private Notification notification() {
        NotificationChannel channel = new NotificationChannel("rec", "Recording",
                NotificationManager.IMPORTANCE_MIN);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, ViewerActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "rec")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Dash DVR is recording")
                .setContentIntent(open)
                .build();
    }
}

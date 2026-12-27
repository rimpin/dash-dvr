package com.tacoma.trailcam;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** Live picture, status line and buttons. Recording continues when this is closed. */
public class ViewerActivity extends Activity implements TextureView.SurfaceTextureListener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private RecorderService service;
    private Surface surface;
    private TextView status;
    private boolean bound;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            if (service != null) {
                status.setText(service.status());
            }
            main.postDelayed(this, 1000);
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((RecorderService.LocalBinder) binder).service();
            service.setPreview(surface);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        TextureView view = new TextureView(this);
        view.setSurfaceTextureListener(this);
        root.addView(view, new FrameLayout.LayoutParams(-1, -1));

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setBackgroundColor(0x99000000);
        status.setTextSize(18);
        status.setPadding(24, 12, 24, 12);
        root.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));

        LinearLayout buttons = new LinearLayout(this);
        buttons.addView(button("Lock clip", v -> {
            if (service != null) {
                service.lockCurrentClip();
            }
        }));
        buttons.addView(button("Restart camera", v -> {
            if (service != null) {
                service.restartCamera();
            }
        }));
        buttons.addView(button("Settings", v -> chooseLocation()));
        root.addView(buttons, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END));
        setContentView(root);

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        } else {
            startRecorder();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        for (int result : results) {
            if (result != PackageManager.PERMISSION_GRANTED) {
                status.setText("Camera and storage permission are needed.");
                return;
            }
        }
        startRecorder();
    }

    private void chooseLocation() {
        List<Storage.Target> targets = Storage.targets();
        String[] labels = new String[targets.size()];
        int selected = 0;
        for (int i = 0; i < labels.length; i++) {
            Storage.Target t = targets.get(i);
            labels[i] = t.name + "  -  " + t.root.getUsableSpace() / (1024 * 1024 * 1024) + " GB free";
            if (t.id.equals(Storage.chosenId())) {
                selected = i;
            }
        }
        String title = targets.size() > 1 ? "Save recordings to"
                : "Save recordings to (plug in a drive or card to see it here)";
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    Storage.choose(targets.get(which).id);
                    dialog.dismiss();
                    Toast.makeText(this, "Takes effect with the next clip", Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void startRecorder() {
        Intent intent = new Intent(this, RecorderService.class);
        startForegroundService(intent);
        bound = bindService(intent, connection, BIND_AUTO_CREATE);
        main.post(refresh);
    }

    private Button button(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(18);
        b.setOnClickListener(listener);
        return b;
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(refresh);
        if (service != null) {
            service.setPreview(null);
        }
        if (bound) {
            unbindService(connection);
        }
        super.onDestroy();
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        surface = new Surface(texture);
        if (service != null) {
            service.setPreview(surface);
        }
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        if (service != null) {
            service.setPreview(null);
        }
        surface = null;
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture texture) {
    }
}

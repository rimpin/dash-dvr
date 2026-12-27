package com.tacoma.trailcam;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;

/**
 * Sits between the camera and the encoder and draws the date, time and position onto every frame.
 * The box is solid and in the top-left corner to hide the camera's own stamp, which is wrong.
 */
final class Stamper {
    private static final String TAG = "TrailCam";
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;
    private static final String VERTEX =
            "attribute vec4 pos; attribute vec4 uv; uniform mat4 m; varying vec2 v;"
                    + "void main() { gl_Position = pos; v = (m * uv).xy; }";
    private static final String CAMERA_FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n"
                    + "precision mediump float; varying vec2 v; uniform samplerExternalOES t;"
                    + "void main() { gl_FragColor = texture2D(t, v); }";
    private static final String TEXT_FRAGMENT =
            "precision mediump float; varying vec2 v; uniform sampler2D t;"
                    + "void main() { gl_FragColor = texture2D(t, v); }";
    private static final float[] IDENTITY = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

    private final HandlerThread thread = new HandlerThread("trailcam-stamp");
    private final Handler handler;
    private final int width;
    private final int height;
    private final Supplier<String> text;
    private final float[] transform = new float[16];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Bitmap label;

    private EGLDisplay display;
    private EGLContext context;
    private EGLSurface target;
    private SurfaceTexture texture;
    private Surface input;
    private int cameraTexture;
    private int textTexture;
    private int cameraProgram;
    private int textProgram;
    private String drawn = "";
    private boolean released;

    Stamper(Surface encoder, int width, int height, Supplier<String> text) {
        this.width = width;
        this.height = height;
        this.text = text;
        float size = height / 24f;
        paint.setTextSize(size);
        paint.setColor(Color.WHITE);
        paint.setFakeBoldText(true);
        label = Bitmap.createBitmap(width * 6 / 10, height * 105 / 1000, Bitmap.Config.ARGB_8888);
        thread.start();
        handler = new Handler(thread.getLooper());
        CountDownLatch ready = new CountDownLatch(1);
        handler.post(() -> {
            try {
                setUp(encoder);
            } catch (RuntimeException e) {
                Log.e(TAG, "stamp setup", e);
            } finally {
                ready.countDown();
            }
        });
        try {
            ready.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (input == null) {
            release();
            throw new IllegalStateException("cannot set up the stamp");
        }
    }

    /** The camera draws into this. */
    Surface surface() {
        return input;
    }

    void release() {
        handler.post(() -> {
            released = true;
            if (input != null) {
                input.release();
                texture.release();
            }
            if (display != null) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT);
                if (target != null) {
                    EGL14.eglDestroySurface(display, target);
                }
                if (context != null) {
                    EGL14.eglDestroyContext(display, context);
                }
            }
        });
        thread.quitSafely();
        try {
            thread.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void setUp(Surface encoder) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        EGL14.eglInitialize(display, version, 0, version, 1);
        int[] wanted = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, new int[1], 0);
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        target = EGL14.eglCreateWindowSurface(display, configs[0], encoder,
                new int[]{EGL14.EGL_NONE}, 0);
        if (!EGL14.eglMakeCurrent(display, target, target, context)) {
            throw new IllegalStateException("eglMakeCurrent " + EGL14.eglGetError());
        }
        cameraProgram = program(CAMERA_FRAGMENT);
        textProgram = program(TEXT_FRAGMENT);
        cameraTexture = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
        textTexture = newTexture(GLES20.GL_TEXTURE_2D);
        texture = new SurfaceTexture(cameraTexture);
        texture.setDefaultBufferSize(width, height);
        texture.setOnFrameAvailableListener(t -> draw(), handler);
        input = new Surface(texture);
    }

    private void draw() {
        if (released) {
            return;
        }
        texture.updateTexImage();
        texture.getTransformMatrix(transform);
        GLES20.glViewport(0, 0, width, height);

        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture);
        quad(cameraProgram, new float[]{-1, -1, 1, -1, -1, 1, 1, 1},
                new float[]{0, 0, 1, 0, 0, 1, 1, 1}, transform);

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textTexture);
        String now = text.get();
        if (!now.equals(drawn)) {
            label.eraseColor(Color.BLACK);
            Canvas canvas = new Canvas(label);
            String[] lines = now.split("   ", 2);
            float room = label.getWidth() - 20;
            for (int i = 0; i < lines.length; i++) {
                paint.setTextScaleX(1);
                paint.setTextScaleX(Math.min(1, room / paint.measureText(lines[i])));
                canvas.drawText(lines[i], 10, label.getHeight() * (0.42f + 0.47f * i), paint);
            }
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, label, 0);
            drawn = now;
        }
        float right = -1 + 2f * label.getWidth() / width;
        float bottom = 1 - 2f * label.getHeight() / height;
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        // Top-left corner; the bitmap's first row is its top.
        quad(textProgram, new float[]{-1, bottom, right, bottom, -1, 1, right, 1},
                new float[]{0, 1, 1, 1, 0, 0, 1, 0}, IDENTITY);

        EGLExt.eglPresentationTimeANDROID(display, target, System.nanoTime());
        EGL14.eglSwapBuffers(display, target);
    }

    private static void quad(int program, float[] positions, float[] coordinates, float[] matrix) {
        GLES20.glUseProgram(program);
        int pos = GLES20.glGetAttribLocation(program, "pos");
        int uv = GLES20.glGetAttribLocation(program, "uv");
        GLES20.glEnableVertexAttribArray(pos);
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, buffer(positions));
        GLES20.glEnableVertexAttribArray(uv);
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 0, buffer(coordinates));
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "m"), 1, false, matrix, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    private static FloatBuffer buffer(float[] values) {
        FloatBuffer b = ByteBuffer.allocateDirect(values.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(values).position(0);
        return b;
    }

    private static int newTexture(int kind) {
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        GLES20.glBindTexture(kind, id[0]);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return id[0];
    }

    private static int program(String fragment) {
        int program = GLES20.glCreateProgram();
        String[] sources = {VERTEX, fragment};
        int[] kinds = {GLES20.GL_VERTEX_SHADER, GLES20.GL_FRAGMENT_SHADER};
        for (int i = 0; i < 2; i++) {
            int shader = GLES20.glCreateShader(kinds[i]);
            GLES20.glShaderSource(shader, sources[i]);
            GLES20.glCompileShader(shader);
            GLES20.glAttachShader(program, shader);
        }
        GLES20.glLinkProgram(program);
        int[] linked = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0);
        if (linked[0] == 0) {
            throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
        }
        return program;
    }
}

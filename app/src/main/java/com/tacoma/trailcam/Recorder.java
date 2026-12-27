package com.tacoma.trailcam;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * One hardware encoder that runs for as long as the camera does. Files are switched at a key
 * frame on the writing thread, so no frame is ever dropped between clips.
 */
final class Recorder {
    private static final String TAG = "TrailCam";
    private static final long CLIP_US = 3L * 60 * 1000 * 1000;
    private static final long SYNC_MS = 2000;

    private final MediaCodec codec;
    private final Surface input;
    private final Thread thread;
    private volatile boolean stopping;
    private volatile boolean failed;
    private volatile boolean lockRequested;
    private volatile long bytes;
    private volatile File clip;

    Recorder(int width, int height) throws IOException {
        MediaFormat format = MediaFormat.createVideoFormat("video/avc", width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, width >= 1280 ? 6_000_000 : 2_500_000);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        codec = MediaCodec.createEncoderByType("video/avc");
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        input = codec.createInputSurface();
        codec.start();
        thread = new Thread(this::drain, "trailcam-writer");
        thread.start();
    }

    /** The camera draws into this. */
    Surface surface() {
        return input;
    }

    /** Bytes of video encoded and written; stops growing if frames stop arriving. */
    long bytesWritten() {
        return bytes;
    }

    boolean failed() {
        return failed;
    }

    File clip() {
        return clip;
    }

    boolean lockRequested() {
        return lockRequested;
    }

    void lockCurrentClip() {
        lockRequested = true;
    }

    void stop() {
        stopping = true;
        try {
            thread.join(3000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        input.release();
    }

    private void drain() {
        TsWriter writer = new TsWriter();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        byte[] config = new byte[0];
        long firstUs = -1;
        long clipStartUs = 0;
        long lastSync = SystemClock.elapsedRealtime();
        try {
            while (!stopping) {
                int index = codec.dequeueOutputBuffer(info, 100_000);
                if (index < 0) {
                    continue;
                }
                ByteBuffer buffer = codec.getOutputBuffer(index);
                byte[] data = new byte[info.size];
                buffer.position(info.offset);
                buffer.get(data);
                codec.releaseOutputBuffer(index, false);

                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    config = data;
                    continue;
                }
                boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                if (key && (!writer.isOpen() || info.presentationTimeUs - clipStartUs >= CLIP_US)) {
                    try {
                        finishClip(writer);
                    } catch (IOException e) {
                        Log.e(TAG, "could not close clip", e);
                    }
                    Storage.makeRoom();
                    File next = Storage.newClip();
                    try {
                        writer.open(next);
                        clip = next;
                        clipStartUs = info.presentationTimeUs;
                    } catch (IOException e) {
                        abandon(writer, next, e);
                    }
                }
                if (!writer.isOpen()) {
                    continue;
                }
                if (key) {
                    // Each key frame carries the decoder settings, so any file plays on its own.
                    byte[] whole = new byte[config.length + data.length];
                    System.arraycopy(config, 0, whole, 0, config.length);
                    System.arraycopy(data, 0, whole, config.length, data.length);
                    data = whole;
                }
                if (firstUs < 0) {
                    firstUs = info.presentationTimeUs;
                }
                try {
                    writer.writeFrame(data, 90_000 + (info.presentationTimeUs - firstUs) * 9 / 100, key);
                    bytes += data.length;
                    if (SystemClock.elapsedRealtime() - lastSync >= SYNC_MS) {
                        writer.sync();
                        lastSync = SystemClock.elapsedRealtime();
                    }
                } catch (IOException e) {
                    abandon(writer, clip, e);
                }
            }
        } catch (RuntimeException e) {
            Log.e(TAG, "recording stopped", e);
            failed = true;
        } finally {
            try {
                finishClip(writer);
            } catch (IOException e) {
                Log.e(TAG, "could not close clip", e);
            }
            try {
                codec.stop();
            } catch (RuntimeException e) {
                Log.e(TAG, "encoder stop", e);
            }
            codec.release();
        }
    }

    private void abandon(TsWriter writer, File file, IOException cause) {
        Log.e(TAG, "cannot write " + file, cause);
        Storage.writeFailed(file.getParentFile());
        try {
            writer.close();
        } catch (IOException ignored) {
            // The drive is gone; the next clip opens somewhere else.
        }
    }

    private void finishClip(TsWriter writer) throws IOException {
        if (!writer.isOpen()) {
            return;
        }
        writer.close();
        File done = clip;
        if (lockRequested && !done.renameTo(
                new File(done.getParentFile(), Storage.LOCKED_PREFIX + done.getName()))) {
            Log.e(TAG, "could not lock " + done);
        }
        lockRequested = false;
    }
}

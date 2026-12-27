package com.tacoma.trailcam;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Writes H.264 into an MPEG transport stream. Unlike MP4 there is no index to write at the
 * end, so a file cut off by a power loss or crash still plays up to the last bytes on disk.
 * Use one instance for the whole recording so counters carry on across files.
 */
final class TsWriter {
    private static final int PACKET = 188;
    private static final int PMT_PID = 0x1000;
    private static final int VIDEO_PID = 0x100;

    private final byte[] packet = new byte[PACKET];
    private final int[] counters = new int[3];
    private FileOutputStream file;
    private OutputStream out;

    void open(File target) throws IOException {
        file = new FileOutputStream(target);
        out = new BufferedOutputStream(file, 64 * 1024);
        writeTables();
    }

    boolean isOpen() {
        return out != null;
    }

    /** Forces what has been written so far onto storage. */
    void sync() throws IOException {
        if (out != null) {
            out.flush();
            file.getFD().sync();
        }
    }

    void close() throws IOException {
        if (out != null) {
            try {
                sync();
            } finally {
                OutputStream done = out;
                out = null;
                done.close();
            }
        }
    }

    /**
     * @param frame one Annex B access unit (start codes included)
     * @param pts   presentation time in 90 kHz units
     */
    void writeFrame(byte[] frame, long pts, boolean keyFrame) throws IOException {
        if (keyFrame) {
            writeTables();
        }
        byte[] aud = {0, 0, 0, 1, 0x09, (byte) 0xF0};
        byte[] pes = new byte[14 + aud.length + frame.length];
        pes[2] = 1;
        pes[3] = (byte) 0xE0;
        pes[6] = (byte) 0x80;
        pes[7] = (byte) 0x80;
        pes[8] = 5;
        pes[9] = (byte) (0x21 | ((pts >> 29) & 0x0E));
        pes[10] = (byte) (pts >> 22);
        pes[11] = (byte) (((pts >> 14) & 0xFE) | 1);
        pes[12] = (byte) (pts >> 7);
        pes[13] = (byte) (((pts << 1) & 0xFE) | 1);
        System.arraycopy(aud, 0, pes, 14, aud.length);
        System.arraycopy(frame, 0, pes, 14 + aud.length, frame.length);

        int offset = 0;
        boolean first = true;
        while (offset < pes.length) {
            // Adaptation field: the clock reference on the first packet, stuffing on the last.
            int adaptation = first ? 8 : 0;
            int room = PACKET - 4 - adaptation;
            int remaining = pes.length - offset;
            if (remaining < room) {
                adaptation += room - remaining;
                room = remaining;
            }
            header(VIDEO_PID, 2, first, adaptation > 0);
            if (adaptation > 0) {
                packet[4] = (byte) (adaptation - 1);
                if (adaptation > 1) {
                    int flags = 0;
                    int used = 6;
                    if (first) {
                        flags = keyFrame ? 0x50 : 0x10;
                        long pcr = pts - 9000;
                        packet[6] = (byte) (pcr >> 25);
                        packet[7] = (byte) (pcr >> 17);
                        packet[8] = (byte) (pcr >> 9);
                        packet[9] = (byte) (pcr >> 1);
                        packet[10] = (byte) (((pcr & 1) << 7) | 0x7E);
                        packet[11] = 0;
                        used = 12;
                    }
                    packet[5] = (byte) flags;
                    for (int i = used; i < 4 + adaptation; i++) {
                        packet[i] = (byte) 0xFF;
                    }
                }
            }
            System.arraycopy(pes, offset, packet, 4 + adaptation, room);
            out.write(packet);
            offset += room;
            first = false;
        }
    }

    private void header(int pid, int counter, boolean start, boolean adaptation) {
        packet[0] = 0x47;
        packet[1] = (byte) ((start ? 0x40 : 0) | (pid >> 8));
        packet[2] = (byte) pid;
        packet[3] = (byte) ((adaptation ? 0x30 : 0x10) | (counters[counter]++ & 0x0F));
    }

    private void writeTables() throws IOException {
        writeTable(0, 0, new int[]{
                0x00, 0xB0, 0x0D, 0x00, 0x01, 0xC1, 0x00, 0x00,
                0x00, 0x01, 0xE0 | (PMT_PID >> 8), PMT_PID & 0xFF});
        writeTable(PMT_PID, 1, new int[]{
                0x02, 0xB0, 0x12, 0x00, 0x01, 0xC1, 0x00, 0x00,
                0xE0 | (VIDEO_PID >> 8), VIDEO_PID & 0xFF, 0xF0, 0x00,
                0x1B, 0xE0 | (VIDEO_PID >> 8), VIDEO_PID & 0xFF, 0xF0, 0x00});
    }

    private void writeTable(int pid, int counter, int[] section) throws IOException {
        header(pid, counter, true, false);
        packet[4] = 0;
        int at = 5;
        int crc = 0xFFFFFFFF;
        for (int value : section) {
            packet[at++] = (byte) value;
            crc ^= value << 24;
            for (int bit = 0; bit < 8; bit++) {
                crc = crc < 0 ? (crc << 1) ^ 0x04C11DB7 : crc << 1;
            }
        }
        for (int shift = 24; shift >= 0; shift -= 8) {
            packet[at++] = (byte) (crc >> shift);
        }
        while (at < PACKET) {
            packet[at++] = (byte) 0xFF;
        }
        out.write(packet);
    }
}

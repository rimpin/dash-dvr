package com.tacoma.trailcam;

import android.content.Context;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Where clips live (head unit, microSD or thumb drive), and the loop-recording cleanup. */
final class Storage {
    private static final String TAG = "TrailCam";
    private static final String FOLDER = "DashDVR";
    private static final long GB = 1024L * 1024 * 1024;
    private static final long INTERNAL_MAX_TOTAL = 30 * GB;
    private static final long INTERNAL_MIN_FREE = 4 * GB;
    private static final long REMOVABLE_MIN_FREE = GB;
    private static final long RETRY_MS = 60_000;
    static final String LOCKED_PREFIX = "LOCKED_";

    private static Context context;
    private static volatile File badFolder;
    private static volatile long badSince;

    /** A place the user can choose. The id is empty for the head unit's own memory. */
    static final class Target {
        final String id;
        final String name;
        final File root;

        Target(String id, String name, File root) {
            this.id = id;
            this.name = name;
            this.root = root;
        }
    }

    private Storage() {
    }

    static void init(Context app) {
        context = app;
    }

    /** Head unit memory first, then every removable drive that is plugged in right now. */
    static List<Target> targets() {
        List<Target> found = new ArrayList<>();
        found.add(new Target("", "Head unit memory", Environment.getExternalStorageDirectory()));
        for (StorageVolume v : context.getSystemService(StorageManager.class).getStorageVolumes()) {
            File root = v.getDirectory();
            if (v.isRemovable() && v.getUuid() != null && root != null
                    && Environment.MEDIA_MOUNTED.equals(v.getState())) {
                found.add(new Target(v.getUuid(), v.getDescription(context) + " (" + v.getUuid() + ")", root));
            }
        }
        return found;
    }

    static String chosenId() {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("volume", "");
    }

    static void choose(String id) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("volume", id).apply();
        badFolder = null;
    }

    /** A drive that failed to write is left alone for a minute. */
    static void writeFailed(File folder) {
        if (folder != null && !folder.equals(internalFolder())) {
            badFolder = folder;
            badSince = System.currentTimeMillis();
        }
    }

    static File newClip() {
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
        return new File(folder(), stamp + ".ts");
    }

    /** The chosen drive if it can be written to, otherwise the head unit: never stop recording. */
    static File folder() {
        String id = chosenId();
        if (!id.isEmpty()) {
            for (Target t : targets()) {
                if (t.id.equals(id)) {
                    File dir = removableFolder(t.root);
                    if (dir != null) {
                        return dir;
                    }
                }
            }
        }
        File dir = internalFolder();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.e(TAG, "cannot create " + dir);
        }
        return dir;
    }

    private static File internalFolder() {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), FOLDER);
    }

    private static File removableFolder(File root) {
        List<File> candidates = new ArrayList<>();
        candidates.add(new File(root, FOLDER));
        // Fallback that needs no special access: the app's own folder on that drive.
        for (File own : context.getExternalFilesDirs(null)) {
            if (own != null && own.getPath().startsWith(root.getPath() + "/")) {
                candidates.add(new File(own, FOLDER));
            }
        }
        for (File dir : candidates) {
            boolean resting = dir.equals(badFolder) && System.currentTimeMillis() - badSince < RETRY_MS;
            if (!resting && writable(dir)) {
                return dir;
            }
        }
        return null;
    }

    private static boolean writable(File dir) {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            return false;
        }
        File probe = new File(dir, ".probe");
        try {
            probe.createNewFile();
            return probe.delete();
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Deletes the oldest unlocked clips until there is room. Only files this app names are
     * touched, and locked clips are never deleted.
     */
    static void makeRoom() {
        File dir = folder();
        File[] clips = dir.listFiles((d, name) ->
                name.matches("(LOCKED_)?\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d\\.(ts|mp4)"));
        if (clips == null) {
            return;
        }
        boolean internal = dir.equals(internalFolder());
        long maxTotal = internal ? INTERNAL_MAX_TOTAL : Long.MAX_VALUE;
        long minFree = internal ? INTERNAL_MIN_FREE : REMOVABLE_MIN_FREE;
        long total = 0;
        for (File f : clips) {
            total += f.length();
        }
        Arrays.sort(clips, Comparator.comparingLong(File::lastModified));
        for (File f : clips) {
            if (total <= maxTotal && dir.getUsableSpace() >= minFree) {
                return;
            }
            if (f.getName().startsWith(LOCKED_PREFIX)) {
                continue;
            }
            long size = f.length();
            if (f.delete()) {
                total -= size;
            }
        }
    }
}

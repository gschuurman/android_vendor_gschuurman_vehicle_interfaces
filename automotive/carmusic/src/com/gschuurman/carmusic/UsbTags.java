package com.gschuurman.carmusic;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tags (title, artist, album) of the songs on a USB stick, for choosing what to import by artist
 * or album. Reading a file's tags takes a moment, so they are cached per stick in the app's cache
 * (keyed by path, size and modification time): the second time a stick is opened it is instant.
 */
final class UsbTags {
    private static final String TAG = "CarMusic";

    /** A song on the stick with its tags; artist/album fall back to the Artist/Album folders. */
    static final class Entry {
        final File file;
        final String title, artist, album;

        Entry(File file, String title, String artist, String album) {
            this.file = file;
            this.title = title;
            this.artist = artist;
            this.album = album;
        }
    }

    /** Progress while reading; called on the reading thread. */
    interface Progress {
        void onProgress(int done, int total);

        boolean isCancelled();
    }

    /** Tags read so far in this process, by file path: {stamp, title, artist, album}. */
    private static final Map<String, String[]> sMemory = new ConcurrentHashMap<>();

    private UsbTags() {
    }

    /**
     * A song of a stick with its tags, for browsing. Tags come from memory; a file not read yet
     * is read now unless 'deadlineNanos' (System.nanoTime) has passed or is 0, in which case it
     * is named from its file and folders (the tags come with the next listing).
     */
    static Entry tagged(File root, File f, long deadlineNanos) {
        final String stamp = f.length() + ":" + f.lastModified();
        String[] tags = sMemory.get(f.getPath());
        if (tags == null || !tags[0].equals(stamp)) {
            if (deadlineNanos == 0 || System.nanoTime() - deadlineNanos > 0) {
                tags = new String[] {stamp, "", "", ""};
            } else {
                tags = readTags(f, stamp);
                sMemory.put(f.getPath(), tags);
            }
        }
        return entry(root, f, tags);
    }

    /** Tags of every song on the stick, in scan (path) order; null if cancelled. */
    static List<Entry> read(Context context, File root, Progress progress) {
        final List<File> files = new ArrayList<>();
        for (UsbMusic.Track t : UsbMusic.scan(root)) {
            if (!t.playlist && !t.cover) files.add(t.file);
        }
        final File cacheFile = new File(context.getCacheDir(),
                "usbtags_" + Uri.encode(root.getPath()).hashCode() + ".tsv");
        final Map<String, String[]> cache = load(cacheFile);
        final List<Entry> entries = new ArrayList<>();
        final Map<String, String[]> fresh = new HashMap<>();
        for (int i = 0; i < files.size(); ++i) {
            if (progress.isCancelled()) return null;
            if (i % 10 == 0) progress.onProgress(i, files.size());
            final File f = files.get(i);
            final String stamp = f.length() + ":" + f.lastModified();
            String[] tags = cache.get(f.getPath());
            if (tags == null || !tags[0].equals(stamp)) tags = sMemory.get(f.getPath());
            if (tags == null || !tags[0].equals(stamp)) tags = readTags(f, stamp);
            fresh.put(f.getPath(), tags);
            sMemory.put(f.getPath(), tags);
            entries.add(entry(root, f, tags));
        }
        progress.onProgress(files.size(), files.size());
        save(cacheFile, fresh);
        return entries;
    }

    private static Entry entry(File root, File f, String[] tags) {
        // Folder names for untagged songs: Stick/Artist/Album/song
        final File albumDir = f.getParentFile();
        String folderAlbum = null, folderArtist = null;
        if (albumDir != null && !albumDir.equals(root)) {
            folderAlbum = albumDir.getName();
            final File artistDir = albumDir.getParentFile();
            if (artistDir != null && !artistDir.equals(root)) folderArtist = artistDir.getName();
        }
        final String title = Names.known(tags[1]);
        final String artist = Names.known(tags[2]);
        final String album = Names.known(tags[3]);
        return new Entry(f, title != null ? title : Names.title(null, f.getName()),
                artist != null ? artist : folderArtist, album != null ? album : folderAlbum);
    }

    /** {stamp, title, artist, album} of a file; empty strings for missing tags. */
    private static String[] readTags(File f, String stamp) {
        final MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(f.getPath());
            return new String[] {stamp,
                    clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)),
                    clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)),
                    clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM))};
        } catch (RuntimeException e) {
            Log.w(TAG, "Can't read the tags of " + f + ": " + e.getMessage());
            return new String[] {stamp, "", "", ""};
        } finally {
            try {
                r.release();
            } catch (IOException | RuntimeException ignored) {
                // Nothing to release.
            }
        }
    }

    /** Tags without tabs and line breaks (the cache format's separators). */
    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }

    private static Map<String, String[]> load(File file) {
        final Map<String, String[]> cache = new HashMap<>();
        if (!file.exists()) return cache;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                final String[] parts = line.split("\t", -1);
                if (parts.length == 5) {
                    cache.put(parts[0], new String[] {parts[1], parts[2], parts[3], parts[4]});
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "Tag cache " + file + " unreadable, reading the stick again", e);
        }
        return cache;
    }

    private static void save(File file, Map<String, String[]> tags) {
        final File tmp = new File(file.getPath() + ".tmp");
        try (Writer out = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String[]> e : tags.entrySet()) {
                final String[] t = e.getValue();
                out.write(e.getKey() + '\t' + t[0] + '\t' + t[1] + '\t' + t[2] + '\t' + t[3] + '\n');
            }
        } catch (IOException e) {
            Log.w(TAG, "Can't write the tag cache " + file, e);
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(file)) tmp.delete();
    }
}

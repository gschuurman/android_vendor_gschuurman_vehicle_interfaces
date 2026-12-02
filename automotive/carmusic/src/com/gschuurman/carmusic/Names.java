package com.gschuurman.carmusic;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Display names from MediaStore values (plain Java, see CarMusicNamesTests). MediaStore fills in
 * "<unknown>" for missing tags and the file name for a missing title; these turn that into what a
 * person would call the song, album, artist or playlist.
 */
final class Names {
    /** MediaStore.UNKNOWN_STRING, without depending on the framework. */
    static final String UNKNOWN = "<unknown>";

    /** "01 - ", "01. ", "1) ", "01_", "01 " before a title taken from a file name. */
    private static final Pattern TRACK_PREFIX =
            Pattern.compile("^\\s*\\d{1,3}\\s*(?:[-–—._)]\\s*|\\s+)(?=\\S)");
    /** " (1)": the suffix a copy gets when a file of that name already exists. */
    private static final Pattern COPY_SUFFIX = Pattern.compile("\\s+\\(\\d{1,3}\\)$");
    private static final String[] PLAYLIST_EXTENSIONS = {".m3u8", ".m3u", ".pls"};
    private static final String MUSIC_ROOT = "Music";

    private Names() {
    }

    /** null for a missing or unknown tag, else the value. */
    static String known(String value) {
        if (value == null) return null;
        final String v = value.trim();
        return v.isEmpty() || UNKNOWN.equals(v) ? null : v;
    }

    /** The file name without its extension. */
    static String stem(String fileName) {
        if (fileName == null) return "";
        final int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    /** True for a copy's file name, like "Song (1).mp3". */
    static boolean isCopy(String fileName) {
        return COPY_SUFFIX.matcher(stem(fileName)).find();
    }

    /**
     * The title to show. A tagged title is kept as is; a title MediaStore took from the file name
     * (untagged file) loses its track number and copy suffix: "01 - One More Time (1)" becomes
     * "One More Time".
     */
    static String title(String title, String fileName) {
        final String stem = stem(fileName);
        final String t = known(title);
        if (t != null && !t.equals(stem)) return t;
        String clean = COPY_SUFFIX.matcher(stem).replaceFirst("");
        clean = TRACK_PREFIX.matcher(clean).replaceFirst("");
        return clean.isEmpty() ? stem : clean;
    }

    /**
     * The artist of an untagged song from its folder, for the usual Music/Artist/Album/ layout:
     * the folder above the album folder. null if the path doesn't look like that.
     */
    static String folderArtist(String relativePath, String album) {
        if (relativePath == null || album == null) return null;
        final String[] parts = relativePath.replaceAll("/+$", "").split("/");
        if (parts.length < 3 || !parts[parts.length - 1].equalsIgnoreCase(album.trim())) return null;
        final String artist = parts[parts.length - 2].trim();
        return artist.isEmpty() || artist.equalsIgnoreCase(MUSIC_ROOT) ? null : artist;
    }

    /** A playlist file's name without its playlist extensions: "Mix.m3u8.m3u" becomes "Mix". */
    static String playlist(String name) {
        if (name == null) return "";
        String n = name.trim();
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String ext : PLAYLIST_EXTENSIONS) {
                if (n.length() > ext.length() && n.toLowerCase(Locale.ROOT).endsWith(ext)) {
                    n = n.substring(0, n.length() - ext.length()).trim();
                    stripped = true;
                }
            }
        }
        return n;
    }

    /** Songs with the same key may be the same recording: same shown title, artist and album. */
    static String duplicateKey(String title, String artist, String album) {
        return lower(title) + '\u0000' + lower(artist) + '\u0000' + lower(album);
    }

    /**
     * Two songs with the same {@link #duplicateKey} are the same recording (a file imported twice)
     * when their lengths are within a second, or one length is unknown (0: not scanned).
     */
    static boolean sameLength(long aMs, long bMs) {
        return aMs <= 0 || bMs <= 0 || Math.abs(aMs - bMs) < 1000;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}

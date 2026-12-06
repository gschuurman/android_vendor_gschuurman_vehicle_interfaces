package com.gschuurman.carmusic;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.support.v4.media.MediaBrowserCompat.MediaItem;
import android.support.v4.media.MediaDescriptionCompat;
import android.util.Log;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Music played straight from USB sticks, without importing it: the sticks are listed at the top
 * of Folders, with their folders and songs, "Shuffle all" for the whole stick and "Import" to copy
 * it into the library. Files are read through the media FUSE view (READ_MEDIA_AUDIO), like the
 * import does; songs are named from their files and folders and get their tags when played.
 *
 * <p>Media ids: "usbvol:&lt;stick root&gt;", "usbdir:&lt;folder&gt;", "usball:&lt;stick root&gt;" (all
 * songs of the stick, for shuffle), "usblists:&lt;stick root&gt;" (its playlists) and
 * "usblist:&lt;playlist file&gt;" are browsable nodes; a song's key is "usb:&lt;file path&gt;". Sticks,
 * folders and playlists carry the "import" browse action (see {@link #ACTION_IMPORT}). Only paths
 * on a mounted USB stick are accepted.
 */
final class UsbLibrary {
    private static final String TAG = "CarMusic";
    static final String SONG_KEY = "usb:";
    private static final String VOLUME = "usbvol:";
    private static final String DIR = "usbdir:";
    private static final String ALL = "usball:";
    private static final String LISTS = "usblists:";
    private static final String LIST = "usblist:";
    /** Custom browse action on sticks, folders and playlists: import them into the library. */
    static final String ACTION_IMPORT = "import";
    static final String KEY_ACTION_ID_LIST = "androidx.media.utils.extras.CUSTOM_BROWSER_ACTION_ID_LIST";
    /** Folders deeper than this aren't searched for music when listing a folder. */
    private static final int MAX_DEPTH = 8;
    private static final List<String> SKIP_DIRS = Arrays.asList(
            "android", "lost.dir", "system volume information", "$recycle.bin", ".trashes");

    private final Context mContext;
    private final Collator mCollator;
    private final MusicLibrary mLibrary;

    UsbLibrary(Context context, Collator collator, MusicLibrary library) {
        mContext = context;
        mCollator = collator;
        mLibrary = library;
    }

    static boolean isNode(String id) {
        return id.startsWith(VOLUME) || id.startsWith(DIR) || id.startsWith(ALL)
                || id.startsWith(LISTS) || id.startsWith(LIST);
    }

    static boolean isSongKey(String key) {
        return key.startsWith(SONG_KEY);
    }

    static Uri folderArtUri(File dir) {
        return Uri.parse("content://" + ArtProvider.AUTHORITY + "/usbdir/" + Uri.encode(dir.getPath()));
    }

    /** One entry per mounted stick with music, for the top of Folders. */
    void volumeItems(List<MediaItem> items) {
        for (UsbMusic.Volume v : UsbMusic.volumes(mContext)) {
            if (!hasAudio(v.root, 0)) continue;
            items.add(new MediaItem(new MediaDescriptionCompat.Builder()
                    .setMediaId(VOLUME + v.root.getPath())
                    .setTitle(mContext.getString(R.string.usb_volume, v.label))
                    .setSubtitle(mContext.getString(R.string.usb_volume_summary))
                    .setIconUri(Uri.parse("android.resource://" + mContext.getPackageName()
                            + "/drawable/ic_usb"))
                    .setExtras(withImport(MusicLibrary.browsableExtras(MusicLibrary.STYLE_LIST)))
                    .build(), MediaItem.FLAG_BROWSABLE));
        }
    }

    /** Item extras with the import browse action. */
    private static Bundle withImport(Bundle extras) {
        final Bundle b = extras != null ? new Bundle(extras) : new Bundle();
        b.putStringArrayList(KEY_ACTION_ID_LIST, new ArrayList<>(List.of(ACTION_IMPORT)));
        return b;
    }

    /** Children of a stick or one of its folders. */
    void children(String nodeId, List<MediaItem> items) {
        if (nodeId.startsWith(LISTS)) {
            playlistItems(nodeId, items);
            return;
        }
        if (nodeId.startsWith(LIST)) {
            mLibrary.addSongs(items, nodeId, songs(nodeId));
            return;
        }
        final File dir = nodeDir(nodeId);
        if (dir == null) return;
        if (nodeId.startsWith(VOLUME)) {
            // Whole stick: shuffle it; its playlists
            final int count = songsBelow(dir).size();
            final String countText = mContext.getResources().getQuantityString(
                    R.plurals.song_count, count, count);
            items.add(new MediaItem(new MediaDescriptionCompat.Builder()
                    .setMediaId(MusicLibrary.SHUFFLE + ALL + dir.getPath())
                    .setTitle(mContext.getString(R.string.shuffle_all))
                    .setSubtitle(countText)
                    .setIconUri(drawable("ic_shuffle_on"))
                    .build(), MediaItem.FLAG_PLAYABLE));
            if (!playlists(dir).isEmpty()) {
                items.add(MusicLibrary.browsable(LISTS + dir.getPath(),
                        mContext.getString(R.string.browse_playlists), MusicLibrary.STYLE_LIST));
            }
        }
        for (File sub : subfolders(dir)) {
            final MediaItem item = MusicLibrary.browsable(DIR + sub.getPath(), sub.getName(),
                    MusicLibrary.STYLE_LIST);
            items.add(new MediaItem(new MediaDescriptionCompat.Builder()
                    .setMediaId(item.getMediaId())
                    .setTitle(sub.getName())
                    // Album folders (songs of their own) get a cover; artist folders don't
                    .setIconUri(audioFiles(sub).length > 0 ? folderArtUri(sub) : null)
                    .setExtras(withImport(item.getDescription().getExtras()))
                    .build(), MediaItem.FLAG_BROWSABLE));
        }
        // The folder's own songs; picking one queues the folder
        final List<MusicLibrary.Song> songs = songsIn(dir);
        if (nodeId.startsWith(VOLUME)) {
            // Shuffle is already offered for the whole stick
            for (MusicLibrary.Song s : songs) items.add(songItem(DIR + dir.getPath(), s));
        } else {
            mLibrary.addSongs(items, DIR + dir.getPath(), songs);
        }
    }

    private MediaItem songItem(String parent, MusicLibrary.Song s) {
        return new MediaItem(new MediaDescriptionCompat.Builder()
                .setMediaId(MusicLibrary.songId(parent, s))
                .setTitle(s.title).setSubtitle(s.artist).setDescription(s.album)
                .setIconUri(s.artUri())
                .build(), MediaItem.FLAG_PLAYABLE);
    }

    /** The stick's playlists, with the import action. */
    private void playlistItems(String nodeId, List<MediaItem> items) {
        final File root = nodeDir(nodeId);
        if (root == null) return;
        for (UsbMusic.Track t : playlists(root)) {
            final MediaItem item = MusicLibrary.browsable(LIST + t.file.getPath(),
                    Names.playlist(Names.stem(t.file.getName())), MusicLibrary.STYLE_LIST);
            items.add(new MediaItem(new MediaDescriptionCompat.Builder()
                    .setMediaId(item.getMediaId())
                    .setTitle(item.getDescription().getTitle())
                    .setIconUri(drawable("ic_playlist"))
                    .setExtras(withImport(item.getDescription().getExtras()))
                    .build(), MediaItem.FLAG_BROWSABLE));
        }
    }

    private static List<UsbMusic.Track> playlists(File root) {
        final List<UsbMusic.Track> result = new ArrayList<>();
        for (UsbMusic.Track t : UsbMusic.scan(root)) if (t.playlist) result.add(t);
        return result;
    }

    /** Songs of a playlist file on a stick that are on the stick, in playlist order. */
    private List<MusicLibrary.Song> playlistSongs(File playlist) {
        final List<MusicLibrary.Song> songs = new ArrayList<>();
        for (File f : UsbMusic.playlistFiles(rootOf(playlist), playlist)) songs.add(song(f));
        return songs;
    }

    /**
     * What the import action on an item copies: the files and folders to import, and a name for
     * the message. null if the item isn't on a mounted stick.
     */
    Selection selection(String itemId) {
        if (itemId.startsWith(LIST)) {
            final File f = new File(itemId.substring(LIST.length()));
            final File root = rootOf(f);
            if (root == null || !f.isFile()) return null;
            return new Selection(root, f, Names.playlist(Names.stem(f.getName())));
        }
        final File dir = nodeDir(itemId);
        if (dir == null) return null;
        final File root = rootOf(dir);
        final UsbMusic.Volume v = volume(root.getPath());
        return new Selection(root, dir, dir.equals(root) && v != null ? v.label : dir.getName());
    }

    /** A folder or playlist of a stick to import. */
    static final class Selection {
        final File root, target;
        final String name;

        Selection(File root, File target, String name) {
            this.root = root;
            this.target = target;
            this.name = name;
        }
    }

    /** Songs of a node: a folder's own songs, or every song of the stick for "usball:". */
    List<MusicLibrary.Song> songs(String nodeId) {
        if (nodeId.startsWith(LIST)) {
            final File f = new File(nodeId.substring(LIST.length()));
            return rootOf(f) != null && f.isFile() ? playlistSongs(f) : new ArrayList<>();
        }
        final File dir = nodeDir(nodeId);
        if (dir == null) return new ArrayList<>();
        return nodeId.startsWith(ALL) ? songsBelow(dir) : songsIn(dir);
    }

    /** The stick whose root is 'path', or null if it isn't mounted (any more). */
    UsbMusic.Volume volume(String path) {
        for (UsbMusic.Volume v : UsbMusic.volumes(mContext)) {
            if (v.root.getPath().equals(path)) return v;
        }
        return null;
    }

    /** The song for a key from a media id or the saved queue; null if not on a mounted stick. */
    MusicLibrary.Song song(String key) {
        if (!isSongKey(key)) return null;
        final File file = new File(key.substring(SONG_KEY.length()));
        if (rootOf(file) == null || !file.isFile() || UsbMusic.mimeType(file.getName()) == null) {
            return null;
        }
        return song(file);
    }

    /** A song named from its file and folders (or tags already read): Stick/Artist/Album/01 - Title.mp3. */
    private MusicLibrary.Song song(File file) {
        return song(file, 0);
    }

    /**
     * A song with its tags where known. Files whose tags aren't read yet are read until
     * 'deadlineNanos' (System.nanoTime); 0 reads none.
     */
    private MusicLibrary.Song song(File file, long deadlineNanos) {
        final UsbTags.Entry e = UsbTags.tagged(rootOf(file), file, deadlineNanos);
        return new MusicLibrary.Song(file, e.title, e.artist, e.album, 0);
    }

    /**
     * The song with the tags of its file (title, artist, album, length) where it has them; for
     * Now Playing. Runs on a worker thread.
     */
    static MusicLibrary.Song withTags(MusicLibrary.Song song) {
        if (!song.onUsb()) return song;
        final MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(song.file.getPath());
            final String title = Names.known(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
            final String artist = Names.known(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
            final String album = Names.known(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
            long duration = 0;
            try {
                duration = Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            } catch (NumberFormatException e) {
                // Unknown length.
            }
            return new MusicLibrary.Song(song.file, title != null ? title : song.title,
                    artist != null ? artist : song.artist, album != null ? album : song.album,
                    duration);
        } catch (RuntimeException e) {
            Log.w(TAG, "Can't read the tags of " + song.file, e);
            return song;
        } finally {
            try {
                r.release();
            } catch (java.io.IOException | RuntimeException ignored) {
                // Nothing to release.
            }
        }
    }

    /** The folder of a node, if it is on a mounted stick. */
    private File nodeDir(String nodeId) {
        final String path;
        if (nodeId.startsWith(VOLUME)) {
            path = nodeId.substring(VOLUME.length());
        } else if (nodeId.startsWith(DIR)) {
            path = nodeId.substring(DIR.length());
        } else if (nodeId.startsWith(ALL)) {
            path = nodeId.substring(ALL.length());
        } else if (nodeId.startsWith(LISTS)) {
            path = nodeId.substring(LISTS.length());
        } else {
            return null;
        }
        final File dir = new File(path);
        return rootOf(dir) != null && dir.isDirectory() ? dir : null;
    }

    /** Root of the mounted stick 'f' is on (or is), or null. Rejects "..". */
    File rootOf(File f) {
        final String path = f.getPath();
        if (path.contains("/../") || path.endsWith("/..")) return null;
        for (UsbMusic.Volume v : UsbMusic.volumes(mContext)) {
            final String root = v.root.getPath();
            if (path.equals(root) || path.startsWith(root + "/")) return v.root;
        }
        return null;
    }

    /** True if the folder is on a mounted stick (for ArtProvider). */
    boolean onStick(File dir) {
        return rootOf(dir) != null;
    }

    /** Reading tags for one listing stops after this long; the rest is named from its files. */
    private static final long TAGS_BUDGET_NANOS = 4_000_000_000L;

    private List<MusicLibrary.Song> songsIn(File dir) {
        final List<MusicLibrary.Song> songs = new ArrayList<>();
        final long deadline = System.nanoTime() + TAGS_BUDGET_NANOS;
        for (File f : audioFiles(dir)) songs.add(song(f, deadline));
        return songs;
    }

    private List<MusicLibrary.Song> songsBelow(File root) {
        final List<MusicLibrary.Song> songs = new ArrayList<>();
        for (UsbMusic.Track t : UsbMusic.scan(root)) {
            if (!t.playlist && !t.cover) songs.add(song(t.file));
        }
        return songs;
    }

    /** Audio files directly in 'dir', in file name order (track numbers first). */
    static File[] audioFiles(File dir) {
        final File[] files = dir.listFiles(f -> f.isFile() && !f.getName().startsWith(".")
                && UsbMusic.mimeType(f.getName()) != null);
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return files;
    }

    /** Subfolders with music somewhere below them, sorted by name. */
    private List<File> subfolders(File dir) {
        final boolean root = rootOf(dir) != null && rootOf(dir).equals(dir);
        final List<File> result = new ArrayList<>();
        final File[] dirs = dir.listFiles(File::isDirectory);
        if (dirs == null) return result;
        for (File d : dirs) {
            final String name = d.getName();
            if (name.startsWith(".")) continue;
            if (root && SKIP_DIRS.contains(name.toLowerCase(Locale.ROOT))) continue;
            if (hasAudio(d, 1)) result.add(d);
        }
        result.sort((a, b) -> mCollator.compare(a.getName(), b.getName()));
        return result;
    }

    /** True if there is an audio file in 'dir' or below it (stops at the first one). */
    private static boolean hasAudio(File dir, int depth) {
        if (depth > MAX_DEPTH) return false;
        final File[] entries = dir.listFiles();
        if (entries == null) return false;
        for (File f : entries) {
            if (f.isFile() && UsbMusic.mimeType(f.getName()) != null) return true;
        }
        for (File f : entries) {
            if (f.isDirectory() && !f.getName().startsWith(".") && hasAudio(f, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    private Uri drawable(String name) {
        // By name: the Media app's UriUtils can't resolve numeric resource ids.
        return Uri.parse("android.resource://" + mContext.getPackageName() + "/drawable/" + name);
    }
}

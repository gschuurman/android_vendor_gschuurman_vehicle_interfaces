package com.gschuurman.carmusic;

import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.MediaStore.Audio;
import android.util.Log;
import android.util.Size;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Cover art for the car Media app (which has no access to this app's music), rendered here and
 * cached as PNG:
 * <ul>
 *   <li>content://com.gschuurman.carmusic.art/album/&lt;album id&gt;: the art embedded in the
 *       songs (MediaStore album thumbnail), else the cover image of the album's folder imported
 *       from USB (Covers), else a generated cover with the album's name (CoverArt).
 *   <li>content://com.gschuurman.carmusic.art/node/&lt;browse node id&gt;: a playlist's (or
 *       Favorites', ...) cover: a 2x2 collage of its first four album covers, else its first
 *       album's cover, else a generated cover with its name.
 * </ul>
 */
public final class ArtProvider extends ContentProvider {
    private static final String TAG = "CarMusic";
    static final String AUTHORITY = "com.gschuurman.carmusic.art";
    private static final int SIZE_PX = CoverArt.SIZE_PX;
    /** Real album art: album_<id>.png, or album_<id>.none when the album has none. */
    private static final String ALBUM_PREFIX = "album_";
    /** Generated covers, keyed by album id and the names drawn on them. */
    private static final String GENERATED_PREFIX = "generated_";
    /** Covers of folders on USB sticks, keyed by path and modification time. */
    private static final String USB_PREFIX = "usb_";
    /** Node collages, keyed by node and the albums in them. */
    private static final String NODE_PREFIX = "node_";
    /** Songs of a node looked at for its collage. */
    private static final int NODE_SONGS = 200;

    /** Drops the cached art, after covers changed. */
    static void invalidate(Context context) {
        final File[] files = context.getCacheDir().listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.getName().startsWith(ALBUM_PREFIX) || f.getName().startsWith(NODE_PREFIX)
                    || f.getName().startsWith(USB_PREFIX)) {
                f.delete();
            }
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        final List<String> path = uri.getPathSegments();
        if (path.size() != 2) throw new FileNotFoundException(uri.toString());
        final File file;
        final long token = Binder.clearCallingIdentity();
        try {
            switch (path.get(0)) {
                case "album":
                    file = albumCover(parseId(uri, path.get(1)));
                    break;
                case "node":
                    file = nodeCover(path.get(1));
                    break;
                case "usbdir":
                    file = usbFolderCover(new File(path.get(1)));
                    break;
                default:
                    throw new FileNotFoundException(uri.toString());
            }
        } catch (RuntimeException e) {
            // A broken file or query must not take the Media app's list down; it shows its own
            // placeholder instead.
            Log.e(TAG, "Cover for " + uri + " failed", e);
            throw new FileNotFoundException(uri + ": " + e);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        if (file == null) throw new FileNotFoundException(uri.toString());
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private static long parseId(Uri uri, String id) throws FileNotFoundException {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new FileNotFoundException(uri.toString());
        }
    }

    /** The album's real art, else a generated cover; null for an album that is gone. */
    private File albumCover(long albumId) throws FileNotFoundException {
        final File real = realArt(albumId);
        if (real != null) return real;
        final String[] names = library().albumNames(albumId);
        if (names == null) return null;
        final File file = cacheFile(GENERATED_PREFIX + albumId + "_"
                + Integer.toHexString((names[0] + '\u0000' + names[1]).hashCode()));
        if (!file.exists()) write(file, CoverArt.generated(getContext(), names[0], names[1]));
        return file;
    }

    /** The cached real art of an album (embedded or folder cover), or null if it has none. */
    private File realArt(long albumId) throws FileNotFoundException {
        final File file = cacheFile(ALBUM_PREFIX + albumId + ".png");
        if (file.exists()) return file;
        final File none = cacheFile(ALBUM_PREFIX + albumId + ".none");
        if (none.exists()) return null;
        Bitmap art = embeddedArt(albumId);
        if (art == null) art = folderCover(albumId);
        if (art == null) {
            try {
                none.createNewFile();
            } catch (IOException e) {
                Log.w(TAG, "Can't write " + none, e);
            }
            return null;
        }
        write(file, art);
        return file;
    }

    /** Collage of a browse node's album covers; null for a node without a cover of its own. */
    private File nodeCover(String nodeId) throws FileNotFoundException {
        final MusicLibrary library = library();
        final String title = library.nodeTitle(nodeId);
        if (title == null) return null;

        // The first four different albums with real art, in the node's order
        final List<Long> albums = new ArrayList<>();
        final List<File> covers = new ArrayList<>();
        final List<MusicLibrary.Song> songs = library.songs(nodeId);
        for (int i = 0; i < songs.size() && i < NODE_SONGS && covers.size() < 4; ++i) {
            final long albumId = songs.get(i).albumId;
            if (albums.contains(albumId)) continue;
            albums.add(albumId);
            final File art = realArt(albumId);
            if (art != null) covers.add(art);
        }
        if (covers.size() >= 1 && covers.size() < 4) return covers.get(0);

        final String nodeKey = Integer.toHexString(nodeId.hashCode());
        final StringBuilder key = new StringBuilder(title);
        for (File f : covers) key.append('\u0000').append(f.getName());
        final File file = cacheFile(NODE_PREFIX + nodeKey + "_"
                + Integer.toHexString(key.toString().hashCode()) + ".png");
        if (!file.exists()) {
            // Older collages of this node
            final File[] old = getContext().getCacheDir().listFiles(
                    (dir, name) -> name.startsWith(NODE_PREFIX + nodeKey + "_"));
            if (old != null) for (File f : old) f.delete();
            write(file, covers.isEmpty() ? CoverArt.generated(getContext(), title, null)
                    : CoverArt.collage(covers));
        }
        return file;
    }

    /**
     * Cover of a folder on a USB stick: its cover image (cover.jpg, ...), else the art embedded
     * in its first song, else a generated cover with the folder (album) and parent (artist) names.
     */
    private File usbFolderCover(File dir) throws FileNotFoundException {
        final UsbLibrary usb = library().usb();
        if (!usb.onStick(dir) || !dir.isDirectory()) return null;
        final File file = cacheFile(USB_PREFIX + Integer.toHexString(dir.getPath().hashCode())
                + "_" + dir.lastModified() + ".png");
        if (file.exists()) return file;

        Bitmap art = null;
        File best = null;
        final File[] images = dir.listFiles(f -> f.isFile() && Covers.rank(f.getName()) >= 0);
        if (images != null) {
            for (File f : images) {
                if (best == null || Covers.rank(f.getName()) < Covers.rank(best.getName())) best = f;
            }
        }
        if (best != null) art = decodeScaled(best.getPath());
        if (art == null) {
            final File[] songs = UsbLibrary.audioFiles(dir);
            if (songs.length > 0) art = embeddedPicture(songs[0]);
        }
        if (art == null) {
            final File parent = dir.getParentFile();
            final String artist = parent != null && !parent.equals(usb.rootOf(dir))
                    ? parent.getName() : null;
            art = CoverArt.generated(getContext(), dir.getName(), artist);
        }
        write(file, art);
        return file;
    }

    private static Bitmap embeddedPicture(File song) {
        final android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(song.getPath());
            final byte[] picture = r.getEmbeddedPicture();
            if (picture == null) return null;
            final BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(picture, 0, picture.length, bounds);
            final BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sampleSize(bounds);
            return BitmapFactory.decodeByteArray(picture, 0, picture.length, options);
        } catch (RuntimeException e) {
            Log.w(TAG, "No embedded art in " + song + ": " + e.getMessage());
            return null;
        } finally {
            try {
                r.release();
            } catch (IOException | RuntimeException ignored) {
                // Nothing to release.
            }
        }
    }

    private static Bitmap decodeScaled(String path) {
        final BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        final BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize(bounds);
        return BitmapFactory.decodeFile(path, options);
    }

    /** Power of two that keeps the image at least SIZE_PX on both sides. */
    private static int sampleSize(BitmapFactory.Options bounds) {
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= SIZE_PX && bounds.outHeight / (sample * 2) >= SIZE_PX) {
            sample *= 2;
        }
        return sample;
    }

    private MusicLibrary library() {
        return new MusicLibrary(getContext(), new PlaylistStore(getContext()));
    }

    private File cacheFile(String name) {
        return new File(getContext().getCacheDir(), name);
    }

    /** Writes a PNG atomically (concurrent requests for the same cover can't see half a file). */
    private void write(File file, Bitmap bitmap) throws FileNotFoundException {
        File tmp = null;
        try {
            tmp = File.createTempFile(file.getName(), ".tmp", getContext().getCacheDir());
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            if (!tmp.renameTo(file)) throw new IOException("rename to " + file + " failed");
        } catch (IOException e) {
            Log.e(TAG, "Can't write " + file, e);
            if (tmp != null) tmp.delete();
            throw new FileNotFoundException(file + ": " + e);
        }
    }

    private Bitmap embeddedArt(long albumId) {
        final Uri album = ContentUris.withAppendedId(
                Audio.Albums.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), albumId);
        try {
            return getContext().getContentResolver().loadThumbnail(album, new Size(SIZE_PX, SIZE_PX), null);
        } catch (IOException e) {
            return null;  // No embedded art.
        }
    }

    /** The imported cover of the folder of the album's first song, scaled to about SIZE_PX. */
    private Bitmap folderCover(long albumId) {
        String relativePath = null;
        try (Cursor c = getContext().getContentResolver().query(
                Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                new String[] {Audio.Media.RELATIVE_PATH}, Audio.Media.ALBUM_ID + " = ?",
                new String[] {String.valueOf(albumId)}, null)) {
            if (c != null && c.moveToFirst()) relativePath = c.getString(0);
        }
        if (relativePath == null) return null;
        final File cover = Covers.file(getContext(), relativePath);
        if (!cover.exists()) return null;
        final BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(cover.getPath(), bounds);
        final BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (bounds.outWidth / (options.inSampleSize * 2) >= SIZE_PX
                && bounds.outHeight / (options.inSampleSize * 2) >= SIZE_PX) {
            options.inSampleSize *= 2;
        }
        return BitmapFactory.decodeFile(cover.getPath(), options);
    }

    @Override
    public String getType(Uri uri) {
        return "image/png";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}

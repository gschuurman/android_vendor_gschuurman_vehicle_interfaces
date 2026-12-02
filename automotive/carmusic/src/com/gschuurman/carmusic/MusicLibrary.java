package com.gschuurman.carmusic;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.MediaStore.Audio;
import android.support.v4.media.MediaBrowserCompat.MediaItem;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.MediaMetadataCompat;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The music library: audio files in the Driver user's Music folder (primary external volume),
 * read through MediaStore. USB volumes are not part of the library; their music is imported.
 *
 * <p>Media ids: browsable nodes are ROOT, PLAYLISTS, SONGS, ALBUMS, ARTISTS, FOLDERS, the app
 * playlists FAVORITES, PLAYED and RECENT, "album:<id>", "artist:<id>", "playlist:<MediaStore
 * playlist id>" and "folder:<relative path>". A playable song is "<parent id>|<audio id>", so
 * playing it queues the songs of the node it was picked from; "shuffle:<parent id>" plays that
 * node shuffled.
 */
final class MusicLibrary {
    static final String ROOT = "root";
    static final String PLAYLISTS = "playlists";
    static final String FAVORITES = "favorites";
    static final String PLAYED = "played";
    static final String SONGS = "songs";
    static final String ALBUMS = "albums";
    static final String ARTISTS = "artists";
    static final String FOLDERS = "folders";
    static final String RECENT = "recent";
    static final String SHUFFLE = "shuffle:";
    private static final String ALBUM = "album:";
    private static final String PLAYLIST = "playlist:";
    private static final String ARTIST = "artist:";
    private static final String FOLDER = "folder:";
    private static final String SEPARATOR = "|";
    /** Root of the folder view; files are imported below it. */
    static final String MUSIC_DIR = "Music/";
    private static final long RECENT_SECONDS = 30L * 24 * 3600;
    private static final int RECENT_LIMIT = 200;

    // Content style hints for the car Media app: grid for albums/artists, list for songs.
    private static final String CONTENT_STYLE_BROWSABLE =
            "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT";
    private static final String CONTENT_STYLE_PLAYABLE =
            "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT";
    static final int STYLE_LIST = 1, STYLE_GRID = 2;

    private static final Uri AUDIO = Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    private static final Uri ALBUMS_URI = Audio.Albums.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    private static final Uri ARTISTS_URI = Audio.Artists.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    private static final Uri PLAYLISTS_URI =
            Audio.Playlists.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    private static final String[] SONG_COLUMNS = {
            Audio.Media._ID, Audio.Media.TITLE, Audio.Media.ARTIST, Audio.Media.ALBUM,
            Audio.Media.ALBUM_ID, Audio.Media.DURATION, Audio.Media.RELATIVE_PATH,
            Audio.Media.DISPLAY_NAME};
    private static final String MUSIC_ONLY = Audio.Media.IS_MUSIC + " != 0";

    /**
     * A song, with display names (see {@link Names}): artist and album are null when unknown; an
     * untagged song's artist comes from its Artist/Album folder. A library song (MediaStore) has
     * an id; a song played straight from a USB stick has a file instead (id and albumId -1).
     */
    static final class Song {
        final long id;
        final String title, artist, album;
        final long albumId, durationMs;
        /** The file is a copy ("Song (1).mp3") of another one. */
        final boolean copy;
        /** The file on a USB stick, or null for a library song. */
        final File file;

        Song(Cursor c) {
            file = null;
            id = c.getLong(0);
            final String fileName = c.getString(7);
            title = Names.title(c.getString(1), fileName);
            album = Names.known(c.getString(3));
            final String artist = Names.known(c.getString(2));
            this.artist = artist != null ? artist : Names.folderArtist(c.getString(6), album);
            albumId = c.getLong(4);
            durationMs = c.getLong(5);
            copy = Names.isCopy(fileName);
        }

        /** A song on a USB stick, named from its file and folders until its tags are read. */
        Song(File file, String title, String artist, String album, long durationMs) {
            this.file = file;
            id = -1;
            albumId = -1;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.durationMs = durationMs;
            copy = false;
        }

        boolean onUsb() {
            return file != null;
        }

        /** Identity in media ids and the saved queue: the audio id, or "usb:" and the path. */
        String key() {
            return file != null ? UsbLibrary.SONG_KEY + file.getPath() : String.valueOf(id);
        }

        Uri artUri() {
            return file != null ? UsbLibrary.folderArtUri(file.getParentFile()) : MusicLibrary.artUri(albumId);
        }

        String duplicateKey() {
            return Names.duplicateKey(title, artist, album);
        }

        Uri uri() {
            return file != null ? Uri.fromFile(file) : ContentUris.withAppendedId(AUDIO, id);
        }

        MediaMetadataCompat metadata() {
            return new MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, key())
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, album)
                    .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI, artUri().toString())
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, artUri().toString())
                    .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs)
                    .build();
        }
    }

    private final Context mContext;
    private final ContentResolver mResolver;
    private final PlaylistStore mStore;
    private final UsbLibrary mUsb;
    /** Sorts names the way the user's language does (accents, case). */
    private final Collator mCollator;

    MusicLibrary(Context context, PlaylistStore store) {
        mContext = context;
        mResolver = context.getContentResolver();
        mStore = store;
        mCollator = Collator.getInstance(
                context.getResources().getConfiguration().getLocales().get(0));
        mCollator.setStrength(Collator.SECONDARY);
        mUsb = new UsbLibrary(context, mCollator, this);
    }

    static Uri artUri(long albumId) {
        return Uri.parse("content://" + ArtProvider.AUTHORITY + "/album/" + albumId);
    }

    /** Cover of a browsable node (playlist, favorites, ...): a collage of its album covers. */
    static Uri nodeArtUri(String nodeId) {
        return Uri.parse("content://" + ArtProvider.AUTHORITY + "/node/" + Uri.encode(nodeId));
    }

    /** Title of a browsable node, for its generated cover; null if it has none of its own. */
    String nodeTitle(String nodeId) {
        if (FAVORITES.equals(nodeId)) return mContext.getString(R.string.playlist_favorites);
        if (PLAYED.equals(nodeId)) return mContext.getString(R.string.playlist_played);
        if (RECENT.equals(nodeId)) return mContext.getString(R.string.browse_recent);
        if (nodeId.startsWith(PLAYLIST)) {
            try (Cursor c = mResolver.query(PLAYLISTS_URI, new String[] {Audio.Playlists.NAME},
                    Audio.Playlists._ID + " = ?", new String[] {nodeId.substring(PLAYLIST.length())},
                    null)) {
                if (c != null && c.moveToFirst()) return Names.playlist(c.getString(0));
            }
        }
        return null;
    }

    /** Album title and (possibly folder-derived) artist, for a generated cover; null if gone. */
    String[] albumNames(long albumId) {
        try (Cursor c = mResolver.query(AUDIO, SONG_COLUMNS, Audio.Media.ALBUM_ID + " = ?",
                new String[] {String.valueOf(albumId)}, null)) {
            if (c == null || !c.moveToFirst()) return null;
            final Song s = new Song(c);
            return new String[] {s.album != null ? s.album : s.title, s.artist};
        }
    }

    static String songId(String parentId, Song song) {
        return parentId + SEPARATOR + song.key();
    }

    /** Parent node of a playable song id, or null. */
    static String parentOf(String mediaId) {
        final int i = mediaId.indexOf(SEPARATOR);
        return i > 0 ? mediaId.substring(0, i) : null;
    }

    /** Song key (see Song.key) of a playable song id, or null. */
    static String keyOf(String mediaId) {
        final int i = mediaId.indexOf(SEPARATOR);
        return i > 0 && i + 1 < mediaId.length() ? mediaId.substring(i + 1) : null;
    }

    /** Children of a browsable node, for MediaBrowserService.onLoadChildren. */
    List<MediaItem> children(String parentId) {
        final List<MediaItem> items = new ArrayList<>();
        if (ROOT.equals(parentId)) {
            items.add(browsable(PLAYLISTS, mContext.getString(R.string.browse_playlists), STYLE_LIST));
            items.add(browsable(SONGS, mContext.getString(R.string.browse_songs), STYLE_LIST));
            items.add(browsable(ALBUMS, mContext.getString(R.string.browse_albums), STYLE_GRID));
            items.add(browsable(ARTISTS, mContext.getString(R.string.browse_artists), STYLE_LIST));
            items.add(browsable(FOLDERS, mContext.getString(R.string.browse_folders), STYLE_LIST));
        } else if (PLAYLISTS.equals(parentId)) {
            items.add(withArt(browsable(FAVORITES, mContext.getString(R.string.playlist_favorites),
                    STYLE_LIST)));
            items.add(withArt(browsable(PLAYED, mContext.getString(R.string.playlist_played),
                    STYLE_LIST)));
            items.add(withArt(browsable(RECENT, mContext.getString(R.string.browse_recent),
                    STYLE_LIST)));
            final List<MediaItem> playlists = new ArrayList<>();
            try (Cursor c = mResolver.query(PLAYLISTS_URI, new String[] {Audio.Playlists._ID,
                    Audio.Playlists.NAME}, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    playlists.add(withArt(browsable(PLAYLIST + c.getLong(0),
                            Names.playlist(c.getString(1)), STYLE_LIST)));
                }
            }
            playlists.sort(byTitle());
            items.addAll(playlists);
        } else if (ALBUMS.equals(parentId)) {
            final Map<Long, String> folderArtists = albumFolderArtists();
            try (Cursor c = mResolver.query(ALBUMS_URI, new String[] {Audio.Albums._ID,
                    Audio.Albums.ALBUM, Audio.Albums.ARTIST}, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    items.add(albumItem(c.getLong(0), c.getString(1), c.getString(2),
                            folderArtists, null));
                }
            }
            items.sort(byTitle());
        } else if (ARTISTS.equals(parentId)) {
            MediaItem unknown = null;
            try (Cursor c = mResolver.query(ARTISTS_URI, new String[] {Audio.Artists._ID,
                    Audio.Artists.ARTIST, Audio.Artists.NUMBER_OF_TRACKS}, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    final MediaItem item = artistItem(c.getLong(0), c.getString(1), c.getInt(2),
                            null);
                    if (Names.known(c.getString(1)) == null) unknown = item; else items.add(item);
                }
            }
            items.sort(byTitle());
            // Songs without an artist tag last
            if (unknown != null) items.add(unknown);
        } else if (UsbLibrary.isNode(parentId)) {
            mUsb.children(parentId, items);
        } else if (FOLDERS.equals(parentId) || parentId.startsWith(FOLDER)) {
            // Connected USB sticks first, played straight from the stick
            if (FOLDERS.equals(parentId)) mUsb.volumeItems(items);
            final String path = FOLDERS.equals(parentId) ? MUSIC_DIR : parentId.substring(FOLDER.length());
            for (String sub : subfolders(path)) {
                final String name = sub.substring(path.length(), sub.length() - 1);
                items.add(browsable(FOLDER + sub, name, STYLE_LIST));
            }
            addSongs(items, FOLDER + path, songs(FOLDER + path));
        } else {
            addSongs(items, parentId, songs(parentId));
        }
        return items;
    }

    /** Songs of a browsable node (also the play queue for a song picked from it). */
    List<Song> songs(String parentId) {
        if (UsbLibrary.isNode(parentId)) return mUsb.songs(parentId);
        if (FAVORITES.equals(parentId)) return songsById(mStore.favorites());
        if (PLAYED.equals(parentId)) return songsById(mStore.recentlyPlayed());
        if (parentId.startsWith(PLAYLIST)) return playlist(parentId.substring(PLAYLIST.length()));
        String selection = MUSIC_ONLY;
        String[] args = null;
        String order = Audio.Media.TITLE;
        if (parentId.startsWith(ALBUM)) {
            selection += " AND " + Audio.Media.ALBUM_ID + " = ?";
            args = new String[] {parentId.substring(ALBUM.length())};
            order = Audio.Media.DISC_NUMBER + ", " + Audio.Media.TRACK + ", " + Audio.Media.TITLE;
        } else if (parentId.startsWith(ARTIST)) {
            selection += " AND " + Audio.Media.ARTIST_ID + " = ?";
            args = new String[] {parentId.substring(ARTIST.length())};
            order = Audio.Media.ALBUM + ", " + Audio.Media.TRACK;
        } else if (parentId.startsWith(FOLDER)) {
            // Folder contents are files in any audio category (audiobooks, etc. included).
            selection = Audio.Media.RELATIVE_PATH + " = ?";
            args = new String[] {parentId.substring(FOLDER.length())};
            order = Audio.Media.TRACK + ", " + Audio.Media.DISPLAY_NAME;
        } else if (RECENT.equals(parentId)) {
            selection += " AND " + Audio.Media.DATE_ADDED + " > ?";
            args = new String[] {String.valueOf(System.currentTimeMillis() / 1000 - RECENT_SECONDS)};
            return query(selection, args, Audio.Media.DATE_ADDED + " DESC", RECENT_LIMIT);
        } else if (!SONGS.equals(parentId)) {
            return new ArrayList<>();
        }
        final List<Song> songs = query(selection, args, order);
        if (SONGS.equals(parentId)) songs.sort((a, b) -> mCollator.compare(a.title, b.title));
        return songs;
    }

    private static final String GROUP_TITLE = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT";
    private static final int SEARCH_LIMIT = 50;

    /**
     * Search results for the Media app, grouped: artists, albums and playlists matching the query
     * (browsable), then the matching songs. Every word of the query has to occur in one of the
     * searched fields (case-insensitive), so "daft discovery" finds the album.
     */
    List<MediaItem> searchItems(String query) {
        final List<MediaItem> items = new ArrayList<>();
        final String[] words = words(query);
        if (words.length == 0) return items;

        final String artistGroup = mContext.getString(R.string.browse_artists);
        try (Cursor c = query(ARTISTS_URI, new String[] {Audio.Artists._ID,
                Audio.Artists.ARTIST, Audio.Artists.NUMBER_OF_TRACKS},
                allWords(words.length, Audio.Artists.ARTIST), likeArgs(words, 1),
                Audio.Artists.ARTIST, SEARCH_LIMIT)) {
            while (c != null && c.moveToNext()) {
                items.add(artistItem(c.getLong(0), c.getString(1), c.getInt(2), artistGroup));
            }
        }
        final String albumGroup = mContext.getString(R.string.browse_albums);
        final Map<Long, String> folderArtists = albumFolderArtists();
        try (Cursor c = query(ALBUMS_URI, new String[] {Audio.Albums._ID,
                Audio.Albums.ALBUM, Audio.Albums.ARTIST},
                allWords(words.length, Audio.Albums.ALBUM, Audio.Albums.ARTIST), likeArgs(words, 2),
                Audio.Albums.ALBUM, SEARCH_LIMIT)) {
            while (c != null && c.moveToNext()) {
                items.add(albumItem(c.getLong(0), c.getString(1), c.getString(2), folderArtists,
                        albumGroup));
            }
        }
        final String playlistGroup = mContext.getString(R.string.browse_playlists);
        try (Cursor c = query(PLAYLISTS_URI, new String[] {Audio.Playlists._ID,
                Audio.Playlists.NAME}, allWords(words.length, Audio.Playlists.NAME),
                likeArgs(words, 1), Audio.Playlists.NAME, SEARCH_LIMIT)) {
            while (c != null && c.moveToNext()) {
                items.add(new MediaItem(new MediaDescriptionCompat.Builder()
                        .setMediaId(PLAYLIST + c.getLong(0))
                        .setTitle(Names.playlist(c.getString(1)))
                        .setIconUri(nodeArtUri(PLAYLIST + c.getLong(0)))
                        .setExtras(group(playlistGroup))
                        .build(), MediaItem.FLAG_BROWSABLE));
            }
        }
        final String songGroup = mContext.getString(R.string.browse_songs);
        final String parent = "search:" + query;
        for (Song song : search(query)) {
            items.add(new MediaItem(new MediaDescriptionCompat.Builder()
                    .setMediaId(songId(parent, song))
                    .setTitle(song.title).setSubtitle(song.artist).setDescription(song.album)
                    .setIconUri(artUri(song.albumId))
                    .setExtras(group(songGroup))
                    .build(), MediaItem.FLAG_PLAYABLE));
        }
        return items;
    }

    /**
     * Songs matching every word of 'query' in title, artist, album or folder (untagged music is
     * found by its folder names); also the queue of a picked hit.
     */
    List<Song> search(String query) {
        final String[] words = words(query);
        if (words.length == 0) return new ArrayList<>();
        return query(MUSIC_ONLY + " AND " + allWords(words.length, Audio.Media.TITLE,
                Audio.Media.ARTIST, Audio.Media.ALBUM, Audio.Media.RELATIVE_PATH), likeArgs(words, 4),
                Audio.Media.ARTIST + ", " + Audio.Media.ALBUM + ", " + Audio.Media.TRACK,
                SEARCH_LIMIT * 4);
    }

    private static String[] words(String query) {
        final String q = query == null ? "" : query.trim().replace("%", "").replace("_", " ");
        return q.isEmpty() ? new String[0] : q.split("\\s+");
    }

    /** "(f1 LIKE ? OR f2 LIKE ?) AND ..." with one group per word. */
    private static String allWords(int words, String... fields) {
        final StringBuilder sb = new StringBuilder();
        for (int w = 0; w < words; ++w) {
            if (w > 0) sb.append(" AND ");
            sb.append('(');
            for (int f = 0; f < fields.length; ++f) {
                if (f > 0) sb.append(" OR ");
                sb.append(fields[f]).append(" LIKE ?");
            }
            sb.append(')');
        }
        return sb.toString();
    }

    private static String[] likeArgs(String[] words, int fields) {
        final String[] args = new String[words.length * fields];
        for (int w = 0; w < words.length; ++w) {
            for (int f = 0; f < fields; ++f) args[w * fields + f] = "%" + words[w] + "%";
        }
        return args;
    }

    private static Bundle group(String title) {
        final Bundle extras = new Bundle();
        extras.putString(GROUP_TITLE, title);
        return extras;
    }

    UsbLibrary usb() {
        return mUsb;
    }

    /**
     * Songs by key (see Song.key), in the given order: library songs by id, USB songs by path.
     * Keys of songs that are gone (deleted, stick not there) are dropped.
     */
    List<Song> songsByKey(List<String> keys) {
        final List<Long> ids = new ArrayList<>();
        for (String key : keys) {
            if (UsbLibrary.isSongKey(key)) continue;
            try {
                ids.add(Long.parseLong(key.trim()));
            } catch (NumberFormatException ignored) {
                // Not a song key.
            }
        }
        final Map<String, Song> found = new HashMap<>();
        for (Song s : songsById(ids)) found.put(s.key(), s);
        final List<Song> songs = new ArrayList<>();
        for (String key : keys) {
            final Song s = UsbLibrary.isSongKey(key) ? mUsb.song(key) : found.get(key.trim());
            if (s != null) songs.add(s);
        }
        return songs;
    }

    /** Looks up songs by audio id, in the given order; ids no longer in the library are dropped. */
    List<Song> songsById(List<Long> ids) {
        final List<Song> songs = new ArrayList<>();
        if (ids.isEmpty()) return songs;
        final java.util.Map<Long, Song> found = new java.util.HashMap<>();
        // In chunks, to stay below SQLite's bound-parameter limit.
        for (int from = 0; from < ids.size(); from += 500) {
            final List<Long> chunk = ids.subList(from, Math.min(ids.size(), from + 500));
            final StringBuilder in = new StringBuilder();
            final String[] args = new String[chunk.size()];
            for (int i = 0; i < chunk.size(); ++i) {
                in.append(i == 0 ? "?" : ",?");
                args[i] = String.valueOf(chunk.get(i));
            }
            // Not merged: the ids were picked (queue, favorites, playlist entries)
            for (Song s : query(Audio.Media._ID + " IN (" + in + ")", args, null, 0, false)) {
                found.put(s.id, s);
            }
        }
        for (long id : ids) {
            final Song s = found.get(id);
            if (s != null) songs.add(s);
        }
        return songs;
    }

    /** Members of a MediaStore playlist (M3U/PLS file in the Music folder), in play order. */
    private List<Song> playlist(String playlistId) {
        final List<Long> ids = new ArrayList<>();
        try {
            final Uri members = Audio.Playlists.Members.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY, Long.parseLong(playlistId));
            try (Cursor c = mResolver.query(members, new String[] {Audio.Playlists.Members.AUDIO_ID},
                    null, null, Audio.Playlists.Members.PLAY_ORDER)) {
                while (c != null && c.moveToNext()) ids.add(c.getLong(0));
            }
        } catch (NumberFormatException e) {
            // Not a playlist id.
        }
        return songsById(ids);
    }

    private List<Song> query(String selection, String[] args, String order) {
        return query(selection, args, order, 0, true);
    }

    private List<Song> query(String selection, String[] args, String order, int limit) {
        return query(selection, args, order, limit, true);
    }

    /**
     * Songs matching a selection, in the given order, with duplicates merged: of the same
     * recording imported twice ("Song.mp3" and "Song (1).mp3") only one is listed, at the place
     * of the first (see {@link #better}).
     */
    private List<Song> query(String selection, String[] args, String order, int limit,
            boolean merge) {
        final List<Song> songs = new ArrayList<>();
        final Map<String, Integer> byKey = new HashMap<>();
        try (Cursor c = query(AUDIO, SONG_COLUMNS, selection, args, order, limit)) {
            while (c != null && c.moveToNext()) {
                final Song song = new Song(c);
                final Integer seen = merge ? byKey.get(song.duplicateKey()) : null;
                if (seen == null || !Names.sameLength(songs.get(seen).durationMs, song.durationMs)) {
                    byKey.putIfAbsent(song.duplicateKey(), songs.size());
                    songs.add(song);
                } else if (better(song, songs.get(seen))) {
                    songs.set(seen, song);
                }
            }
        }
        return songs;
    }

    /** ContentResolver query with an optional row limit (MediaProvider rejects "LIMIT" in the order). */
    private Cursor query(Uri uri, String[] projection, String selection, String[] args, String order,
            int limit) {
        final Bundle q = new Bundle();
        if (selection != null) q.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection);
        if (args != null) q.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args);
        if (order != null) q.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order);
        if (limit > 0) q.putInt(ContentResolver.QUERY_ARG_LIMIT, limit);
        return mResolver.query(uri, projection, q, null);
    }

    /** Of two copies of a song: one with a known length (scanned fine), else the original. */
    private static boolean better(Song a, Song b) {
        if ((a.durationMs > 0) != (b.durationMs > 0)) return a.durationMs > 0;
        return b.copy && !a.copy;
    }

    /** Direct subfolders of 'path' (e.g. "Music/") that contain audio, as relative paths. */
    private List<String> subfolders(String path) {
        final TreeSet<String> result = new TreeSet<>(mCollator);
        try (Cursor c = mResolver.query(AUDIO, new String[] {Audio.Media.RELATIVE_PATH},
                Audio.Media.RELATIVE_PATH + " LIKE ? AND " + Audio.Media.RELATIVE_PATH + " != ?",
                new String[] {path.replace("%", "") + "%", path}, null)) {
            while (c != null && c.moveToNext()) {
                final String rel = c.getString(0);
                final int slash = rel.indexOf('/', path.length());
                if (slash > 0) result.add(rel.substring(0, slash + 1));
            }
        }
        return new ArrayList<>(result);
    }

    void addSongs(List<MediaItem> items, String parentId, List<Song> songs) {
        // "Shuffle" plays the whole node in random order; "Shuffle all" for the library.
        if (songs.size() > 1) {
            items.add(new MediaItem(new MediaDescriptionCompat.Builder()
                    .setMediaId(SHUFFLE + parentId)
                    .setTitle(mContext.getString(SONGS.equals(parentId) ? R.string.shuffle_all
                            : R.string.shuffle))
                    .setSubtitle(mContext.getResources().getQuantityString(
                            R.plurals.song_count, songs.size(), songs.size()))
                    // By name: the Media app's UriUtils can't resolve numeric resource ids.
                    .setIconUri(Uri.parse("android.resource://" + mContext.getPackageName()
                            + "/drawable/ic_shuffle_on"))
                    .build(), MediaItem.FLAG_PLAYABLE));
        }
        for (Song s : songs) {
            items.add(new MediaItem(new MediaDescriptionCompat.Builder()
                    .setMediaId(songId(parentId, s))
                    .setTitle(s.title)
                    .setSubtitle(s.artist)
                    .setDescription(s.album)
                    .setIconUri(s.artUri())
                    .build(), MediaItem.FLAG_PLAYABLE));
        }
    }

    private MediaItem albumItem(long id, String album, String artist,
            Map<Long, String> folderArtists, String group) {
        String subtitle = Names.known(artist);
        if (subtitle == null) subtitle = folderArtists.get(id);
        final String title = Names.known(album);
        return new MediaItem(new MediaDescriptionCompat.Builder()
                .setMediaId(ALBUM + id)
                .setTitle(title != null ? title : mContext.getString(R.string.unknown_album))
                .setSubtitle(subtitle)
                .setIconUri(artUri(id))
                .setExtras(group != null ? group(group) : null)
                .build(), MediaItem.FLAG_BROWSABLE);
    }

    private MediaItem artistItem(long id, String artist, int songs, String group) {
        final String name = Names.known(artist);
        return new MediaItem(new MediaDescriptionCompat.Builder()
                .setMediaId(ARTIST + id)
                .setTitle(name != null ? name : mContext.getString(R.string.unknown_artist))
                .setSubtitle(mContext.getResources().getQuantityString(
                        R.plurals.song_count, songs, songs))
                .setExtras(group != null ? group(group) : null)
                .build(), MediaItem.FLAG_BROWSABLE);
    }

    /** Artist from the Artist/Album folder of each album's songs, for untagged albums. */
    private Map<Long, String> albumFolderArtists() {
        final Map<Long, String> artists = new HashMap<>();
        try (Cursor c = mResolver.query(AUDIO, new String[] {Audio.Media.ALBUM_ID,
                Audio.Media.ALBUM, Audio.Media.RELATIVE_PATH}, MUSIC_ONLY, null, null)) {
            while (c != null && c.moveToNext()) {
                if (artists.containsKey(c.getLong(0))) continue;
                final String artist = Names.folderArtist(c.getString(2), Names.known(c.getString(1)));
                if (artist != null) artists.put(c.getLong(0), artist);
            }
        }
        return artists;
    }

    /** Sorts browse items by title in the user's language. */
    private Comparator<MediaItem> byTitle() {
        return (a, b) -> mCollator.compare(String.valueOf(a.getDescription().getTitle()),
                String.valueOf(b.getDescription().getTitle()));
    }

    /** The item with its node cover (collage of its albums). */
    private static MediaItem withArt(MediaItem item) {
        final MediaDescriptionCompat d = item.getDescription();
        return new MediaItem(new MediaDescriptionCompat.Builder()
                .setMediaId(d.getMediaId()).setTitle(d.getTitle()).setExtras(d.getExtras())
                .setIconUri(nodeArtUri(d.getMediaId()))
                .build(), item.getFlags());
    }

    static MediaItem browsable(String id, String title, int childStyle) {
        return new MediaItem(new MediaDescriptionCompat.Builder()
                .setMediaId(id).setTitle(title).setExtras(browsableExtras(childStyle)).build(),
                MediaItem.FLAG_BROWSABLE);
    }

    /** Content style extras of a browsable item whose children are shown in childStyle. */
    static Bundle browsableExtras(int childStyle) {
        final Bundle extras = new Bundle();
        extras.putInt(CONTENT_STYLE_BROWSABLE, childStyle);
        extras.putInt(CONTENT_STYLE_PLAYABLE, STYLE_LIST);
        return extras;
    }
}

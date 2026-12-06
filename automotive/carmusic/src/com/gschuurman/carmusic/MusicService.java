package com.gschuurman.carmusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.support.v4.media.MediaBrowserCompat.MediaItem;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.media.MediaBrowserServiceCompat;
import androidx.media.app.NotificationCompat.MediaStyle;

import java.util.ArrayList;
import java.util.List;

/**
 * The car media source: browse tree and search from MusicLibrary, playback through Playback. The
 * queue and position are saved, so the last song is ready to resume after a reboot.
 */
public final class MusicService extends MediaBrowserServiceCompat implements Playback.Listener {
    private static final String TAG = "CarMusic";
    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION_ID = 1;
    private static final int USB_REMOVED_ID = 5;
    private static final String PREFS = "playback";
    private static final String KEY_QUEUE = "queue", KEY_INDEX = "index", KEY_POSITION = "position",
            KEY_SHUFFLE = "shuffle", KEY_REPEAT = "repeat", KEY_CURRENT_KEY = "current_key";
    /** Larger queues are trimmed around the current song (binder transaction size). */
    private static final int MAX_QUEUE = 500;
    private static final long ACTIONS = PlaybackStateCompat.ACTION_PLAY
            | PlaybackStateCompat.ACTION_PAUSE | PlaybackStateCompat.ACTION_PLAY_PAUSE
            | PlaybackStateCompat.ACTION_STOP | PlaybackStateCompat.ACTION_SEEK_TO
            | PlaybackStateCompat.ACTION_SKIP_TO_NEXT | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
            | PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM
            | PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID
            | PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH
            | PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE
            | PlaybackStateCompat.ACTION_SET_REPEAT_MODE;

    // Custom actions in Now Playing (shown in this order).
    private static final String ACTION_SHUFFLE = "shuffle";
    private static final String ACTION_REPEAT = "repeat";
    private static final String ACTION_FAVORITE = "favorite";

    private MusicLibrary mLibrary;
    private PlaylistStore mStore;
    private Playback mPlayback;
    private MediaSessionCompat mSession;
    private Handler mWorker;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private boolean mForeground;
    /** Shown in the Media app: why playback stopped (fatal) or skipped a song; null if none. */
    private String mError;
    private boolean mErrorFatal;

    @Override
    public void onCreate() {
        super.onCreate();
        mStore = new PlaylistStore(this);
        mLibrary = new MusicLibrary(this, mStore);
        mPlayback = new Playback(this, this);
        final HandlerThread thread = new HandlerThread("CarMusicLibrary");
        thread.start();
        mWorker = new Handler(thread.getLooper());

        mSession = new MediaSessionCompat(this, "CarMusic");
        mSession.setCallback(new SessionCallback());
        mSession.setSessionActivity(PendingIntent.getActivity(this, 0,
                new Intent(this, ImportActivity.class), PendingIntent.FLAG_IMMUTABLE));
        setSessionToken(mSession.getSessionToken());
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                CHANNEL, getString(R.string.channel_playback), NotificationManager.IMPORTANCE_LOW));
        updateState();
        restore();
        CoverFetchJob.schedule(this, false);

        // USB sticks: update Folders, and stop playing from a stick that is pulled out.
        final IntentFilter usb = new IntentFilter();
        usb.addAction(Intent.ACTION_MEDIA_MOUNTED);
        usb.addAction(Intent.ACTION_MEDIA_EJECT);
        usb.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        usb.addAction(Intent.ACTION_MEDIA_REMOVED);
        usb.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
        usb.addDataScheme("file");
        registerReceiver(mUsbReceiver, usb, RECEIVER_NOT_EXPORTED);
    }

    private final BroadcastReceiver mUsbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!Intent.ACTION_MEDIA_MOUNTED.equals(intent.getAction())
                    && intent.getData() != null && intent.getData().getPath() != null) {
                stickRemoved(intent.getData().getPath());
            }
            notifyChildrenChanged(MusicLibrary.FOLDERS);
            if (Intent.ACTION_MEDIA_MOUNTED.equals(intent.getAction())) {
                // The stick's files may not be readable yet; list again a moment later
                mMain.postDelayed(() -> notifyChildrenChanged(MusicLibrary.FOLDERS), 3000);
            }
        }
    };

    /** Drops the songs of a removed stick from the queue; stops if one was playing. */
    private void stickRemoved(String root) {
        final List<MusicLibrary.Song> queue = mPlayback.queue();
        final MusicLibrary.Song current = mPlayback.current();
        final List<MusicLibrary.Song> kept = new ArrayList<>();
        for (MusicLibrary.Song s : queue) {
            if (s.file == null || !s.file.getPath().startsWith(root + "/")) kept.add(s);
        }
        if (kept.size() == queue.size()) return;
        Log.i(TAG, "USB stick " + root + " removed: " + (queue.size() - kept.size())
                + " songs leave the queue");
        final boolean wasCurrent = current != null && !kept.contains(current);
        if (wasCurrent) mPlayback.stop();
        int index = current != null ? Math.max(0, kept.indexOf(current)) : 0;
        mPlayback.setQueue(kept, Math.min(index, Math.max(0, kept.size() - 1)),
                wasCurrent ? 0 : mPlayback.positionMs(), !wasCurrent && mPlayback.isPlaying());
        if (wasCurrent) {
            setError(getString(R.string.error_usb_removed), true);
            // The Media app may not show the session error: don't leave the old title in the
            // mini player, and say it in a notification too.
            final MusicLibrary.Song now = mPlayback.current();
            mSession.setMetadata(now != null ? now.metadata() : null);
            getSystemService(NotificationManager.class).notify(USB_REMOVED_ID,
                    new NotificationCompat.Builder(this, CHANNEL)
                            .setSmallIcon(R.drawable.ic_music)
                            .setContentTitle(getString(R.string.error_usb_removed))
                            .setAutoCancel(true)
                            .setTimeoutAfter(15000)
                            .build());
        }
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(mUsbReceiver);
        save();
        mPlayback.stop();
        mSession.release();
        mWorker.getLooper().quitSafely();
        super.onDestroy();
    }

    @Override
    public BrowserRoot onGetRoot(String clientPackageName, int clientUid, Bundle rootHints) {
        final Bundle extras = new Bundle();
        extras.putBoolean("android.media.browse.SEARCH_SUPPORTED", true);
        // Browse action "Import" on USB sticks, folders and playlists
        final Bundle importAction = new Bundle();
        importAction.putString(KEY_ACTION_ID, UsbLibrary.ACTION_IMPORT);
        importAction.putString(KEY_ACTION_LABEL, getString(R.string.action_import));
        importAction.putString(KEY_ACTION_ICON_URI,
                "android.resource://" + getPackageName() + "/drawable/ic_import");
        final ArrayList<Bundle> actions = new ArrayList<>();
        actions.add(importAction);
        extras.putParcelableArrayList(KEY_ACTION_ROOT_LIST, actions);
        return new BrowserRoot(MusicLibrary.ROOT, extras);
    }

    private static final String KEY_ACTION_ROOT_LIST =
            "androidx.media.utils.extras.CUSTOM_BROWSER_ACTION_ROOT_LIST";
    private static final String KEY_ACTION_ID = "androidx.media.utils.extras.KEY_CUSTOM_BROWSER_ACTION_ID";
    private static final String KEY_ACTION_LABEL =
            "androidx.media.utils.extras.KEY_CUSTOM_BROWSER_ACTION_LABEL";
    private static final String KEY_ACTION_ICON_URI =
            "androidx.media.utils.extras.KEY_CUSTOM_BROWSER_ACTION_ICON_URI";
    private static final String KEY_ACTION_MEDIA_ITEM_ID =
            "androidx.media.utils.extras.KEY_CUSTOM_BROWSER_ACTION_MEDIA_ITEM_ID";
    private static final String KEY_ACTION_RESULT_MESSAGE =
            "androidx.media.utils.extras.KEY_CUSTOM_BROWSER_ACTION_RESULT_MESSAGE";

    /** Browse actions: "Import" on a USB stick, folder or playlist. */
    @Override
    public void onCustomAction(String action, Bundle extras, Result<Bundle> result) {
        final String itemId = extras == null ? null : extras.getString(KEY_ACTION_MEDIA_ITEM_ID);
        if (!UsbLibrary.ACTION_IMPORT.equals(action) || itemId == null) {
            Log.w(TAG, "Unknown browse action " + action + " on " + itemId);
            result.sendError(null);
            return;
        }
        result.detach();
        mWorker.post(() -> {
            final Bundle reply = new Bundle();
            final UsbLibrary.Selection selection = mLibrary.usb().selection(itemId);
            if (selection == null) {
                reply.putString(KEY_ACTION_RESULT_MESSAGE, getString(R.string.error_usb_gone));
            } else {
                final int songs = UsbMusic.audioCount(UsbMusic.select(
                        UsbMusic.scan(selection.root), selection.root, selection.target));
                final ArrayList<String> targets = new ArrayList<>();
                targets.add(selection.target.getPath());
                try {
                    ImportService.start(this, selection.root, selection.name, targets);
                    reply.putString(KEY_ACTION_RESULT_MESSAGE, getResources().getQuantityString(
                            R.plurals.import_started, songs, selection.name, songs));
                } catch (RuntimeException e) {
                    // E.g. not allowed to start a foreground service right now
                    Log.e(TAG, "Can't start the import of " + selection.target, e);
                    reply.putString(KEY_ACTION_RESULT_MESSAGE, getString(R.string.import_failed_start));
                }
            }
            mMain.post(() -> result.sendResult(reply));
        });
    }

    @Override
    public void onLoadChildren(String parentId, Result<List<MediaItem>> result) {
        result.detach();
        mWorker.post(() -> {
            // A broken node must not take the service (and the music playing) down: log it,
            // and null makes the Media app show its "can't load" message.
            List<MediaItem> items;
            try {
                items = mLibrary.children(parentId);
            } catch (RuntimeException e) {
                Log.e(TAG, "Can't load the children of " + parentId, e);
                items = null;
            }
            result.sendResult(items);
        });
    }

    @Override
    public void onSearch(String query, Bundle extras, Result<List<MediaItem>> result) {
        result.detach();
        mWorker.post(() -> {
            List<MediaItem> items;
            try {
                items = mLibrary.searchItems(query);
            } catch (RuntimeException e) {
                Log.e(TAG, "Search for \"" + query + "\" failed", e);
                items = null;
            }
            result.sendResult(items);
        });
    }

    /** Loads a queue on the worker thread and starts it on the main thread. */
    private void playQueue(QueueLoader loader, boolean shuffle, String emptyMessage) {
        mWorker.post(() -> {
            final List<MusicLibrary.Song> songs = new ArrayList<>();
            int index;
            try {
                index = loader.load(songs);
            } catch (RuntimeException e) {
                Log.e(TAG, "Loading the queue failed", e);
                mMain.post(() -> setError(getString(R.string.error_library), true));
                return;
            }
            final int start = index;
            mMain.post(() -> {
                if (songs.isEmpty()) {
                    setError(emptyMessage, true);
                    return;
                }
                clearError();
                mPlayback.setShuffle(shuffle || mPlayback.shuffle());
                mPlayback.setQueue(songs, Math.max(0, start), 0, true);
            });
        });
    }

    private void setError(String message, boolean fatal) {
        mError = message;
        mErrorFatal = fatal;
        updateState();
    }

    private void clearError() {
        if (mError == null) return;
        mError = null;
        updateState();
    }

    private interface QueueLoader {
        /** Fills 'songs' and returns the index to start at. */
        int load(List<MusicLibrary.Song> songs);
    }

    private final class SessionCallback extends MediaSessionCompat.Callback {
        @Override
        public void onPlay() {
            if (mPlayback.current() == null) {
                playQueue(songs -> {
                    songs.addAll(mLibrary.songs(MusicLibrary.SONGS));
                    return 0;
                }, true, getString(R.string.error_no_music));
            } else {
                clearError();
                mPlayback.play();
            }
        }

        @Override
        public void onPause() {
            mPlayback.pause();
        }

        @Override
        public void onStop() {
            mPlayback.stop();
        }

        @Override
        public void onSkipToNext() {
            mPlayback.next();
        }

        @Override
        public void onSkipToPrevious() {
            mPlayback.previous();
        }

        @Override
        public void onSeekTo(long pos) {
            mPlayback.seekTo(pos);
        }

        @Override
        public void onSkipToQueueItem(long id) {
            mPlayback.skipToQueueIndex((int) id);
        }

        @Override
        public void onSetShuffleMode(int mode) {
            mPlayback.setShuffle(mode != PlaybackStateCompat.SHUFFLE_MODE_NONE);
        }

        @Override
        public void onSetRepeatMode(int mode) {
            mPlayback.setRepeat(mode == PlaybackStateCompat.REPEAT_MODE_ONE ? Playback.Repeat.ONE
                    : mode == PlaybackStateCompat.REPEAT_MODE_NONE ? Playback.Repeat.OFF
                    : Playback.Repeat.ALL);
        }

        @Override
        public void onPlayFromMediaId(String mediaId, Bundle extras) {
            if (mediaId.startsWith(MusicLibrary.SHUFFLE)) {
                // Shuffle a whole node, starting at a random song.
                final String node = mediaId.substring(MusicLibrary.SHUFFLE.length());
                playQueue(songs -> {
                    songs.addAll(mLibrary.songs(node));
                    return (int) (Math.random() * songs.size());
                }, true, getString(R.string.error_empty));
                return;
            }
            final String parent = MusicLibrary.parentOf(mediaId);
            final String key = MusicLibrary.keyOf(mediaId);
            if (parent == null || key == null) {
                Log.w(TAG, "Not a song: " + mediaId);
                return;
            }
            playQueue(songs -> {
                songs.addAll(parent.startsWith("search:")
                        ? mLibrary.search(parent.substring("search:".length()))
                        : mLibrary.songs(parent));
                for (int i = 0; i < songs.size(); ++i) {
                    if (songs.get(i).key().equals(key)) return i;
                }
                return 0;
            }, false, getString(R.string.error_gone));
        }

        @Override
        public void onCustomAction(String action, Bundle extras) {
            if (ACTION_SHUFFLE.equals(action)) {
                mPlayback.setShuffle(!mPlayback.shuffle());
            } else if (ACTION_REPEAT.equals(action)) {
                mPlayback.setRepeat(Playback.Repeat.values()[
                        (mPlayback.repeat().ordinal() + 1) % Playback.Repeat.values().length]);
            } else if (ACTION_FAVORITE.equals(action)) {
                final MusicLibrary.Song song = mPlayback.current();
                if (song == null || song.onUsb()) return;
                mWorker.post(() -> {
                    mStore.toggleFavorite(song.id);
                    mMain.post(() -> {
                        updateState();
                        notifyChildrenChanged(MusicLibrary.FAVORITES);
                    });
                });
            }
        }

        @Override
        public void onPlayFromSearch(String query, Bundle extras) {
            // An empty query ("play music") shuffles the library.
            playQueue(songs -> {
                songs.addAll(TextUtils.isEmpty(query) ? mLibrary.songs(MusicLibrary.SONGS)
                        : mLibrary.search(query));
                return 0;
            }, TextUtils.isEmpty(query), TextUtils.isEmpty(query)
                    ? getString(R.string.error_no_music)
                    : getString(R.string.error_no_match, query));
        }
    }

    // Playback.Listener

    @Override
    public void onSongChanged(MusicLibrary.Song song) {
        if (mError != null) {
            mError = null;  // updateState() follows
        }
        mSession.setMetadata(song.metadata());
        publishQueue();
        save();
        if (song.onUsb()) {
            // Named from the file until its tags are read
            mWorker.post(() -> {
                final MusicLibrary.Song tagged = UsbLibrary.withTags(song);
                mMain.post(() -> {
                    if (tagged != song && mPlayback.current() == song) {
                        mSession.setMetadata(tagged.metadata());
                    }
                });
            });
        } else if (mPlayback.isPlaying()) {
            mWorker.post(() -> {
                mStore.played(song.id);
                mMain.post(() -> notifyChildrenChanged(MusicLibrary.PLAYED));
            });
        }
    }

    @Override
    public void onStateChanged() {
        updateState();
    }

    @Override
    public void onError(MusicLibrary.Song song, boolean fatal) {
        setError(getString(R.string.error_cant_play, song.title), fatal);
    }

    private void publishQueue() {
        final List<MusicLibrary.Song> queue = mPlayback.queue();
        final int current = mPlayback.currentIndex();
        final int from = Math.max(0, Math.min(current - MAX_QUEUE / 2, queue.size() - MAX_QUEUE));
        final List<MediaSessionCompat.QueueItem> items = new ArrayList<>();
        for (int i = from; i < Math.min(queue.size(), from + MAX_QUEUE); ++i) {
            final MusicLibrary.Song s = queue.get(i);
            items.add(new MediaSessionCompat.QueueItem(new MediaDescriptionCompat.Builder()
                    .setMediaId(s.key()).setTitle(s.title).setSubtitle(s.artist)
                    .setIconUri(s.artUri()).build(), i));
        }
        mSession.setQueue(items);
        mSession.setQueueTitle(getString(R.string.queue_title));
    }

    private void updateState() {
        final boolean playing = mPlayback.isPlaying();
        final MusicLibrary.Song song = mPlayback.current();
        final boolean favorite = song != null && !song.onUsb() && mStore.isFavorite(song.id);
        final Playback.Repeat repeat = mPlayback.repeat();
        final PlaybackStateCompat.Builder state = new PlaybackStateCompat.Builder();
        if (mError != null) {
            // Fatal: STATE_ERROR, the Media app shows the message instead of Now Playing's
            // controls. Not fatal (a song was skipped): shown next to the playing state.
            state.setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR, mError);
        }
        state
                .setActions(ACTIONS)
                .addCustomAction(ACTION_SHUFFLE, getString(mPlayback.shuffle()
                                ? R.string.action_shuffle_on : R.string.action_shuffle_off),
                        mPlayback.shuffle() ? R.drawable.ic_shuffle_on : R.drawable.ic_shuffle_off)
                .addCustomAction(ACTION_REPEAT, getString(repeat == Playback.Repeat.ONE
                                ? R.string.action_repeat_one : repeat == Playback.Repeat.ALL
                                ? R.string.action_repeat_all : R.string.action_repeat_off),
                        repeat == Playback.Repeat.ONE ? R.drawable.ic_repeat_one
                                : repeat == Playback.Repeat.ALL ? R.drawable.ic_repeat_on
                                : R.drawable.ic_repeat_off);
        // Favorites are library songs; not offered for a song played from a USB stick
        if (song == null || !song.onUsb()) {
            state.addCustomAction(ACTION_FAVORITE, getString(favorite
                            ? R.string.action_unfavorite : R.string.action_favorite),
                    favorite ? R.drawable.ic_favorite_on : R.drawable.ic_favorite_off);
        }
        mSession.setPlaybackState(state
                .setState(mError != null && mErrorFatal ? PlaybackStateCompat.STATE_ERROR
                        : song == null ? PlaybackStateCompat.STATE_NONE
                        : playing ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED,
                        mPlayback.positionMs(), playing ? 1f : 0f)
                .setActiveQueueItemId(Math.max(0, mPlayback.currentIndex()))
                .build());
        mSession.setShuffleMode(mPlayback.shuffle() ? PlaybackStateCompat.SHUFFLE_MODE_ALL
                : PlaybackStateCompat.SHUFFLE_MODE_NONE);
        mSession.setRepeatMode(mPlayback.repeat() == Playback.Repeat.ONE
                ? PlaybackStateCompat.REPEAT_MODE_ONE
                : mPlayback.repeat() == Playback.Repeat.ALL ? PlaybackStateCompat.REPEAT_MODE_ALL
                : PlaybackStateCompat.REPEAT_MODE_NONE);
        mSession.setActive(song != null || mError != null);
        updateForeground(playing, song);
        if (!playing) save();
    }

    /** Foreground with a media notification while playing, so playback outlives the UI. */
    private void updateForeground(boolean playing, MusicLibrary.Song song) {
        if (playing && song != null) {
            final Notification n = new NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_music)
                    .setContentTitle(song.title)
                    .setContentText(song.artist)
                    .setStyle(new MediaStyle().setMediaSession(mSession.getSessionToken()))
                    .setOngoing(true)
                    .build();
            if (!mForeground) {
                startForegroundService(new Intent(this, MusicService.class));
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                mForeground = true;
            } else {
                getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, n);
            }
        } else if (mForeground) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            mForeground = false;
        }
    }

    private void save() {
        final List<MusicLibrary.Song> queue = mPlayback.queue();
        if (queue.isEmpty()) return;
        final List<String> ids = new ArrayList<>();
        final int current = mPlayback.currentIndex();
        final int from = Math.max(0, Math.min(current - MAX_QUEUE / 2, queue.size() - MAX_QUEUE));
        for (int i = from; i < Math.min(queue.size(), from + MAX_QUEUE); ++i) {
            ids.add(queue.get(i).key());
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_QUEUE, TextUtils.join("\n", ids))
                .putInt(KEY_INDEX, current - from)
                .putString(KEY_CURRENT_KEY, current >= 0 ? queue.get(current).key() : "")
                .putLong(KEY_POSITION, mPlayback.positionMs())
                .putBoolean(KEY_SHUFFLE, mPlayback.shuffle())
                .putString(KEY_REPEAT, mPlayback.repeat().name())
                .apply();
    }

    /** Loads the last queue paused at the saved position, so the media card shows it. */
    private void restore() {
        final SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        final String saved = prefs.getString(KEY_QUEUE, "");
        if (saved.isEmpty()) return;
        final int index = prefs.getInt(KEY_INDEX, 0);
        final String currentKey = prefs.getString(KEY_CURRENT_KEY, "");
        final long position = prefs.getLong(KEY_POSITION, 0);
        mPlayback.setRepeat(Playback.Repeat.valueOf(prefs.getString(KEY_REPEAT, "OFF")));
        mWorker.post(() -> {
            // Library songs by id, USB songs by path (gone if the stick isn't there)
            // Saved before USB songs existed: comma-separated audio ids
            final String[] keys = saved.contains("\n") || saved.startsWith(UsbLibrary.SONG_KEY)
                    ? saved.split("\n") : saved.split(",");
            final List<MusicLibrary.Song> songs = mLibrary.songsByKey(java.util.Arrays.asList(keys));
            mMain.post(() -> {
                if (songs.isEmpty() || mPlayback.current() != null) return;
                // The saved song by id; if it was deleted since, about where it was.
                int i = Math.min(index, songs.size() - 1);
                for (int j = 0; j < songs.size(); ++j) {
                    if (songs.get(j).key().equals(currentKey)) i = j;
                }
                mPlayback.setQueue(songs, i, position, false);
                mPlayback.setShuffle(prefs.getBoolean(KEY_SHUFFLE, false));
            });
        });
    }
}

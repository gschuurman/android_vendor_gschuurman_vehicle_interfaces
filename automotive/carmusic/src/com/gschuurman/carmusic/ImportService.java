package com.gschuurman.carmusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Copies the music of one USB volume into the Music folder, as a foreground service. */
public final class ImportService extends Service {
    private static final String TAG = "CarMusic";
    static final String EXTRA_ROOT = "root";
    static final String EXTRA_LABEL = "label";
    /** Optional: folders, playlist files and songs on the stick to import; all if absent. */
    static final String EXTRA_TARGETS = "targets";
    private static final String ACTION_CANCEL = "com.gschuurman.carmusic.CANCEL_IMPORT";
    static final String CHANNEL = "import";
    private static final int NOTIFICATION_ID = 2;
    private static final int RESULT_NOTIFICATION_ID = 3;

    /** Import state for the UI. */
    static final class State {
        boolean running;
        String label = "";
        int done, total;
        UsbMusic.Result result;
    }

    /** Observes the import state; calls arrive on the main thread. */
    interface Observer {
        void onImportState(State state);
    }

    private static final State sState = new State();
    private static final List<Observer> sObservers = new CopyOnWriteArrayList<>();
    private static final Handler sMain = new Handler(Looper.getMainLooper());

    private volatile boolean mCancelled;

    static State state() {
        return sState;
    }

    static void addObserver(Observer o) {
        sObservers.add(o);
        o.onImportState(sState);
    }

    static void removeObserver(Observer o) {
        sObservers.remove(o);
    }

    private static void publish() {
        sMain.post(() -> {
            for (Observer o : sObservers) o.onImportState(sState);
        });
    }

    static void start(Context context, UsbMusic.Volume volume) {
        start(context, volume.root, volume.label, null);
    }

    /**
     * Imports part of a stick: 'targets' are folders, playlist files or songs on it (null: all).
     * 'label' names it in the notifications. Requests made while an import runs are queued.
     */
    static void start(Context context, File root, String label, ArrayList<String> targets) {
        final Intent intent = new Intent(context, ImportService.class)
                .putExtra(EXTRA_ROOT, root.getPath())
                .putExtra(EXTRA_LABEL, label);
        if (targets != null) intent.putStringArrayListExtra(EXTRA_TARGETS, targets);
        context.startForegroundService(intent);
    }

    /** A queued import. */
    private static final class Request {
        final File root;
        final String label;
        final List<String> targets;

        Request(File root, String label, List<String> targets) {
            this.root = root;
            this.label = label;
            this.targets = targets;
        }
    }

    /** Waiting imports; touched on the main thread only. */
    private final java.util.ArrayDeque<Request> mQueue = new java.util.ArrayDeque<>();

    static void cancel(Context context) {
        context.startService(new Intent(context, ImportService.class).setAction(ACTION_CANCEL));
    }

    static void createChannel(Context context) {
        context.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, context.getString(R.string.channel_import),
                        NotificationManager.IMPORTANCE_DEFAULT));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            mCancelled = true;
            return START_NOT_STICKY;
        }
        createChannel(this);
        startForeground(NOTIFICATION_ID, progressNotification(0, 0),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        if (intent == null || intent.getStringExtra(EXTRA_ROOT) == null) {
            if (!sState.running && mQueue.isEmpty()) stopSelf();
            return START_NOT_STICKY;
        }
        mQueue.add(new Request(new File(intent.getStringExtra(EXTRA_ROOT)),
                intent.getStringExtra(EXTRA_LABEL), intent.getStringArrayListExtra(EXTRA_TARGETS)));
        if (!sState.running) next();
        return START_NOT_STICKY;
    }

    /** Starts the next queued import, or stops the service when there is none. */
    private void next() {
        final Request request = mQueue.poll();
        if (request == null) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        sState.running = true;
        sState.label = request.label;
        sState.done = sState.total = 0;
        sState.result = null;
        mCancelled = false;
        publish();
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, progressNotification(0, 0));
        new Thread(() -> {
            try {
                runImport(request);
            } catch (RuntimeException e) {
                // Never leave the import "running" forever: report it as failed.
                Log.e(TAG, "Import of " + request.label + " failed", e);
                sState.running = false;
                sState.result = new UsbMusic.Result();
                sState.result.failed = 1;
                publish();
            }
            sMain.post(this::next);
        }, "CarMusicImport").start();
    }

    private void runImport(Request request) {
        List<UsbMusic.Track> tracks = UsbMusic.scan(request.root);
        if (request.targets != null) {
            final List<UsbMusic.Track> selected = new ArrayList<>();
            for (String target : request.targets) {
                for (UsbMusic.Track t : UsbMusic.select(tracks, request.root, new File(target))) {
                    if (!selected.contains(t)) selected.add(t);
                }
            }
            tracks = selected;
        }
        final NotificationManager nm = getSystemService(NotificationManager.class);
        final UsbMusic.Result result = UsbMusic.copy(this, tracks, new UsbMusic.Progress() {
            @Override
            public void onProgress(int done, int total, UsbMusic.Track current) {
                sState.done = done;
                sState.total = total;
                publish();
                nm.notify(NOTIFICATION_ID, progressNotification(done, total));
            }

            @Override
            public boolean isCancelled() {
                return mCancelled;
            }
        });
        sState.running = false;
        sState.result = result;
        publish();
        if (result.copied > 0) CoverFetchJob.schedule(this, true);
        nm.notify(RESULT_NOTIFICATION_ID, new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_music)
                .setContentTitle(mCancelled ? getString(R.string.import_cancelled)
                        : getString(R.string.import_done_named, request.label))
                .setContentText(getString(R.string.import_result, result.copied, result.skipped,
                        result.failed))
                .setContentIntent(activityIntent())
                .setAutoCancel(true)
                .build());
    }

    private Notification progressNotification(int done, int total) {
        return new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_music)
                .setContentTitle(getString(R.string.import_running, sState.label))
                .setContentText(total == 0 ? getString(R.string.import_scanning)
                        : getString(R.string.import_progress, done, total))
                .setProgress(total, done, total == 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(activityIntent())
                .build();
    }

    private PendingIntent activityIntent() {
        return PendingIntent.getActivity(this, 0, new Intent(this, ImportActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

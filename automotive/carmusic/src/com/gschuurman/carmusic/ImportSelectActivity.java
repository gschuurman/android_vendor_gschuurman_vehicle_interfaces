package com.gschuurman.carmusic;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.fragment.app.FragmentActivity;

import com.android.car.ui.core.CarUi;
import com.android.car.ui.toolbar.NavButtonMode;
import com.android.car.ui.toolbar.ToolbarController;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Choose what to import from a USB stick: by artist, album or playlist, with a check box per row.
 * The stick's tags are read first (cached, see UsbTags), with progress. "Import" copies the
 * chosen songs and playlists into the library (ImportService) and closes the screen.
 */
public final class ImportSelectActivity extends FragmentActivity {
    private static final String TAG = "CarMusic";
    static final String EXTRA_ROOT = "root";
    static final String EXTRA_LABEL = "label";

    private enum Tab { ARTISTS, ALBUMS, PLAYLISTS }

    /** A row: an artist, album or playlist and its songs on the stick. */
    private static final class Group {
        final String title;
        final String subtitle;
        final List<File> songs;
        /** The playlist file for a playlist row, else null. */
        final File playlist;

        Group(String title, String subtitle, List<File> songs, File playlist) {
            this.title = title;
            this.subtitle = subtitle;
            this.songs = songs;
            this.playlist = playlist;
        }
    }

    private File mRoot;
    private String mLabel;
    private Handler mWorker;
    private volatile boolean mClosed;

    private final List<Group> mArtists = new ArrayList<>();
    private final List<Group> mAlbums = new ArrayList<>();
    private final List<Group> mPlaylists = new ArrayList<>();
    private Tab mTab = Tab.ALBUMS;
    /** Chosen songs (by artist or album) and playlists. */
    private final Set<File> mSongs = new HashSet<>();
    private final Set<File> mChosenPlaylists = new HashSet<>();

    private View mLoading;
    private ProgressBar mLoadingProgress;
    private TextView mLoadingText;
    private View mContent;
    private ListView mList;
    private TextView mEmpty;
    private TextView mSummary;
    private Button mImport;
    private Button[] mTabs;
    private final Adapter mAdapter = new Adapter();

    static Intent intent(Context context, UsbMusic.Volume volume) {
        return new Intent(context, ImportSelectActivity.class)
                .putExtra(EXTRA_ROOT, volume.root.getPath())
                .putExtra(EXTRA_LABEL, volume.label);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_import_select);
        final String root = getIntent().getStringExtra(EXTRA_ROOT);
        mLabel = getIntent().getStringExtra(EXTRA_LABEL);
        if (root == null) {
            finish();
            return;
        }
        mRoot = new File(root);
        final ToolbarController toolbar = CarUi.requireToolbar(this);
        toolbar.setTitle(getString(R.string.import_select_title, mLabel));
        toolbar.setNavButtonMode(NavButtonMode.BACK);

        mLoading = findViewById(R.id.loading);
        mLoadingProgress = findViewById(R.id.loading_progress);
        mLoadingText = findViewById(R.id.loading_text);
        mContent = findViewById(R.id.content);
        mList = findViewById(R.id.list);
        mEmpty = findViewById(R.id.empty);
        mSummary = findViewById(R.id.summary);
        mImport = findViewById(R.id.import_button);
        mTabs = new Button[] {findViewById(R.id.tab_artists), findViewById(R.id.tab_albums),
                findViewById(R.id.tab_playlists)};
        for (int i = 0; i < mTabs.length; ++i) {
            final Tab tab = Tab.values()[i];
            mTabs[i].setOnClickListener(v -> showTab(tab));
        }
        mList.setAdapter(mAdapter);
        mList.setOnItemClickListener((parent, view, position, id) -> toggle(mAdapter.getItem(position)));
        mImport.setOnClickListener(v -> startImport());
        findViewById(R.id.select_all).setOnClickListener(v -> selectAll());

        final HandlerThread thread = new HandlerThread("CarMusicTags");
        thread.start();
        mWorker = new Handler(thread.getLooper());
        mWorker.post(this::load);
    }

    @Override
    protected void onDestroy() {
        mClosed = true;
        if (mWorker != null) mWorker.getLooper().quitSafely();
        super.onDestroy();
    }

    /** Reads the stick (worker thread). */
    private void load() {
        final List<UsbTags.Entry> entries;
        final List<UsbMusic.Track> playlists = new ArrayList<>();
        try {
            entries = UsbTags.read(this, mRoot, new UsbTags.Progress() {
                @Override
                public void onProgress(int done, int total) {
                    runOnUiThread(() -> showLoading(done, total));
                }

                @Override
                public boolean isCancelled() {
                    return mClosed;
                }
            });
            if (entries == null) return;
            for (UsbMusic.Track t : UsbMusic.scan(mRoot)) if (t.playlist) playlists.add(t);
        } catch (RuntimeException e) {
            Log.e(TAG, "Reading " + mRoot + " failed", e);
            runOnUiThread(() -> showError());
            return;
        }
        final List<Group> artists = groupByArtist(entries);
        final List<Group> albums = groupByAlbum(entries);
        final List<Group> lists = new ArrayList<>();
        for (UsbMusic.Track t : playlists) {
            final List<File> songs = UsbMusic.playlistFiles(mRoot, t.file);
            lists.add(new Group(Names.playlist(Names.stem(t.file.getName())), count(songs.size()),
                    songs, t.file));
        }
        sort(lists);
        runOnUiThread(() -> {
            if (mClosed) return;
            mArtists.addAll(artists);
            mAlbums.addAll(albums);
            mPlaylists.addAll(lists);
            mLoading.setVisibility(View.GONE);
            mContent.setVisibility(View.VISIBLE);
            showTab(mTab);
        });
    }

    private List<Group> groupByArtist(List<UsbTags.Entry> entries) {
        final Map<String, List<File>> byArtist = new LinkedHashMap<>();
        final Map<String, String> names = new LinkedHashMap<>();
        for (UsbTags.Entry e : entries) {
            final String name = e.artist != null ? e.artist : getString(R.string.unknown_artist);
            final String key = name.toLowerCase(java.util.Locale.ROOT);
            byArtist.computeIfAbsent(key, k -> new ArrayList<>()).add(e.file);
            names.putIfAbsent(key, name);
        }
        final List<Group> groups = new ArrayList<>();
        for (Map.Entry<String, List<File>> g : byArtist.entrySet()) {
            groups.add(new Group(names.get(g.getKey()), count(g.getValue().size()), g.getValue(), null));
        }
        sort(groups);
        return groups;
    }

    /** Albums by album name and folder, so two albums of the same name stay apart. */
    private List<Group> groupByAlbum(List<UsbTags.Entry> entries) {
        final Map<String, List<UsbTags.Entry>> byAlbum = new LinkedHashMap<>();
        for (UsbTags.Entry e : entries) {
            final String key = (e.album != null ? e.album : "") + '\u0000' + e.file.getParent();
            byAlbum.computeIfAbsent(key, k -> new ArrayList<>()).add(e);
        }
        final List<Group> groups = new ArrayList<>();
        for (List<UsbTags.Entry> songs : byAlbum.values()) {
            final UsbTags.Entry first = songs.get(0);
            final String title = first.album != null ? first.album : getString(R.string.unknown_album);
            final String subtitle = first.artist != null
                    ? getString(R.string.import_album_subtitle, first.artist, count(songs.size()))
                    : count(songs.size());
            final List<File> files = new ArrayList<>();
            for (UsbTags.Entry e : songs) files.add(e.file);
            groups.add(new Group(title, subtitle, files, null));
        }
        sort(groups);
        return groups;
    }

    private void sort(List<Group> groups) {
        final Collator collator = Collator.getInstance(getResources().getConfiguration().getLocales().get(0));
        groups.sort((a, b) -> collator.compare(a.title, b.title));
    }

    private String count(int songs) {
        return getResources().getQuantityString(R.plurals.song_count, songs, songs);
    }

    private void showLoading(int done, int total) {
        if (mClosed || mContent.getVisibility() == View.VISIBLE) return;
        mLoadingProgress.setIndeterminate(total == 0);
        mLoadingProgress.setMax(Math.max(1, total));
        mLoadingProgress.setProgress(done);
        mLoadingText.setText(total == 0 ? getString(R.string.import_scanning)
                : getString(R.string.import_reading, done, total));
    }

    private void showError() {
        mLoadingProgress.setVisibility(View.GONE);
        mLoadingText.setText(R.string.import_read_failed);
    }

    private void showTab(Tab tab) {
        mTab = tab;
        for (int i = 0; i < mTabs.length; ++i) {
            final boolean selected = Tab.values()[i] == tab;
            mTabs[i].setSelected(selected);
            mTabs[i].setAlpha(selected ? 1f : 0.6f);
        }
        mAdapter.notifyDataSetChanged();
        mEmpty.setVisibility(current().isEmpty() ? View.VISIBLE : View.GONE);
        mEmpty.setText(tab == Tab.PLAYLISTS ? R.string.import_no_playlists : R.string.import_no_songs);
        updateSummary();
    }

    private List<Group> current() {
        switch (mTab) {
            case ARTISTS:
                return mArtists;
            case PLAYLISTS:
                return mPlaylists;
            default:
                return mAlbums;
        }
    }

    private boolean isChosen(Group g) {
        if (g.playlist != null) return mChosenPlaylists.contains(g.playlist);
        return !g.songs.isEmpty() && mSongs.containsAll(g.songs);
    }

    private void toggle(Group g) {
        final boolean choose = !isChosen(g);
        if (g.playlist != null) {
            if (choose) mChosenPlaylists.add(g.playlist); else mChosenPlaylists.remove(g.playlist);
        } else if (choose) {
            mSongs.addAll(g.songs);
        } else {
            g.songs.forEach(mSongs::remove);
        }
        mAdapter.notifyDataSetChanged();
        updateSummary();
    }

    /** Chooses every row of the tab, or clears them if all are chosen already. */
    private void selectAll() {
        boolean all = true;
        for (Group g : current()) all &= isChosen(g);
        for (Group g : current()) {
            if (isChosen(g) == all) toggle(g);
        }
    }

    /** Songs that will be imported: the chosen ones plus those of chosen playlists. */
    private Set<File> chosenSongs() {
        final Set<File> songs = new HashSet<>(mSongs);
        for (Group g : mPlaylists) if (mChosenPlaylists.contains(g.playlist)) songs.addAll(g.songs);
        return songs;
    }

    private void updateSummary() {
        final int n = chosenSongs().size();
        mSummary.setText(n == 0 && mChosenPlaylists.isEmpty() ? getString(R.string.import_none_chosen)
                : getResources().getQuantityString(R.plurals.import_chosen, n, n));
        mImport.setEnabled(n > 0 || !mChosenPlaylists.isEmpty());
        mImport.setText(getResources().getQuantityString(R.plurals.import_button, n, n));
    }

    private void startImport() {
        final ArrayList<String> targets = new ArrayList<>();
        for (File f : mSongs) targets.add(f.getPath());
        for (File f : mChosenPlaylists) targets.add(f.getPath());
        if (targets.isEmpty()) return;
        try {
            ImportService.start(this, mRoot, mLabel, targets);
        } catch (RuntimeException e) {
            Log.e(TAG, "Can't start the import", e);
            Toast.makeText(this, R.string.import_failed_start, Toast.LENGTH_LONG).show();
            return;
        }
        final int n = chosenSongs().size();
        Toast.makeText(this, getResources().getQuantityString(R.plurals.import_started, n, mLabel, n),
                Toast.LENGTH_LONG).show();
        finish();
    }

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return current().size();
        }

        @Override
        public Group getItem(int position) {
            return current().get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View view, ViewGroup parent) {
            if (view == null) {
                view = getLayoutInflater().inflate(R.layout.item_import_group, parent, false);
            }
            final Group g = getItem(position);
            ((TextView) view.findViewById(R.id.title)).setText(g.title);
            ((TextView) view.findViewById(R.id.subtitle)).setText(g.subtitle);
            ((CheckBox) view.findViewById(R.id.check)).setChecked(isChosen(g));
            return view;
        }
    }
}

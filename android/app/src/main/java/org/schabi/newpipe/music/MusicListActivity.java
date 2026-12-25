package org.schabi.newpipe.music;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.schabi.newpipe.R;
import org.schabi.newpipe.homemedia.SongPlay;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.ServiceHelper;
import org.schabi.newpipe.util.ThemeHelper;

import java.text.Collator;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * One list of the music player: a mix, a genre, an artist, one of your playlists, all songs, or
 * what a search found. Play plays it in its order, Shuffle in runs of genres that sound alike
 * ({@link MusicMix#flow}); a genre's or all songs' order can be chosen like Movies' (Sort).
 */
public final class MusicListActivity extends AppCompatActivity {
    static final String MIX = "mix";
    static final String GENRE = "genre";
    static final String ARTIST = "artist";
    static final String PLAYLIST = "playlist";
    static final String ALL = "all";
    static final String SEARCH = "search";
    static final String ALBUM = "album";

    private static final String EXTRA_KIND = "kind";
    private static final String EXTRA_KEY = "key";
    private static final String EXTRA_TITLE = "title";
    private static final int MENU_SORT = 1;
    private static final int MENU_VIDEO = 2;
    private static final int MENU_MIX = 3;

    private static final String[][] SORTS = {
            {"own", "Its own order"},
            {"az", "Title A–Z"},
            {"artist", "Artist"},
            {"added", "Recently added"},
            {"plays", "Most played"},
            {"lately", "Not played lately"},
    };

    private String kind;
    private String key;
    private String title;
    private RecyclerView list;
    private final List<MusicSong> songs = new ArrayList<>();
    private String subtitle = "";

    static void open(@NonNull final Context context, @NonNull final String kind,
                     @NonNull final String key, @NonNull final String title) {
        context.startActivity(new Intent(context, MusicListActivity.class)
                .putExtra(EXTRA_KIND, kind).putExtra(EXTRA_KEY, key)
                .putExtra(EXTRA_TITLE, title));
    }

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this, ServiceHelper.getSelectedServiceId(this));
        super.onCreate(savedInstanceState);
        SongPlay.ready();
        kind = getIntent().getStringExtra(EXTRA_KIND);
        key = getIntent().getStringExtra(EXTRA_KEY);
        title = getIntent().getStringExtra(EXTRA_TITLE);
        if (kind == null || key == null || title == null) {
            finish();
            return;
        }
        final LinearLayout root = MusicUi.screen(this, title);
        final FrameLayout body = new FrameLayout(this);
        list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, MusicUi.dp(this, 24));
        body.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        final ProgressBar wait = new ProgressBar(this);
        body.addView(wait, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));
        setContentView(root);
        MusicLibrary.load(this, false, lib -> {
            body.removeView(wait);
            fill(lib);
        }, e -> {
            body.removeView(wait);
            final TextView t = MusicUi.text(this, "Your music couldn't be read.", 15, false,
                    true);
            t.setPadding(MusicUi.dp(this, 20), MusicUi.dp(this, 40), MusicUi.dp(this, 20), 0);
            body.addView(t);
        });
    }

    @Override
    public boolean onCreateOptionsMenu(final Menu menu) {
        if (sortable()) {
            menu.add(Menu.NONE, MENU_SORT, Menu.NONE, "Sort: " + sortLabel(sort()))
                    .setIcon(R.drawable.ic_sort)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        }
        if (GENRE.equals(kind) || ARTIST.equals(kind) || PLAYLIST.equals(kind)) {
            menu.add(Menu.NONE, MENU_MIX, Menu.NONE, GENRE.equals(kind)
                    ? "Play its mix (with genres like it)" : "Play as a mix");
        }
        menu.add(Menu.NONE, MENU_VIDEO, Menu.NONE, "Play with video");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        switch (item.getItemId()) {
            case android.R.id.home:
                finish();
                return true;
            case MENU_SORT:
                chooseSort();
                return true;
            case MENU_VIDEO:
                play(0, true);
                return true;
            case MENU_MIX:
                playMix();
                return true;
            default:
                return super.onOptionsItemSelected(item);
        }
    }

    private boolean sortable() {
        return !MIX.equals(kind);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The songs
    //////////////////////////////////////////////////////////////////////////*/

    private void fill(final MusicLibrary.Snapshot lib) {
        songs.clear();
        final List<MusicSong> own = songsOf(lib);
        songs.addAll(own);
        sortSongs(songs, sort());
        long seconds = 0;
        for (final MusicSong s : songs) {
            seconds += Math.max(0, s.duration);
        }
        final StringBuilder sb = new StringBuilder();
        sb.append(songs.size()).append(songs.size() == 1 ? " song" : " songs");
        if (seconds > 0) {
            sb.append(" · ").append(Localization.getDurationString(seconds));
        }
        if (MIX.equals(kind)) {
            final MusicMix.Mix mix = MusicActivity.MIXES.get(key);
            if (mix != null && !mix.groups.isEmpty()) {
                final List<String> labels = new ArrayList<>();
                for (final String g : mix.groups) {
                    final String label = MusicGenres.label(g);
                    if (labels.isEmpty() || !labels.get(labels.size() - 1).equals(label)) {
                        labels.add(label);
                    }
                }
                sb.append("\n").append(String.join(" → ", labels.subList(0,
                        Math.min(8, labels.size()))));
            }
        } else if (GENRE.equals(kind)) {
            final MusicGenres.Genre g = MusicGenres.get(key);
            if (g != null && g.holiday && !MusicSeasons.weights(LocalDate.now()).containsKey(key)) {
                sb.append("\nNot in season: these stay out of the mixes until their time.");
            }
        }
        subtitle = sb.toString();
        list.setAdapter(new Adapter());
        invalidateOptionsMenu();
    }

    private List<MusicSong> songsOf(final MusicLibrary.Snapshot lib) {
        final List<MusicSong> out = new ArrayList<>();
        switch (kind) {
            case MIX: {
                MusicMix.Mix mix = MusicActivity.MIXES.get(key);
                if (mix == null) {
                    for (final MusicMix.Mix m : MusicMix.madeForYou(lib.songs, lib.patterns,
                            System.currentTimeMillis(), ZoneId.systemDefault())) {
                        MusicActivity.MIXES.put(m.key, m);
                    }
                    mix = MusicActivity.MIXES.get(key);
                }
                if (mix != null) {
                    out.addAll(mix.songs);
                }
                break;
            }
            case GENRE:
                for (final MusicSong s : lib.songs) {
                    if (key.equals(s.genre)) {
                        out.add(s);
                    }
                }
                break;
            case ARTIST:
                for (final MusicSong s : lib.songs) {
                    if (key.equals(MusicGenres.compact(MusicGenres.firstArtist(s.artist)))) {
                        out.add(s);
                    }
                }
                break;
            case PLAYLIST: {
                final List<MusicSong> p = lib.playlists.get(key);
                if (p != null) {
                    out.addAll(p);
                }
                break;
            }
            case ALBUM:
                for (final MusicSong s : lib.songs) {
                    if (key.equals(albumKey(s))) {
                        out.add(s);
                    }
                }
                break;
            case SEARCH: {
                final String q = MusicGenres.norm(key);
                for (final MusicSong s : lib.songs) {
                    final String hay = MusicGenres.norm(s.name + " " + s.artist + " " + s.album
                            + " " + MusicGenres.label(s.genre));
                    if (hay.contains(q)) {
                        out.add(s);
                    }
                }
                break;
            }
            default:
                out.addAll(lib.songs);
                break;
        }
        return out;
    }

    /** An album's key: its name and artist (Home Media's songs). */
    static String albumKey(final MusicSong s) {
        return s.album.isEmpty() ? "" : s.album + "\u001f" + s.albumArtist;
    }

    /** The list from here on. */
    private void play(final int start, final boolean video) {
        play(songs, start, video);
    }

    /** These songs of the list; a mix made for you with new ones among them, as from its cover. */
    private void play(final List<MusicSong> list, final int start, final boolean video) {
        if (MIX.equals(kind) && MusicRadio.isRadio(key)) {
            MusicPlay.radio(this, list, start, video, title);
        } else {
            MusicPlay.play(this, list, start, video, title);
        }
    }

    private void playMix() {
        final MusicLibrary.Snapshot lib = MusicLibrary.current();
        if (lib == null) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (GENRE.equals(kind)) {
            final MusicMix.Mix mix = MusicMix.genre(key, lib.songs, lib.patterns, now,
                    ZoneId.systemDefault(), new Random());
            MusicPlay.radio(this, mix.songs, 0, false, mix.title);
        } else {
            play(MusicMix.flow(songs, null, lib.patterns, now, new Random()), 0, false);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Order
    //////////////////////////////////////////////////////////////////////////*/

    private SharedPreferences prefs() {
        return getSharedPreferences("npsync_music", MODE_PRIVATE);
    }

    private String sort() {
        if (!sortable()) {
            return "own";
        }
        final String fallback = PLAYLIST.equals(kind) || SEARCH.equals(kind)
                || ALBUM.equals(kind) ? "own"
                : GENRE.equals(kind) ? "artist" : "az";
        return prefs().getString("sort_" + kind, fallback);
    }

    private static String sortLabel(final String sort) {
        for (final String[] s : SORTS) {
            if (s[0].equals(sort)) {
                return s[1];
            }
        }
        return sort;
    }

    private void chooseSort() {
        final String current = sort();
        final String[] labels = new String[SORTS.length];
        int checked = 0;
        for (int i = 0; i < SORTS.length; i++) {
            labels[i] = SORTS[i][1];
            if (SORTS[i][0].equals(current)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("Sort songs by")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    prefs().edit().putString("sort_" + kind, SORTS[which][0]).apply();
                    final MusicLibrary.Snapshot lib = MusicLibrary.current();
                    if (lib != null) {
                        fill(lib);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    static void sortSongs(final List<MusicSong> songs, final String sort) {
        final Collator collator = Collator.getInstance(Locale.getDefault());
        collator.setStrength(Collator.PRIMARY);
        final Comparator<MusicSong> byName = (a, b) -> collator.compare(a.name, b.name);
        switch (sort) {
            case "az":
                songs.sort(byName);
                break;
            case "artist":
                songs.sort((a, b) -> {
                    final int c = collator.compare(a.artist, b.artist);
                    return c != 0 ? c : byName.compare(a, b);
                });
                break;
            case "added":
                songs.sort((a, b) -> Long.compare(b.order, a.order));
                break;
            case "plays":
                songs.sort((a, b) -> b.plays != a.plays ? b.plays - a.plays
                        : Long.compare(b.lastPlayed, a.lastPlayed));
                break;
            case "lately":
                songs.sort(Comparator.comparingLong((MusicSong s) -> s.lastPlayed));
                break;
            default:
                break;
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The list
    //////////////////////////////////////////////////////////////////////////*/

    private View header() {
        final Context c = this;
        final LinearLayout h = new LinearLayout(c);
        h.setOrientation(LinearLayout.VERTICAL);
        h.setPadding(MusicUi.dp(c, 16), MusicUi.dp(c, 16), MusicUi.dp(c, 16), MusicUi.dp(c, 8));
        if (MIX.equals(kind)) {
            final MusicMix.Mix mix = MusicActivity.MIXES.get(key);
            if (mix != null) {
                final View cover = MusicUi.mixCover(c, mix, 180);
                final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        MusicUi.dp(c, 180), MusicUi.dp(c, 180));
                lp.gravity = Gravity.CENTER_HORIZONTAL;
                lp.bottomMargin = MusicUi.dp(c, 12);
                h.addView(cover, lp);
            }
        } else if (GENRE.equals(kind)) {
            final View band = new View(c);
            band.setBackground(MusicUi.gradient(MusicUi.genreColor(key), MusicUi.dp(c, 8)));
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, MusicUi.dp(c, 8));
            lp.bottomMargin = MusicUi.dp(c, 12);
            h.addView(band, lp);
        }
        h.addView(MusicUi.text(c, title, 24, true, false));
        final TextView sub = MusicUi.text(c, subtitle, 13, false, true);
        sub.setPadding(0, MusicUi.dp(c, 4), 0, MusicUi.dp(c, 12));
        h.addView(sub);
        final LinearLayout buttons = new LinearLayout(c);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        final TextView play = MusicUi.pill(c, getString(R.string.play), R.drawable.ic_play_arrow,
                true);
        play.setOnClickListener(v -> play(0, false));
        buttons.addView(play, MusicUi.wrap());
        final TextView shuffle = MusicUi.pill(c, "Shuffle", R.drawable.ic_shuffle, false);
        shuffle.setOnClickListener(v -> {
            final MusicLibrary.Snapshot lib = MusicLibrary.current();
            play(MusicMix.flow(songs, null,
                    lib == null ? MusicPatterns.none() : lib.patterns,
                    System.currentTimeMillis(), new Random()), 0, false);
        });
        final LinearLayout.LayoutParams lp = MusicUi.wrap();
        lp.setMarginStart(MusicUi.dp(c, 10));
        buttons.addView(shuffle, lp);
        h.addView(buttons);
        return h;
    }

    private final class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override
        public int getItemViewType(final int position) {
            return position == 0 ? 0 : 1;
        }

        @Override
        public int getItemCount() {
            return songs.size() + 1;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull final ViewGroup parent,
                                                          final int viewType) {
            final FrameLayout holder = new FrameLayout(parent.getContext());
            holder.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new RecyclerView.ViewHolder(holder) {
            };
        }

        @Override
        public void onBindViewHolder(@NonNull final RecyclerView.ViewHolder holder,
                                     final int position) {
            final FrameLayout box = (FrameLayout) holder.itemView;
            box.removeAllViews();
            if (position == 0) {
                box.addView(header());
                return;
            }
            final int index = position - 1;
            final MusicSong s = songs.get(index);
            final String extra = GENRE.equals(kind) ? null
                    : MusicGenres.label(MIX.equals(kind) ? s.flowGroup() : s.genre);
            box.addView(MusicUi.songRow(MusicListActivity.this, s, false, extra,
                    () -> play(index, false),
                    () -> MusicUi.songMenu(MusicListActivity.this, s,
                            () -> play(index, false),
                            () -> MusicLibrary.load(MusicListActivity.this, true,
                                    MusicListActivity.this::fill, e -> { }))));
        }
    }
}

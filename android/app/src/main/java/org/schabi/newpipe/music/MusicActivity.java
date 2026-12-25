package org.schabi.newpipe.music;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import org.schabi.newpipe.R;
import org.schabi.newpipe.homemedia.SongPlay;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.util.ServiceHelper;
import org.schabi.newpipe.util.ThemeHelper;
import org.schabi.newpipe.util.image.CoilHelper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The music player (☰ → Music): mixes made for you for right now and for the season, the
 * songs you played lately, your genres, playlists and artists, and what is playing at the
 * bottom. Your songs come from your playlists and history on this phone and from Home Media's
 * music ({@link MusicLibrary}), sorted like Movies into genres ({@link MusicGenres}).
 */
public final class MusicActivity extends AppCompatActivity {
    private static final int MENU_SEARCH = 1;
    private static final int MENU_ALL = 2;
    private static final int MENU_REFRESH = 3;
    private static final int MENU_HOW = 4;
    private static final int MENU_NEW_SONGS = 5;

    /** The mixes shown last, by key (Music's list screens open them). */
    static final Map<String, MusicMix.Mix> MIXES = new HashMap<>();

    private LinearLayout content;
    private MusicPlay.Link link;
    private View mini;
    private ImageView miniPicture;
    private TextView miniTitle;
    private TextView miniArtist;
    private ImageButton miniPlay;
    private String miniUrl = "";

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this, ServiceHelper.getSelectedServiceId(this));
        super.onCreate(savedInstanceState);
        SongPlay.ready();
        final LinearLayout root = MusicUi.screen(this, "Music");
        final FrameLayout body = new FrameLayout(this);
        final ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, MusicUi.dp(this, 88));
        scroll.addView(content);
        body.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(miniPlayer(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));
        setContentView(root);
        link = new MusicPlay.Link(this, this::onTick);
        load(false);
    }

    @Override
    protected void onStart() {
        super.onStart();
        link.start();
        final MusicLibrary.Snapshot s = MusicLibrary.current();
        if (s != null && content.getChildCount() > 0
                && System.currentTimeMillis() - s.builtAt > MusicLibrary.FRESH_MS) {
            load(false);
        }
    }

    @Override
    protected void onStop() {
        link.stop();
        super.onStop();
    }

    @Override
    public boolean onCreateOptionsMenu(final Menu menu) {
        menu.add(Menu.NONE, MENU_SEARCH, Menu.NONE, "Find a song")
                .setIcon(R.drawable.ic_search)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, MENU_ALL, Menu.NONE, "All songs");
        menu.add(Menu.NONE, MENU_REFRESH, Menu.NONE, "Read the library again");
        menu.add(Menu.NONE, MENU_NEW_SONGS, Menu.NONE, R.string.npsync_new_songs)
                .setCheckable(true);
        menu.add(Menu.NONE, MENU_HOW, Menu.NONE, "How the mixes are made");
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(final Menu menu) {
        menu.findItem(MENU_NEW_SONGS).setChecked(RadioQueue.isOn(this));
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        switch (item.getItemId()) {
            case android.R.id.home:
                finish();
                return true;
            case MENU_SEARCH:
                search();
                return true;
            case MENU_ALL:
                MusicListActivity.open(this, MusicListActivity.ALL, "", "All songs");
                return true;
            case MENU_REFRESH:
                load(true);
                return true;
            case MENU_NEW_SONGS:
                RadioQueue.set(this, !RadioQueue.isOn(this));
                Toast.makeText(this, RadioQueue.isOn(this)
                        ? "The radio and the mixes also play songs you don't have"
                        : "The radio and the mixes play only your own songs", Toast.LENGTH_SHORT)
                        .show();
                return true;
            case MENU_HOW:
                new AlertDialog.Builder(this)
                        .setTitle("How the mixes are made")
                        .setMessage(HOW + (org.schabi.newpipe.sync.NpdSync.isPaired(this)
                                ? HOW_PAIRED : ""))
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
                return true;
            default:
                return super.onOptionsItemSelected(item);
        }
    }

    private static final String HOW = "Your songs are the music in your playlists and history "
            + "on this phone, and Home Media's music. Each is sorted into a genre: by a holiday "
            + "title, by who sings it, by genre words in its title, tags or album, and by the "
            + "names of your playlists. Long-press a song to change its genre.\n\n"
            + "A mix plays a few songs of one genre, then moves to a genre that sounds like it "
            + "(worship, hymns, gospel, country…), never from classical to rock to Christmas. "
            + "It follows what you play at this time of day and week, and what is playing now.\n\n"
            + "Holidays come in their season: Christmas from the day after Thanksgiving to New "
            + "Year's Day (more as Christmas comes), Easter in Holy Week, Thanksgiving, "
            + "Halloween, New Year's and patriotic days. Outside their season their songs stay "
            + "out of the mixes.\n\n"
            + "A song's radio and the mixes also play songs like yours that you haven't saved, "
            + "downloaded or heard: about one after every two of yours, marked New under Up next. "
            + "YouTube says which songs are like one; one you skip and never saved doesn't come "
            + "back. ⋮ → New songs on the radio turns this off. Rediscover, Recently added and "
            + "your playlists stay your own songs.";
    /** Only said on a phone that is paired: a phone kept apart shares nothing. */
    private static final String HOW_PAIRED = "\n\nWhat plays here and the genres you choose "
            + "go to NewPipe on the computer this phone is paired with, and what plays there "
            + "comes here, at every sync: the mixes follow your listening on both, and on any "
            + "other phone paired with that computer. The newer choice of a song's genre wins.";

    private void search() {
        final EditText field = new EditText(this);
        field.setHint("Song or artist");
        field.setSingleLine(true);
        final FrameLayout box = new FrameLayout(this);
        box.setPadding(MusicUi.dp(this, 20), MusicUi.dp(this, 8), MusicUi.dp(this, 20), 0);
        box.addView(field);
        new AlertDialog.Builder(this)
                .setTitle("Find a song")
                .setView(box)
                .setPositiveButton(R.string.search, (d, w) -> {
                    final String q = field.getText().toString().trim();
                    if (!q.isEmpty()) {
                        MusicListActivity.open(this, MusicListActivity.SEARCH, q, "“" + q + "”");
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // The page
    //////////////////////////////////////////////////////////////////////////*/

    private void load(final boolean again) {
        if (content.getChildCount() == 0 || again) {
            content.removeAllViews();
            final LinearLayout wait = new LinearLayout(this);
            wait.setOrientation(LinearLayout.VERTICAL);
            wait.setGravity(Gravity.CENTER_HORIZONTAL);
            wait.setPadding(0, MusicUi.dp(this, 80), 0, 0);
            wait.addView(new ProgressBar(this));
            final TextView t = MusicUi.text(this, "Sorting your music…", 15, false, true);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, MusicUi.dp(this, 12), 0, 0);
            wait.addView(t);
            content.addView(wait, MusicUi.wide());
        }
        MusicLibrary.load(this, again, this::show, e -> {
            content.removeAllViews();
            final TextView t = MusicUi.text(this, "Your music couldn't be read: "
                    + (e == null ? "" : e.getMessage()), 15, false, true);
            t.setPadding(MusicUi.dp(this, 20), MusicUi.dp(this, 40), MusicUi.dp(this, 20), 0);
            content.addView(t, MusicUi.wide());
        });
    }

    /** Makes the mixes on a thread of their own (a fraction of a second), then shows the page. */
    private void show(final MusicLibrary.Snapshot lib) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        final long now = System.currentTimeMillis();
        final ZoneId zone = ZoneId.systemDefault();
        new Thread(() -> {
            final List<MusicMix.Mix> mixes = lib.songs.isEmpty() ? new ArrayList<>()
                    : MusicMix.madeForYou(lib.songs, lib.patterns, now, zone);
            runOnUiThread(() -> show(lib, mixes, now, zone));
        }, "music-mixes").start();
    }

    private void show(final MusicLibrary.Snapshot lib, final List<MusicMix.Mix> mixes,
                      final long now, final ZoneId zone) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        content.removeAllViews();
        final Context c = this;
        final ZonedDateTime t = Instant.ofEpochMilli(now).atZone(zone);
        if (lib.songs.isEmpty()) {
            final TextView empty = MusicUi.text(c, "No music yet. Songs in your playlists and "
                    + "history show up here, sorted by genre, and so does Home Media's music "
                    + "when you are signed in (Settings → Home media).", 15, false, true);
            empty.setPadding(MusicUi.dp(c, 20), MusicUi.dp(c, 40), MusicUi.dp(c, 20), 0);
            content.addView(empty, MusicUi.wide());
            return;
        }
        MIXES.clear();
        for (final MusicMix.Mix m : mixes) {
            MIXES.put(m.key, m);
        }

        // greeting and the big button
        final LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(MusicUi.dp(c, 16), MusicUi.dp(c, 16), MusicUi.dp(c, 16), 0);
        top.addView(MusicUi.text(c, greeting(t.getHour()), 26, true, false));
        final MusicMix.Mix forNow = MIXES.get("now");
        if (forNow != null) {
            final TextView sub = MusicUi.text(c, forNow.subtitle, 14, false, true);
            sub.setPadding(0, MusicUi.dp(c, 4), 0, MusicUi.dp(c, 12));
            top.addView(sub);
            final LinearLayout buttons = new LinearLayout(c);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            final TextView play = MusicUi.pill(c, "Play " + forNow.title.replace("Your ", "your "),
                    R.drawable.ic_play_arrow, true);
            play.setOnClickListener(v -> MusicPlay.radio(this, forNow.songs, 0, false,
                    forNow.title));
            buttons.addView(play, MusicUi.wrap());
            final TextView video = MusicUi.pill(c, "With video", R.drawable.ic_smart_display,
                    false);
            video.setOnClickListener(v -> MusicPlay.radio(this, forNow.songs, 0, true,
                    forNow.title));
            final LinearLayout.LayoutParams lp = MusicUi.wrap();
            lp.setMarginStart(MusicUi.dp(c, 10));
            buttons.addView(video, lp);
            top.addView(buttons);
        }
        content.addView(top, MusicUi.wide());

        // made for you
        final List<View> cards = new ArrayList<>();
        for (final MusicMix.Mix m : mixes) {
            cards.add(MusicUi.mixCard(c, m,
                    () -> MusicListActivity.open(this, MusicListActivity.MIX, m.key, m.title),
                    () -> playMix(m)));
        }
        content.addView(MusicUi.heading(c, "Made for you", null, null));
        content.addView(MusicUi.shelf(c, cards));

        // played lately
        if (!lib.recent.isEmpty()) {
            final List<View> recent = new ArrayList<>();
            for (final MusicSong s : lib.recent) {
                recent.add(MusicUi.songCard(c, s, () -> MusicUi.radio(this, s),
                        () -> MusicUi.songMenu(this, s, null, () -> load(true))));
            }
            content.addView(MusicUi.heading(c, "Played lately", null, null));
            content.addView(MusicUi.shelf(c, recent));
        }

        // genres
        final Map<String, Double> holidays = MusicSeasons.weights(LocalDate.now(zone));
        final Map<String, Integer> counts = MusicGenres.counts(lib.songs);
        content.addView(MusicUi.heading(c, "Genres", null, null));
        final LinearLayout grid = new LinearLayout(c);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(MusicUi.dp(c, 12), 0, MusicUi.dp(c, 12), 0);
        LinearLayout row = null;
        int i = 0;
        for (final String g : MusicUi.genreOrder(counts, holidays)) {
            if (i % 2 == 0) {
                row = new LinearLayout(c);
                row.setOrientation(LinearLayout.HORIZONTAL);
                grid.addView(row, MusicUi.wide());
            }
            final MusicGenres.Genre genre = MusicGenres.get(g);
            final View tile = MusicUi.genreTile(c, g, counts.get(g),
                    genre != null && genre.holiday && !holidays.containsKey(g),
                    () -> MusicListActivity.open(this, MusicListActivity.GENRE, g,
                            MusicGenres.label(g)));
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    MusicUi.dp(c, 76), 1);
            lp.setMargins(MusicUi.dp(c, 4), MusicUi.dp(c, 4), MusicUi.dp(c, 4), MusicUi.dp(c, 4));
            row.addView(tile, lp);
            i++;
        }
        if (i % 2 == 1 && row != null) {
            row.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1));
        }
        content.addView(grid, MusicUi.wide());

        // your playlists
        if (!lib.playlists.isEmpty()) {
            final List<View> lists = new ArrayList<>();
            for (final Map.Entry<String, List<MusicSong>> e : lib.playlists.entrySet()) {
                final MusicMix.Mix asMix = playlistCard(e.getKey(), e.getValue());
                lists.add(MusicUi.mixCard(c, asMix,
                        () -> MusicListActivity.open(this, MusicListActivity.PLAYLIST,
                                e.getKey(), e.getKey()),
                        () -> MusicPlay.play(this, MusicMix.flow(e.getValue(), null,
                                lib.patterns, now, new java.util.Random()), 0, false,
                                e.getKey())));
            }
            content.addView(MusicUi.heading(c, "Your playlists", null, null));
            content.addView(MusicUi.shelf(c, lists));
        }

        // your artists: the ones you play most
        final Map<String, int[]> plays = new LinkedHashMap<>();
        final Map<String, MusicSong> face = new HashMap<>();
        final Map<String, String> names = new HashMap<>();
        for (final MusicSong s : lib.songs) {
            final String name = MusicGenres.firstArtist(s.artist).trim();
            final String key = MusicGenres.compact(name);
            if (key.length() < 2) {
                continue;
            }
            final int[] v = plays.computeIfAbsent(key, k -> new int[2]);
            v[0] += 1 + Math.max(0, s.plays);
            v[1]++;
            names.putIfAbsent(key, name);
            final MusicSong best = face.get(key);
            if (!s.thumbnail.isEmpty() && (best == null || s.plays > best.plays)) {
                face.put(key, s);
            }
        }
        final List<String> artists = new ArrayList<>();
        for (final Map.Entry<String, int[]> e : plays.entrySet()) {
            if (e.getValue()[1] >= 3) {
                artists.add(e.getKey());
            }
        }
        artists.sort((a, b) -> plays.get(b)[0] - plays.get(a)[0]);
        if (!artists.isEmpty()) {
            final List<View> people = new ArrayList<>();
            for (final String key : artists.subList(0, Math.min(15, artists.size()))) {
                final MusicSong f = face.get(key);
                people.add(MusicUi.artistCard(c, names.get(key), f == null ? "" : f.thumbnail,
                        () -> MusicListActivity.open(this, MusicListActivity.ARTIST, key,
                                names.get(key))));
            }
            content.addView(MusicUi.heading(c, "Your artists", null, null));
            content.addView(MusicUi.shelf(c, people));
        }

        // Home Media's albums, the ones played lately first
        final Map<String, List<MusicSong>> albums = new LinkedHashMap<>();
        for (final MusicSong s : lib.songs) {
            final String key = MusicListActivity.albumKey(s);
            if (!key.isEmpty()) {
                albums.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
            }
        }
        if (!albums.isEmpty()) {
            final List<String> keys = new ArrayList<>(albums.keySet());
            keys.sort((x, y) -> Long.compare(latest(albums.get(y)), latest(albums.get(x))));
            final List<View> covers = new ArrayList<>();
            for (final String key : keys.subList(0, Math.min(20, keys.size()))) {
                final List<MusicSong> tracks = albums.get(key);
                final MusicSong first = tracks.get(0);
                final MusicMix.Mix asMix = new MusicMix.Mix("album:" + key, first.album,
                        first.albumArtist, tracks, List.of(first.flowGroup()));
                covers.add(MusicUi.mixCard(c, asMix,
                        () -> MusicListActivity.open(this, MusicListActivity.ALBUM, key,
                                first.album),
                        () -> MusicPlay.play(this, tracks, 0, false, first.album)));
            }
            content.addView(MusicUi.heading(c, "Albums", null, null));
            content.addView(MusicUi.shelf(c, covers));
        }

        if (!lib.homeMediaProblem.isEmpty()) {
            final TextView note = MusicUi.text(c, "Home Media's music isn't in this time: "
                    + lib.homeMediaProblem, 13, false, true);
            note.setPadding(MusicUi.dp(c, 16), MusicUi.dp(c, 20), MusicUi.dp(c, 16), 0);
            content.addView(note, MusicUi.wide());
        }
        final TextView footer = MusicUi.text(c, lib.songs.size() + " songs"
                + (lib.homeMedia ? ", Home Media's music included" : ""), 13, false, true);
        footer.setPadding(MusicUi.dp(c, 16), MusicUi.dp(c, 20), MusicUi.dp(c, 16), 0);
        content.addView(footer, MusicUi.wide());
    }

    private void playMix(final MusicMix.Mix m) {
        if (MusicRadio.isRadio(m.key)) {
            MusicPlay.radio(this, m.songs, 0, false, m.title);
        } else {
            MusicPlay.play(this, m.songs, 0, false, m.title);
        }
    }

    /** When a song of these was last played or added, whichever is later. */
    private static long latest(final List<MusicSong> songs) {
        long best = 0;
        for (final MusicSong s : songs) {
            best = Math.max(best, Math.max(s.lastPlayed, s.order > (1L << 40)
                    ? (s.order - (1L << 40)) * 1000 : 0));
        }
        return best;
    }

    /** A playlist shown like a mix (its cover from its songs). */
    private static MusicMix.Mix playlistCard(final String name, final List<MusicSong> songs) {
        final Map<String, Integer> counts = new HashMap<>();
        for (final MusicSong s : songs) {
            counts.merge(s.flowGroup(), 1, Integer::sum);
        }
        String top = MusicGenres.OTHER;
        for (final Map.Entry<String, Integer> e : counts.entrySet()) {
            if (!counts.containsKey(top) || e.getValue() > counts.get(top)) {
                top = e.getKey();
            }
        }
        return new MusicMix.Mix("playlist:" + name, name, songs.size() + " songs · "
                + MusicGenres.label(top), songs, List.of(top));
    }

    private static String greeting(final int hour) {
        switch (MusicSeasons.partOfDay(hour)) {
            case "morning":
                return "Good morning";
            case "afternoon":
                return "Good afternoon";
            case "evening":
                return "Good evening";
            default:
                return "Good night";
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // What is playing, at the bottom
    //////////////////////////////////////////////////////////////////////////*/

    private View miniPlayer() {
        final Context c = this;
        final LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(MusicUi.dp(c, 10), MusicUi.dp(c, 8), MusicUi.dp(c, 6), MusicUi.dp(c, 8));
        bar.setBackgroundColor(MusicUi.color(c, R.attr.colorPrimary));
        bar.setElevation(MusicUi.dp(c, 8));
        miniPicture = MusicUi.image(c, null, 44, 4);
        bar.addView(miniPicture);
        final LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(MusicUi.dp(c, 10), 0, MusicUi.dp(c, 6), 0);
        miniTitle = MusicUi.oneLine(MusicUi.text(c, "", 14, true, false));
        miniArtist = MusicUi.oneLine(MusicUi.text(c, "", 12, false, true));
        texts.addView(miniTitle);
        texts.addView(miniArtist);
        bar.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT,
                1));
        miniPlay = MusicUi.iconButton(c, R.drawable.ic_play_arrow, getString(R.string.play), 48);
        bar.addView(miniPlay);
        final ImageButton next = MusicUi.iconButton(c, R.drawable.ic_next, "Next", 48);
        bar.addView(next);
        MusicUi.clickable(bar);
        bar.setOnClickListener(v -> startActivity(new Intent(this, NowPlayingActivity.class)));
        miniPlay.setOnClickListener(v -> {
            final Player p = link.player();
            if (p != null) {
                p.playPause();
            }
        });
        next.setOnClickListener(v -> {
            final Player p = link.player();
            if (p != null) {
                p.playNext();
            }
        });
        bar.setVisibility(View.GONE);
        mini = bar;
        return bar;
    }

    private void onTick(@Nullable final Player player) {
        final PlayQueueItem item = player == null ? null : player.getCurrentItem();
        if (item == null) {
            mini.setVisibility(View.GONE);
            return;
        }
        mini.setVisibility(View.VISIBLE);
        if (!item.getUrl().equals(miniUrl)) {
            miniUrl = item.getUrl();
            final MusicSong s = RadioQueue.song(item.getServiceId(), item.getUrl());
            miniTitle.setText(s != null ? s.name : item.getTitle());
            miniArtist.setText(s != null ? s.artist : item.getUploader());
            CoilHelper.INSTANCE.loadThumbnail(miniPicture, item.getThumbnails());
        }
        final boolean playing = player.isPlaying();
        miniPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play_arrow);
        miniPlay.setContentDescription(getString(playing ? R.string.pause : R.string.play));
    }
}

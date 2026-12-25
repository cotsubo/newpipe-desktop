package org.schabi.newpipe.music;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import org.schabi.newpipe.R;
import org.schabi.newpipe.database.stream.model.StreamEntity;
import org.schabi.newpipe.local.dialog.PlaylistDialog;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ThemeHelper;
import org.schabi.newpipe.util.external_communication.ShareUtils;
import org.schabi.newpipe.util.image.CoilHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The music player's views: cards, rows, tiles, shelves, and a song's menu. */
final class MusicUi {
    private MusicUi() {
    }

    static int dp(final Context c, final float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    static int color(final Context c, final int attr) {
        return ThemeHelper.resolveColorFromAttr(c, attr);
    }

    static int accent(final Context c) {
        return color(c, android.R.attr.colorAccent);
    }

    static TextView text(final Context c, final CharSequence s, final float sp,
                         final boolean bold, final boolean secondary) {
        final TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) {
            t.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        }
        t.setTextColor(color(c, secondary ? android.R.attr.textColorSecondary
                : android.R.attr.textColorPrimary));
        return t;
    }

    static TextView oneLine(final TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    /** A screen: NewPipe's toolbar on top, then the content. */
    static LinearLayout screen(final AppCompatActivity a, final String title) {
        final LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        final View bar = a.getLayoutInflater().inflate(R.layout.toolbar_layout, root, false);
        root.addView(bar);
        a.setSupportActionBar((Toolbar) bar.findViewById(R.id.toolbar));
        final ActionBar ab = a.getSupportActionBar();
        if (ab != null) {
            ab.setDisplayHomeAsUpEnabled(true);
            ab.setTitle(title);
        }
        return root;
    }

    static LinearLayout.LayoutParams wide() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** Rounded corners (a circle when {@code radiusDp} is negative). */
    static void round(final View v, final float radiusDp) {
        final float r = radiusDp < 0 ? -1 : dp(v.getContext(), radiusDp);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(final View view, final Outline outline) {
                if (r < 0) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                } else {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
                }
            }
        });
        v.setClipToOutline(true);
    }

    static ImageView image(final Context c, @Nullable final String url, final int sizeDp,
                           final float radiusDp) {
        final ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        round(iv, radiusDp);
        CoilHelper.INSTANCE.loadThumbnail(iv, url == null || url.isEmpty() ? null : url);
        return iv;
    }

    static ImageButton iconButton(final Context c, @DrawableRes final int icon,
                                  final String description, final int sizeDp) {
        final ImageButton b = new ImageButton(c);
        b.setImageResource(icon);
        b.setContentDescription(description);
        final TypedValue tv = new TypedValue();
        c.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv,
                true);
        b.setBackgroundResource(tv.resourceId);
        b.setImageTintList(ColorStateList.valueOf(color(c, android.R.attr.textColorPrimary)));
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return b;
    }

    static void clickable(final View v) {
        final TypedValue tv = new TypedValue();
        v.getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv,
                true);
        v.setForeground(v.getContext().getDrawable(tv.resourceId));
        v.setClickable(true);
        v.setFocusable(true);
    }

    /** A colour for each genre (tiles, mix covers). */
    static int genreColor(final String group) {
        switch (group) {
            case MusicGenres.CHRISTMAS:
            case MusicGenres.CHRISTMAS_POPULAR:
                return 0xFFB71C1C;
            case MusicGenres.CHRISTMAS_SACRED:
                return 0xFF1B5E20;
            case MusicGenres.EASTER:
                return 0xFF8E7CC3;
            case MusicGenres.THANKSGIVING:
                return 0xFFBF6A1F;
            case MusicGenres.HALLOWEEN:
                return 0xFFE65100;
            case MusicGenres.NEW_YEAR:
                return 0xFF283593;
            case MusicGenres.PATRIOTIC:
                return 0xFF0D47A1;
            case MusicGenres.WORSHIP:
                return 0xFF5E35B1;
            case MusicGenres.HYMNS:
                return 0xFF00695C;
            case MusicGenres.GOSPEL:
                return 0xFFAD8B00;
            case MusicGenres.COUNTRY:
                return 0xFF8D5524;
            case MusicGenres.FOLK:
                return 0xFF558B2F;
            case MusicGenres.OLDIES:
                return 0xFFC2185B;
            case MusicGenres.ROCK:
                return 0xFF7F0000;
            case MusicGenres.POP:
                return 0xFFD81B60;
            case MusicGenres.HIPHOP:
                return 0xFFEF6C00;
            case MusicGenres.RNB:
                return 0xFF6A1B9A;
            case MusicGenres.JAZZ:
                return 0xFF1A237E;
            case MusicGenres.CLASSICAL:
                return 0xFF455A64;
            case MusicGenres.INSTRUMENTAL:
                return 0xFF37474F;
            case MusicGenres.SOUNDTRACK:
                return 0xFF311B92;
            case MusicGenres.KIDS:
                return 0xFFF9A825;
            case MusicGenres.LATIN:
                return 0xFFE53935;
            case MusicGenres.ELECTRONIC:
                return 0xFF00838F;
            default:
                return 0xFF616161;
        }
    }

    /** Black or white, whichever reads on {@code background} (the accent is white in some themes). */
    static int onColor(final int background) {
        return androidx.core.graphics.ColorUtils.calculateLuminance(background) > .5
                ? Color.BLACK : Color.WHITE;
    }

    static GradientDrawable gradient(final int color, final float radiusPx) {
        final GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{color, darker(color)});
        g.setCornerRadius(radiusPx);
        return g;
    }

    static int darker(final int color) {
        return Color.rgb((int) (Color.red(color) * .55), (int) (Color.green(color) * .55),
                (int) (Color.blue(color) * .55));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Cards, tiles, rows
    //////////////////////////////////////////////////////////////////////////*/

    /** A section's heading, with an optional "See all" on the right. */
    static View heading(final Context c, final String title, @Nullable final String action,
                        @Nullable final Runnable onAction) {
        final LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 16), dp(c, 20), dp(c, 8), dp(c, 8));
        final TextView t = text(c, title, 20, true, false);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (action != null && onAction != null) {
            final TextView a = text(c, action, 14, true, false);
            a.setTextColor(accent(c));
            a.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));
            clickable(a);
            a.setOnClickListener(v -> onAction.run());
            row.addView(a, wrap());
        }
        return row;
    }

    /** A row of cards that scrolls sideways. */
    static View shelf(final Context c, final List<View> cards) {
        final HorizontalScrollView scroll = new HorizontalScrollView(c);
        scroll.setHorizontalScrollBarEnabled(false);
        final LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        for (final View card : cards) {
            row.addView(card);
        }
        scroll.addView(row);
        return scroll;
    }

    /**
     * A mix's cover: the first four songs' pictures, two by two, under the genre's colour, with
     * the mix's name on it.
     */
    static View mixCover(final Context c, final MusicMix.Mix mix, final int sizeDp) {
        final FrameLayout frame = new FrameLayout(c);
        final int size = dp(c, sizeDp);
        frame.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        final String group = mix.groups.isEmpty() ? MusicGenres.OTHER : mix.groups.get(0);
        frame.setBackground(gradient(genreColor(group), dp(c, 8)));
        round(frame, 8);
        final List<MusicSong> pictures = new ArrayList<>();
        for (final MusicSong s : mix.songs) {
            if (!s.thumbnail.isEmpty() && pictures.size() < 4) {
                pictures.add(s);
            }
        }
        if (pictures.size() >= 4) {
            final GridLayout grid = new GridLayout(c);
            grid.setColumnCount(2);
            grid.setRowCount(2);
            for (final MusicSong s : pictures) {
                final ImageView iv = new ImageView(c);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                final GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
                lp.width = size / 2;
                lp.height = size / 2;
                iv.setLayoutParams(lp);
                CoilHelper.INSTANCE.loadThumbnail(iv, s.thumbnail);
                grid.addView(iv);
            }
            grid.setAlpha(.55f);
            frame.addView(grid, new FrameLayout.LayoutParams(size, size));
        } else if (!pictures.isEmpty()) {
            final ImageView iv = new ImageView(c);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            CoilHelper.INSTANCE.loadThumbnail(iv, pictures.get(0).thumbnail);
            iv.setAlpha(.55f);
            frame.addView(iv, new FrameLayout.LayoutParams(size, size));
        }
        final TextView name = text(c, mix.title, sizeDp >= 140 ? 18 : 15, true, false);
        name.setTextColor(Color.WHITE);
        name.setShadowLayer(dp(c, 3), 0, dp(c, 1), 0xAA000000);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(dp(c, 10), dp(c, 10), dp(c, 10), dp(c, 10));
        final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        frame.addView(name, lp);
        return frame;
    }

    /** A mix on a shelf: its cover, and under it who is in it. */
    static View mixCard(final Context c, final MusicMix.Mix mix, final Runnable open,
                        final Runnable play) {
        final LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(c, 4), 0, dp(c, 4), 0);
        final int w = 150;
        card.addView(mixCover(c, mix, w));
        final TextView sub = text(c, mix.subtitle, 12, false, true);
        sub.setMaxLines(2);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(0, dp(c, 6), 0, 0);
        card.addView(sub, new LinearLayout.LayoutParams(dp(c, w),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        clickable(card);
        card.setOnClickListener(v -> open.run());
        card.setOnLongClickListener(v -> {
            play.run();
            return true;
        });
        card.setContentDescription(mix.title + ". " + mix.subtitle);
        return card;
    }

    /** A song on a shelf (recently played). */
    static View songCard(final Context c, final MusicSong s, final Runnable play,
                         final Runnable more) {
        final LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(c, 4), 0, dp(c, 4), 0);
        final int w = 120;
        card.addView(image(c, s.thumbnail, w, 6));
        final TextView name = oneLine(text(c, s.name, 13, true, false));
        name.setPadding(0, dp(c, 6), 0, 0);
        card.addView(name, new LinearLayout.LayoutParams(dp(c, w),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        final TextView who = oneLine(text(c, s.artist, 12, false, true));
        card.addView(who, new LinearLayout.LayoutParams(dp(c, w),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        clickable(card);
        card.setOnClickListener(v -> play.run());
        card.setOnLongClickListener(v -> {
            more.run();
            return true;
        });
        return card;
    }

    /** An artist on a shelf: a round picture and the name. */
    static View artistCard(final Context c, final String artist, final String picture,
                           final Runnable open) {
        final LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(c, 6), 0, dp(c, 6), 0);
        card.addView(image(c, picture, 104, -1));
        final TextView name = text(c, artist, 13, true, false);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(0, dp(c, 6), 0, 0);
        card.addView(name, new LinearLayout.LayoutParams(dp(c, 108),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        clickable(card);
        card.setOnClickListener(v -> open.run());
        return card;
    }

    /** A genre's tile: its colour, its name and how many songs. */
    static View genreTile(final Context c, final String genre, final int count,
                          final boolean outOfSeason, final Runnable open) {
        final FrameLayout tile = new FrameLayout(c);
        tile.setBackground(gradient(genreColor(genre), dp(c, 8)));
        if (outOfSeason) {
            tile.setAlpha(.6f);
        }
        round(tile, 8);
        final LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(c, 12), dp(c, 12), dp(c, 12), dp(c, 12));
        final TextView name = text(c, MusicGenres.label(genre), 16, true, false);
        name.setTextColor(Color.WHITE);
        texts.addView(name);
        final TextView n = text(c, count + (count == 1 ? " song" : " songs")
                + (outOfSeason ? " · not in season" : ""), 12, false, false);
        n.setTextColor(0xDDFFFFFF);
        texts.addView(n);
        tile.addView(texts);
        clickable(tile);
        tile.setOnClickListener(v -> open.run());
        tile.setContentDescription(MusicGenres.label(genre) + ", " + count + " songs");
        return tile;
    }

    /** A song in a list: picture, name, artist · length, and a ⋮ for its menu. */
    static View songRow(final Context c, final MusicSong s, final boolean playing,
                        @Nullable final String extra, final Runnable play, final Runnable more) {
        final LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 16), dp(c, 6), dp(c, 4), dp(c, 6));
        row.addView(image(c, s.thumbnail, 52, 4));
        final LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(c, 12), 0, dp(c, 4), 0);
        final TextView name = oneLine(text(c, s.name, 15, playing, false));
        if (playing) {
            name.setTextColor(accent(c));
        }
        texts.addView(name);
        // (first: at the end of the line a narrow screen would cut it off)
        final StringBuilder sub = new StringBuilder(s.fresh ? "New · " : "").append(s.artist);
        if (s.duration > 0) {
            sub.append(" · ").append(Localization.getDurationString(s.duration));
        }
        if (extra != null && !extra.isEmpty()) {
            sub.append(" · ").append(extra);
        }
        texts.addView(oneLine(text(c, sub, 13, false, true)));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT,
                1));
        final ImageButton dots = iconButton(c, R.drawable.ic_more_vert, "More", 44);
        dots.setOnClickListener(v -> more.run());
        row.addView(dots);
        clickable(row);
        row.setOnClickListener(v -> play.run());
        row.setOnLongClickListener(v -> {
            more.run();
            return true;
        });
        return row;
    }

    /** A button with an icon and words: accent-filled (main) or outlined. */
    static TextView pill(final Context c, final String label, @DrawableRes final int icon,
                         final boolean main) {
        final TextView b = text(c, label, 15, true, false);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(c, 18), dp(c, 10), dp(c, 20), dp(c, 10));
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(c, 24));
        final int accent = accent(c);
        final int onAccent = onColor(accent);
        if (main) {
            bg.setColor(accent);
            b.setTextColor(onAccent);
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(dp(c, 1), color(c, android.R.attr.textColorSecondary));
        }
        b.setBackground(bg);
        if (icon != 0) {
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
            b.setCompoundDrawablePadding(dp(c, 6));
            b.setCompoundDrawableTintList(ColorStateList.valueOf(main ? onAccent
                    : color(c, android.R.attr.textColorPrimary)));
        }
        clickable(b);
        return b;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // A song's menu
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * Long-press or ⋮ on a song: what fits a song in your music. {@code fromHere} plays the
     * list from this song; {@code changed} runs after its genre was changed.
     */
    static void songMenu(final AppCompatActivity a, final MusicSong s,
                         @Nullable final Runnable fromHere, final Runnable changed) {
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        if (fromHere != null) {
            labels.add("Play from here");
            actions.add(fromHere);
        }
        labels.add("Play next");
        actions.add(() -> MusicPlay.enqueue(a, List.of(s), true));
        labels.add("Add to queue");
        actions.add(() -> MusicPlay.enqueue(a, List.of(s), false));
        labels.add("Song radio (" + MusicGenres.label(s.flowGroup()) + ")");
        actions.add(() -> radio(a, s));
        final String artist = MusicGenres.compact(MusicGenres.firstArtist(s.artist));
        if (!s.fresh || hasArtist(artist)) {        // (a new song's: when you have others by them)
            labels.add("Go to " + s.artist);
            actions.add(() -> MusicListActivity.open(a, MusicListActivity.ARTIST, artist,
                    s.artist));
        }
        labels.add("Change genre (now " + MusicGenres.label(s.genre) + ")");
        actions.add(() -> changeGenre(a, s, changed));
        labels.add(a.getString(R.string.add_to_playlist));
        actions.add(() -> PlaylistDialog.createCorrespondingDialog(a,
                List.of(new StreamEntity(MusicPlay.items(List.of(s)).get(0))),
                dialog -> dialog.show(a.getSupportFragmentManager(), "MusicAddToPlaylist")));
        labels.add(s.serviceId == MusicLibrary.HOME_MEDIA ? "Song page" : "Video page");
        actions.add(() -> NavigationHelper.openVideoDetail(a, s.serviceId, s.url, s.title,
                null, false));
        labels.add(a.getString(R.string.share));
        actions.add(() -> ShareUtils.shareText(a, s.title, s.url,
                MusicPlay.items(List.of(s)).get(0).getThumbnails()));
        new AlertDialog.Builder(a)
                .setTitle(s.name + " · " + s.artist)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private static boolean hasArtist(final String key) {
        final MusicLibrary.Snapshot lib = MusicLibrary.current();
        if (lib != null) {
            for (final MusicSong s : lib.songs) {
                if (key.equals(MusicGenres.compact(MusicGenres.firstArtist(s.artist)))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** This song, then a mix of its genre and the ones like it, with new songs among yours. */
    static void radio(final Activity a, final MusicSong s) {
        final MusicLibrary.Snapshot lib = MusicLibrary.current();
        if (lib == null) {
            return;
        }
        final String group = MusicGenres.isHoliday(s.flowGroup())
                ? MusicGenres.holidayOf(s.flowGroup()) : s.flowGroup();
        final MusicMix.Mix mix = MusicMix.genre(group, lib.songs, lib.patterns,
                System.currentTimeMillis(), java.time.ZoneId.systemDefault(),
                new java.util.Random());
        final List<MusicSong> songs = new ArrayList<>();
        songs.add(s);
        for (final MusicSong o : mix.songs) {
            if (o != s) {
                songs.add(o);
            }
        }
        MusicPlay.radio(a, songs, 0, false, s.name + " radio");
    }

    /** Lets you put a song in another genre, or say it isn't music. */
    static void changeGenre(final Activity a, final MusicSong s, final Runnable changed) {
        final List<String> keys = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        for (final MusicGenres.Genre g : MusicGenres.ALL) {
            keys.add(g.key);
            labels.add(g.label);
        }
        keys.add(MusicGenres.NOT_MUSIC);
        labels.add("Not music (leave it out)");
        keys.add("");
        labels.add("Let NewPipe Sync decide");
        int checked = keys.indexOf(s.override.isEmpty() ? s.genre : s.override);
        new AlertDialog.Builder(a)
                .setTitle("Genre of " + s.name)
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                    d.dismiss();
                    PlayLog.choose(a, s.id(), keys.get(which));
                    RadioQueue.chosen(s.id(), keys.get(which));
                    MusicLibrary.stale();
                    Toast.makeText(a, keys.get(which).isEmpty() ? "NewPipe Sync decides again"
                            : "Now in " + (MusicGenres.NOT_MUSIC.equals(keys.get(which))
                            ? "nothing: not music" : MusicGenres.label(keys.get(which))),
                            Toast.LENGTH_SHORT).show();
                    changed.run();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** The genres in the order the front page shows them: in season first, then by songs. */
    static List<String> genreOrder(final Map<String, Integer> counts,
                                   final Map<String, Double> holidays) {
        final List<String> inSeason = new ArrayList<>();
        final List<String> rest = new ArrayList<>();
        final List<String> outOfSeason = new ArrayList<>();
        for (final String g : counts.keySet()) {
            final MusicGenres.Genre genre = MusicGenres.get(g);
            if (genre != null && genre.holiday) {
                (holidays.containsKey(g) ? inSeason : outOfSeason).add(g);
            } else {
                rest.add(g);
            }
        }
        rest.sort((x, y) -> {
            if (MusicGenres.OTHER.equals(x)) {
                return 1;
            }
            if (MusicGenres.OTHER.equals(y)) {
                return -1;
            }
            return counts.get(y) - counts.get(x);
        });
        final List<String> out = new ArrayList<>(inSeason);
        out.addAll(rest);
        out.addAll(outOfSeason);
        return out;
    }
}

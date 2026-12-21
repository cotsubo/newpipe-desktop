package org.schabi.newpipe.music;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.ColorUtils;

import com.google.android.exoplayer2.ExoPlayer;

import org.schabi.newpipe.R;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ServiceHelper;
import org.schabi.newpipe.util.ThemeHelper;
import org.schabi.newpipe.util.image.CoilHelper;

import java.util.List;

/**
 * Now Playing: the song that plays in NewPipe's player, big, with its picture, the time bar,
 * shuffle, previous, play, next and repeat, and what comes next (tap one to play it). Opens when
 * the music player starts something, and from its bar at the bottom.
 */
public final class NowPlayingActivity extends AppCompatActivity {
    private static final int UP_NEXT_SHOWN = 25;

    private MusicPlay.Link link;
    private LinearLayout root;
    private TextView fromView;
    private ImageView picture;
    private TextView titleView;
    private TextView artistView;
    private TextView genreView;
    private SeekBar seek;
    private TextView position;
    private TextView length;
    private ImageButton shuffle;
    private ImageButton playPause;
    private ImageButton repeat;
    private LinearLayout upNext;
    private TextView upNextHeading;
    private boolean seeking;
    private String shownUrl = "";
    private String shownQueue = "";
    private boolean everPlayed;
    @Nullable
    private MusicSong song;

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this, ServiceHelper.getSelectedServiceId(this));
        super.onCreate(savedInstanceState);
        final Context c = this;
        root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        // top: close, where it plays from, the queue, more
        final LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(MusicUi.dp(c, 4), MusicUi.dp(c, 4), MusicUi.dp(c, 4), 0);
        final ImageButton close = MusicUi.iconButton(c, R.drawable.ic_expand_more, "Close", 48);
        close.setOnClickListener(v -> finish());
        top.addView(close);
        final LinearLayout from = new LinearLayout(c);
        from.setOrientation(LinearLayout.VERTICAL);
        from.setGravity(Gravity.CENTER_HORIZONTAL);
        final TextView playingFrom = MusicUi.text(c, "PLAYING FROM", 11, true, true);
        playingFrom.setLetterSpacing(.1f);
        from.addView(playingFrom);
        fromView = MusicUi.oneLine(MusicUi.text(c, "", 14, true, false));
        from.addView(fromView);
        top.addView(from, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT,
                1));
        final ImageButton queue = MusicUi.iconButton(c, R.drawable.ic_list,
                getString(R.string.title_activity_play_queue), 48);
        queue.setOnClickListener(v -> NavigationHelper.openPlayQueue(this));
        top.addView(queue);
        final ImageButton more = MusicUi.iconButton(c, R.drawable.ic_more_vert, "More", 48);
        more.setOnClickListener(this::more);
        top.addView(more);
        root.addView(top, MusicUi.wide());

        final ScrollView scroll = new ScrollView(c);
        final LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(MusicUi.dp(c, 24), MusicUi.dp(c, 12), MusicUi.dp(c, 24),
                MusicUi.dp(c, 24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));

        // the picture, square
        final Square square = new Square(c);
        picture = new ImageView(c);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        square.addView(picture, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        MusicUi.round(square, 10);
        square.setElevation(MusicUi.dp(c, 6));
        final LinearLayout.LayoutParams sq = MusicUi.wide();
        sq.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(square, sq);

        // what it is
        titleView = MusicUi.text(c, "", 22, true, false);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        titleView.setMarqueeRepeatLimit(-1);
        titleView.setSelected(true);
        titleView.setPadding(0, MusicUi.dp(c, 22), 0, 0);
        body.addView(titleView, MusicUi.wide());
        artistView = MusicUi.oneLine(MusicUi.text(c, "", 16, false, true));
        body.addView(artistView, MusicUi.wide());
        genreView = MusicUi.text(c, "", 12, true, false);
        genreView.setPadding(0, MusicUi.dp(c, 6), 0, 0);
        genreView.setTextColor(MusicUi.accent(c));
        body.addView(genreView, MusicUi.wide());

        // the time bar
        seek = new SeekBar(c);
        seek.setPadding(0, MusicUi.dp(c, 16), 0, MusicUi.dp(c, 4));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(final SeekBar bar, final int progress,
                                          final boolean fromUser) {
                if (fromUser) {
                    position.setText(Localization.getDurationString(progress / 1000));
                }
            }

            @Override
            public void onStartTrackingTouch(final SeekBar bar) {
                seeking = true;
            }

            @Override
            public void onStopTrackingTouch(final SeekBar bar) {
                seeking = false;
                final Player p = link.player();
                if (p != null) {
                    p.seekTo(bar.getProgress());
                }
            }
        });
        body.addView(seek, MusicUi.wide());
        final LinearLayout times = new LinearLayout(c);
        times.setOrientation(LinearLayout.HORIZONTAL);
        position = MusicUi.text(c, "0:00", 12, false, true);
        length = MusicUi.text(c, "", 12, false, true);
        length.setGravity(Gravity.END);
        times.addView(position, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        times.addView(length, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        body.addView(times, MusicUi.wide());

        // the buttons
        final LinearLayout controls = new LinearLayout(c);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        controls.setPadding(0, MusicUi.dp(c, 8), 0, MusicUi.dp(c, 8));
        shuffle = MusicUi.iconButton(c, R.drawable.ic_shuffle, "Shuffle", 48);
        final ImageButton previous = MusicUi.iconButton(c, R.drawable.ic_previous,
                "Previous", 56);
        playPause = MusicUi.iconButton(c, R.drawable.ic_play_arrow, getString(R.string.play),
                72);
        final GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(MusicUi.accent(c));
        playPause.setBackground(circle);
        playPause.setImageTintList(android.content.res.ColorStateList.valueOf(
                MusicUi.onColor(MusicUi.accent(c))));
        final ImageButton next = MusicUi.iconButton(c, R.drawable.ic_next, "Next", 56);
        repeat = MusicUi.iconButton(c, com.google.android.exoplayer2.ui.R.drawable
                .exo_controls_repeat_off, "Repeat", 48);
        for (final View v : new View[]{shuffle, previous, playPause, next, repeat}) {
            final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
            lp.setMargins(MusicUi.dp(c, 6), 0, MusicUi.dp(c, 6), 0);
            controls.addView(v, lp);
        }
        body.addView(controls, MusicUi.wide());
        shuffle.setOnClickListener(v -> act(Player::toggleShuffleModeEnabled));
        previous.setOnClickListener(v -> act(Player::playPrevious));
        playPause.setOnClickListener(v -> act(Player::playPause));
        next.setOnClickListener(v -> act(Player::playNext));
        repeat.setOnClickListener(v -> act(Player::cycleNextRepeatMode));

        // up next
        upNextHeading = MusicUi.text(c, "Up next", 18, true, false);
        upNextHeading.setPadding(0, MusicUi.dp(c, 20), 0, MusicUi.dp(c, 6));
        body.addView(upNextHeading, MusicUi.wide());
        upNext = new LinearLayout(c);
        upNext.setOrientation(LinearLayout.VERTICAL);
        body.addView(upNext, MusicUi.wide());

        setContentView(root);
        link = new MusicPlay.Link(this, this::onTick);
    }

    @Override
    protected void onStart() {
        super.onStart();
        link.start();
    }

    @Override
    protected void onStop() {
        link.stop();
        super.onStop();
    }

    private interface Action {
        void run(Player p);
    }

    private void act(final Action action) {
        final Player p = link.player();
        if (p != null) {
            action.run(p);
        }
    }

    private void more(final View anchor) {
        final PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, "Play with video");
        if (song != null) {
            menu.getMenu().add(0, 2, 1, "This song…");
        }
        menu.getMenu().add(0, 3, 2, getString(R.string.title_activity_play_queue));
        menu.setOnMenuItemClickListener(item -> {
            final Player p = link.player();
            if (item.getItemId() == 1 && p != null && p.getPlayQueue() != null) {
                p.setRecovery();
                NavigationHelper.playOnMainPlayer(this, p.getPlayQueue(), true);
            } else if (item.getItemId() == 2 && song != null) {
                MusicUi.songMenu(this, song, null, () -> { });
            } else if (item.getItemId() == 3) {
                NavigationHelper.openPlayQueue(this);
            }
            return true;
        });
        menu.show();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Following the player
    //////////////////////////////////////////////////////////////////////////*/

    private void onTick(@Nullable final Player player) {
        final PlayQueueItem item = player == null ? null : player.getCurrentItem();
        if (item == null) {
            if (everPlayed) {
                finish();           // the player was closed
                return;
            }
            fromView.setText(MusicPlay.from.isEmpty() ? "Music" : MusicPlay.from);
            if (shownUrl.isEmpty()) {
                titleView.setText("Starting…");
            }
            return;
        }
        everPlayed = true;
        fromView.setText(MusicPlay.from.isEmpty() ? getString(R.string.title_activity_play_queue)
                : MusicPlay.from);
        if (!item.getUrl().equals(shownUrl)) {
            shownUrl = item.getUrl();
            final MusicLibrary.Snapshot lib = MusicLibrary.current();
            song = lib == null ? null : lib.find(item.getServiceId(), item.getUrl());
            titleView.setText(song != null ? song.name : item.getTitle());
            artistView.setText(song != null ? song.artist : item.getUploader());
            genreView.setText(song != null ? MusicGenres.label(song.flowGroup()) : "");
            genreView.setVisibility(song != null ? View.VISIBLE : View.GONE);
            CoilHelper.INSTANCE.loadThumbnail(picture, item.getThumbnails());
            tint(song == null ? MusicGenres.OTHER : song.flowGroup());
        }
        final ExoPlayer exo = player.getExoPlayer();
        if (exo != null) {
            final long duration = exo.getDuration();
            final long at = exo.getCurrentPosition();
            if (duration > 0) {
                seek.setMax((int) duration);
                length.setText(Localization.getDurationString(duration / 1000));
            }
            if (!seeking) {
                seek.setProgress((int) Math.max(0, at));
                position.setText(Localization.getDurationString(Math.max(0, at) / 1000));
            }
            shuffle.setAlpha(exo.getShuffleModeEnabled() ? 1f : .4f);
        }
        final boolean playing = player.isPlaying();
        playPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play_arrow);
        playPause.setContentDescription(getString(playing ? R.string.pause : R.string.play));
        switch (player.getRepeatMode()) {
            case com.google.android.exoplayer2.Player.REPEAT_MODE_ONE:
                repeat.setImageResource(com.google.android.exoplayer2.ui.R.drawable
                        .exo_controls_repeat_one);
                break;
            case com.google.android.exoplayer2.Player.REPEAT_MODE_ALL:
                repeat.setImageResource(com.google.android.exoplayer2.ui.R.drawable
                        .exo_controls_repeat_all);
                break;
            default:
                repeat.setImageResource(com.google.android.exoplayer2.ui.R.drawable
                        .exo_controls_repeat_off);
                break;
        }
        showUpNext(player.getPlayQueue());
    }

    private void showUpNext(@Nullable final PlayQueue queue) {
        if (queue == null) {
            return;
        }
        final List<PlayQueueItem> items = queue.getStreams();
        final int index = queue.getIndex();
        final String signature = index + ":" + items.size() + ":"
                + (items.isEmpty() ? "" : items.get(items.size() - 1).getUrl());
        if (signature.equals(shownQueue)) {
            return;
        }
        shownQueue = signature;
        upNext.removeAllViews();
        final MusicLibrary.Snapshot lib = MusicLibrary.current();
        int shown = 0;
        for (int i = index + 1; i < items.size() && shown < UP_NEXT_SHOWN; i++, shown++) {
            final PlayQueueItem next = items.get(i);
            MusicSong s = lib == null ? null : lib.find(next.getServiceId(), next.getUrl());
            if (s == null) {
                s = new MusicSong(next.getServiceId(), next.getUrl(), next.getTitle(),
                        next.getUploader());
                s.name = next.getTitle();
                s.artist = next.getUploader();
                s.duration = next.getDuration();
                if (!next.getThumbnails().isEmpty()) {
                    s.thumbnail = next.getThumbnails().get(0).getUrl();
                }
            }
            final MusicSong row = s;
            upNext.addView(MusicUi.songRow(this, row, false,
                    MusicGenres.label(row.flowGroup()),
                    () -> act(p -> p.selectQueueItem(next)),
                    () -> MusicUi.songMenu(this, row, () -> act(p -> p.selectQueueItem(next)),
                            () -> { })));
        }
        upNextHeading.setVisibility(shown == 0 ? View.GONE : View.VISIBLE);
    }

    /** A wash of the genre's colour at the top, into the page's own colour. */
    private void tint(final String group) {
        final int page = MusicUi.color(this, android.R.attr.windowBackground);
        final int top = ColorUtils.blendARGB(page, MusicUi.genreColor(group), .35f);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, page, page}));
    }

    /** As tall as it is wide, at most half the screen's height. */
    private static final class Square extends FrameLayout {
        Square(final Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(final int widthSpec, final int heightSpec) {
            final int width = MeasureSpec.getSize(widthSpec);
            final int most = (int) (getResources().getDisplayMetrics().heightPixels * .5f);
            final int size = Math.min(width, most);
            final int spec = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY);
            super.onMeasure(spec, spec);
        }
    }
}

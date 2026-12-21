package org.schabi.newpipe.menus;

import android.content.Context;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.localization.DateWrapper;
import org.schabi.newpipe.extractor.services.home.HomeMusic;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.info_list.dialog.StreamDialogDefaultEntry;
import org.schabi.newpipe.info_list.dialog.StreamDialogEntry;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.SparseItemUtil;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * NewPipe Sync: every long-press menu shows what fits the thing held, and each entry works.
 * NewPipe's menus were made for YouTube and the like; Home Media's movies, shows and songs and
 * the Internet Archive's films have no channels, so for them:
 * <ul>
 * <li>"Show channel details" is gone (it opened a broken page: no channel there). A Home Media
 * song has "Go to album" instead, an episode "Go to show".</li>
 * <li>"Open in browser" on Home Media says where it opens: "Open in Jellyfin".</li>
 * <li>A Home Media song or episode is added to "a Home Media playlist" (only movies go in a
 * movie series).</li>
 * </ul>
 * For everyone: a live stream has no Download or Save to Home Media (neither works on something
 * still going); a premiere or stream still to come has nothing that plays, downloads or marks it
 * (only Add to playlist, Share, Open in browser, the channel); a song (sound only) is "Mark as
 * played", not watched. Applied in
 * {@code InfoItemDialog.Builder.create()} (every stream's long-press menu: lists, playlists,
 * history, the feed) and in the play queue's item menu (android/apply.py).
 */
public final class MenuFit {
    private static final String TAG = "MenuFit";
    /** An episode's line in Home Media's lists: "Show · S1 E2". */
    private static final Pattern EPISODE = Pattern.compile(".* · S\\d+ E\\d+$");

    private MenuFit() {
    }

    /** Whether this service has channels to show (Home Media and the Internet Archive don't). */
    public static boolean hasChannels(final int serviceId) {
        try {
            final StreamingService service = NewPipe.getService(serviceId);
            return service.getChannelLHFactory() != null;
        } catch (final Exception e) {
            return false;
        }
    }

    private static boolean isLive(@Nullable final StreamType type) {
        return type == StreamType.LIVE_STREAM || type == StreamType.AUDIO_LIVE_STREAM;
    }

    /** A premiere or live stream still to come ("2 days from now" in the feed). */
    private static boolean isUpcoming(@NonNull final StreamInfoItem item) {
        final DateWrapper date = item.getUploadDate();
        return date != null && !date.isApproximation()
                && date.getInstant().isAfter(Instant.now().plusSeconds(60));
    }

    private static boolean isHomeMedia(final int serviceId) {
        return serviceId == ServiceList.HomeMedia.getServiceId();
    }

    /** The stream long-press menu: takes out and changes entries so that each fits the item. */
    public static void fit(@NonNull final Context context, @NonNull final StreamInfoItem item,
                           @NonNull final List<StreamDialogEntry> entries) {
        try {
            final int service = item.getServiceId();
            final boolean channels = hasChannels(service);
            final boolean live = isLive(item.getStreamType());
            final boolean audio = item.getStreamType() == StreamType.AUDIO_STREAM;
            final boolean home = isHomeMedia(service);
            final boolean upcoming = isUpcoming(item);
            for (int i = entries.size() - 1; i >= 0; i--) {
                final int what = entries.get(i).resource;
                if (upcoming && (what == R.string.start_here_on_background
                        || what == R.string.start_here_on_popup
                        || what == R.string.enqueue_stream
                        || what == R.string.enqueue_next_stream
                        || what == R.string.download
                        || what == R.string.save_to_home_media
                        || what == R.string.mark_as_watched)) {
                    entries.remove(i);       // a premiere or stream that hasn't started yet
                } else if (what == R.string.show_channel_details && !channels) {
                    final StreamDialogEntry instead = home ? goTo(item) : null;
                    if (instead != null) {
                        entries.set(i, instead);
                    } else {
                        entries.remove(i);
                    }
                } else if (what == R.string.show_channel_details) {
                    entries.set(i, new StreamDialogEntry(R.string.show_channel_details,
                            MenuFit::showChannel));
                } else if (what == R.string.download && live) {
                    entries.remove(i);
                } else if (what == R.string.save_to_home_media && live) {
                    entries.remove(i);
                } else if (what == R.string.mark_as_watched && audio) {
                    entries.set(i, new StreamDialogEntry(R.string.npsync_mark_as_played,
                            StreamDialogDefaultEntry.MARK_AS_WATCHED.action));
                } else if (what == R.string.home_media_add_to && !mayBeMovie(item)) {
                    // only a movie can go in a movie series: a song or episode, a playlist
                    entries.set(i, new StreamDialogEntry(R.string.npsync_home_add_to_playlist,
                            StreamDialogDefaultEntry.HOME_ADD_TO.action));
                } else if (what == R.string.open_in_browser && home) {
                    entries.set(i, new StreamDialogEntry(R.string.npsync_open_in_jellyfin,
                            StreamDialogDefaultEntry.OPEN_IN_BROWSER.action));
                }
            }
        } catch (final RuntimeException e) {
            Log.w(TAG, "Couldn't fit the menu; showing NewPipe's own", e);
        }
    }

    /** The play queue's item menu (long-press a song in the queue). */
    public static void fitQueueItem(@NonNull final Menu menu, @NonNull final PlayQueueItem item) {
        final MenuItem channel = menu.findItem(R.id.menu_item_channel_details);
        if (channel != null && !hasChannels(item.getServiceId())) {
            channel.setVisible(false);
        }
        final MenuItem download = menu.findItem(R.id.menu_item_download);
        if (download != null && isLive(item.getStreamType())) {
            download.setVisible(false);
        }
    }

    /** "Show channel details", but never a broken page when no channel could be found. */
    private static void showChannel(final Fragment fragment, final StreamInfoItem item) {
        final Context context = fragment.requireContext();
        SparseItemUtil.fetchUploaderUrlIfSparse(context, item.getServiceId(), item.getUrl(),
                item.getUploaderUrl(), url -> {
                    if (url == null || url.isEmpty()) {
                        Toast.makeText(context.getApplicationContext(),
                                "No channel was found for this", Toast.LENGTH_SHORT).show();
                    } else if (fragment.isAdded()) {
                        NavigationHelper.openChannelFragment(fragment, item, url);
                    }
                });
    }

    /** A Home Media item that may be a movie: not a song, not an episode. */
    private static boolean mayBeMovie(final StreamInfoItem item) {
        final String line = item.getUploaderName() == null ? "" : item.getUploaderName();
        return item.getStreamType() != StreamType.AUDIO_STREAM && !EPISODE.matcher(line).matches();
    }

    /** "Go to album" for a Home Media song, "Go to show" for an episode; else nothing. */
    @Nullable
    private static StreamDialogEntry goTo(final StreamInfoItem item) {
        final String line = item.getUploaderName() == null ? "" : item.getUploaderName();
        if (item.getStreamType() == StreamType.AUDIO_STREAM) {
            return new StreamDialogEntry(R.string.npsync_go_to_album, MenuFit::openParent);
        }
        if (EPISODE.matcher(line).matches()) {
            return new StreamDialogEntry(R.string.npsync_go_to_show, MenuFit::openParent);
        }
        return null;
    }

    private static void openParent(final Fragment fragment, final StreamInfoItem item) {
        final Context app = fragment.requireContext().getApplicationContext();
        final Disposable ignored = Single.fromCallable(() -> {
            final String[] parent = HomeMusic.parentOf(item.getUrl());
            return parent == null ? new String[0] : parent;
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(parent -> {
                    if (parent.length < 3) {
                        Toast.makeText(app, "It isn't in an album or show on the server",
                                Toast.LENGTH_SHORT).show();
                    } else if (fragment.isAdded()) {
                        NavigationHelper.openPlaylistFragment(
                                fragment.requireActivity().getSupportFragmentManager(),
                                item.getServiceId(), parent[2], parent[1]);
                    }
                }, e -> Toast.makeText(app, "Couldn't reach the server: " + e.getMessage(),
                        Toast.LENGTH_SHORT).show());
    }
}

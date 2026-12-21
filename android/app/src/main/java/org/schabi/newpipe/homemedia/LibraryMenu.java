package org.schabi.newpipe.homemedia;

import android.app.Activity;
import android.content.Context;
import android.text.InputType;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.services.home.HomeLibrary;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;

import java.util.ArrayList;
import java.util.List;

/**
 * Putting a Home Media video where it belongs by hand, for when it didn't get there by itself:
 * long-press it (or tap "Move or add" on its page) →
 * <ul>
 *     <li><b>Move to Movies, Shows or Saved videos</b>: the laptop moves the file and the server
 *     lists it there (a film saved as a plain video, say). Saving to Home Media shows how it
 *     went.</li>
 *     <li><b>Add to a Home Media playlist or series</b>: one of the server's playlists, or, for
 *     a movie, a movie series (the row that holds a series' films in Movies), or a new one.</li>
 *     <li>inside a playlist or series: <b>Remove from this playlist or series</b>.</li>
 * </ul>
 * A whole save (a torrent of many films saved as Video) is moved from Saving to Home Media: tap
 * its row ({@link #moveSave}).
 *
 * <p>The menu entries and the page's button are android/apply.py's edits.</p>
 */
public final class LibraryMenu {
    /** Where a video can live: {the laptop's word, its name, what belongs there}. */
    private static final String[][] PLACES = {
            {"movie", "Movies", "a film: the server finds its poster, year and series"},
            {"show", "Shows", "an episode of a TV show"},
            {"video", "Saved videos", "anything else"},
    };

    private LibraryMenu() {
    }

    /** Whether videos of this service get these entries (Home Media, signed in). */
    public static boolean offered(final int serviceId) {
        return serviceId == ServiceList.HomeMedia.getServiceId() && HomeMediaConfig.isSignedIn();
    }

    /** Whether the list at this link is a playlist or movie series a video can be taken out of. */
    public static boolean takeOutOffered(final int serviceId, @Nullable final String listUrl) {
        return offered(serviceId) && HomeLibrary.canTakeOutOf(listUrl);
    }

    /** The laptop's word ("movie", "show", "video") for a row's "Home Media › Movies", or null. */
    @Nullable
    public static String placeOf(@Nullable final String where) {
        for (final String[] place : PLACES) {
            if (("Home Media › " + place[1]).equals(where)) {
                return place[0];
            }
        }
        return null;
    }

    /** The button on a Home Media video's page: both choices. */
    public static void menu(@NonNull final Activity activity, @Nullable final String url,
                            @Nullable final String name, final boolean soundOnly) {
        if (soundOnly) {
            addTo(activity, url, name);       // songs stay in Music
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle(shown(name))
                .setItems(new String[]{"Move to Movies, Shows or Saved videos…",
                        "Add to a playlist or series…"}, (d, which) -> {
                    if (which == 0) {
                        move(activity, url, name);
                    } else {
                        addTo(activity, url, name);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Move to Movies, Shows or Saved videos
    //////////////////////////////////////////////////////////////////////////*/

    public static void move(@NonNull final Activity activity, @Nullable final String url,
                            @Nullable final String name) {
        final String id = HomeLibrary.itemId(url);
        if (id == null) {
            Toast.makeText(activity, "Only a video in Home Media can be moved.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        // what it is now decides where it can go: ask the server, then offer the other places
        background(activity, () -> HomeLibrary.item(id), item -> places(activity, item));
    }

    private static void places(final Activity activity, final HomeLibrary.Item item) {
        if (item.isSound()) {
            say(activity, "Songs stay in Music", "Only videos can be moved between Movies, "
                    + "Shows and Saved videos.");
            return;
        }
        final String now = item.isMovie() ? "movie" : item.isEpisode() ? "show"
                : item.saved ? "video" : "";
        final List<String[]> choices = new ArrayList<>();
        for (final String[] place : PLACES) {
            if (!place[0].equals(now)) {
                choices.add(place);
            }
        }
        final String[] labels = new String[choices.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = choices.get(i)[1] + " — " + choices.get(i)[2];
        }
        new AlertDialog.Builder(activity)
                .setTitle("Move “" + shown(item.name) + "” to…")
                .setItems(labels, (d, which) -> {
                    switch (choices.get(which)[0]) {
                        case "movie":
                            askMovie(activity, item);
                            break;
                        case "show":
                            askShow(activity, item);
                            break;
                        default:
                            send(activity, item, "video", "", 0, 0, 0);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** A movie is found by its name and year: show what it would be filed as, to be put right. */
    private static void askMovie(final Activity activity, final HomeLibrary.Item item) {
        final LinearLayout box = box(activity);
        box.addView(note(activity, "Its name as a movie database lists it, with the year in "
                + "brackets if you know it. The server looks up its poster, genres and series "
                + "by this."));
        final EditText name = field(activity, "Name (Year)", false);
        name.setText(HomeLibrary.movieName(item.name, item.year));
        name.setSelection(name.getText().length());
        box.addView(name);
        new AlertDialog.Builder(activity)
                .setTitle("Move to Movies")
                .setView(box)
                .setPositiveButton("Move", (d, w) -> {
                    final String typed = name.getText().toString().trim();
                    send(activity, item, "movie", HomeLibrary.titleIn(typed),
                            HomeLibrary.yearIn(typed), 0, 0);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** An episode needs its show, and is best given its season and episode number. */
    private static void askShow(final Activity activity, final HomeLibrary.Item item) {
        final LinearLayout box = box(activity);
        box.addView(note(activity, "Which show is it an episode of? With the season and "
                + "episode number the server puts it in order; leave them empty if you don't "
                + "know."));
        final EditText show = field(activity, "The show's name", false);
        final EditText season = field(activity, "Season (a number)", true);
        final EditText episode = field(activity, "Episode (a number)", true);
        box.addView(show);
        box.addView(season);
        box.addView(episode);
        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Move to Shows")
                .setView(box)
                .setPositiveButton("Move", null)      // set below: stays open without a name
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    final String title = show.getText().toString().trim();
                    if (title.isEmpty()) {
                        show.setError("The show's name is needed");
                        return;
                    }
                    dialog.dismiss();
                    send(activity, item, "show", title, 0, number(season), number(episode));
                }));
        dialog.show();
    }

    private static void send(final Activity activity, final HomeLibrary.Item item,
                             final String to, final String title, final int year,
                             final int season, final int episode) {
        final Context app = activity.getApplicationContext();
        SaveToHome.moveItem(app, item.id, to, item.name, title, year, season, episode);
        new Thread(() -> {
            SaveToHome.flush(app);
            final String text = SaveToHome.allSent(app)
                    ? "Asked the laptop to move it to " + placeName(to) + ". It takes a minute "
                    + "or two; the menu's Saving to Home Media shows how it went."
                    : "Your home media server can't be reached right now. The laptop is asked "
                    + "as soon as it can be (Tailscale on, or on the home Wi-Fi).";
            activity.runOnUiThread(() ->
                    Toast.makeText(app, text, Toast.LENGTH_LONG).show());
        }, "home-library-move").start();
    }

    /** One of the three places' names, as the menu says it. */
    private static String placeName(final String to) {
        for (final String[] place : PLACES) {
            if (place[0].equals(to)) {
                return place[1];
            }
        }
        return "Home Media";
    }

    /** What a place takes. */
    public interface Chosen {
        void to(String place);
    }

    /**
     * Saving to Home Media → a finished save's row → "Move it to…": everything that save put in
     * the library goes to the place chosen (not the one it is in now, {@code where}).
     */
    public static void moveSave(@NonNull final Activity activity, @Nullable final String title,
                                @Nullable final String where, @NonNull final Chosen chosen) {
        final String now = placeOf(where);
        final List<String[]> choices = new ArrayList<>();
        for (final String[] place : PLACES) {
            if (!place[0].equals(now)) {
                choices.add(place);
            }
        }
        final String[] labels = new String[choices.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = choices.get(i)[1] + " — " + choices.get(i)[2];
        }
        new AlertDialog.Builder(activity)
                .setTitle("Move all of “" + shown(title) + "” to…")
                .setItems(labels, (d, which) -> chosen.to(choices.get(which)[0]))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Add to a playlist or movie series; take out of one
    //////////////////////////////////////////////////////////////////////////*/

    /** What the dialog is built from: the video, and what it can be added to. */
    private static final class Shelves {
        final HomeLibrary.Item item;
        final List<HomeLibrary.Shelf> list;

        Shelves(final HomeLibrary.Item item, final List<HomeLibrary.Shelf> list) {
            this.item = item;
            this.list = list;
        }
    }

    public static void addTo(@NonNull final Activity activity, @Nullable final String url,
                             @Nullable final String name) {
        final String id = HomeLibrary.itemId(url);
        if (id == null) {
            Toast.makeText(activity, "Only something in Home Media can be added.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        background(activity, () -> {
            final HomeLibrary.Item item = HomeLibrary.item(id);
            // a series row in Movies holds movies only
            return new Shelves(item, HomeLibrary.shelves(item.isMovie()));
        }, found -> shelves(activity, found));
    }

    private static void shelves(final Activity activity, final Shelves found) {
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        for (final HomeLibrary.Shelf shelf : found.list) {
            labels.add((shelf.series ? "Series: " : "Playlist: ") + shelf.name
                    + (shelf.count >= 0 ? " (" + shelf.count + ")" : ""));
            actions.add(() -> add(activity, found.item, shelf));
        }
        labels.add("New playlist…");
        actions.add(() -> askNew(activity, found, false));
        if (found.item.isMovie()) {
            labels.add("New movie series…");
            actions.add(() -> askNew(activity, found, true));
        }
        new AlertDialog.Builder(activity)
                .setTitle("Add “" + shown(found.item.name) + "” to…")
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void add(final Activity activity, final HomeLibrary.Item item,
                            final HomeLibrary.Shelf shelf) {
        background(activity, () -> HomeLibrary.add(shelf, item.id), added ->
                Toast.makeText(activity, added
                        ? "Added to " + shelf.name + "."
                        : "It is already in " + shelf.name + ".", Toast.LENGTH_LONG).show());
    }

    private static void askNew(final Activity activity, final Shelves found,
                               final boolean series) {
        final LinearLayout box = box(activity);
        box.addView(note(activity, series
                ? "A movie series is one row in Movies that opens its films in the order they "
                + "came out. It shows once it has two films."
                : "A playlist plays in the order you add to it. It shows in Home Media → "
                + "Playlists."));
        final EditText name = field(activity, series ? "The series' name" : "The playlist's name",
                false);
        box.addView(name);
        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(series ? "New movie series" : "New playlist")
                .setView(box)
                .setPositiveButton("Make it", null)   // set below: stays open without a name
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    final String typed = name.getText().toString().trim();
                    if (typed.isEmpty()) {
                        name.setError("It needs a name");
                        return;
                    }
                    dialog.dismiss();
                    for (final HomeLibrary.Shelf shelf : found.list) {
                        if (shelf.series == series && shelf.name.equalsIgnoreCase(typed)) {
                            add(activity, found.item, shelf);     // there is one of that name
                            return;
                        }
                    }
                    background(activity, () -> HomeLibrary.create(series, typed, found.item),
                            made -> Toast.makeText(activity, "Made the "
                                    + (series ? "movie series " : "playlist ") + made.name
                                    + ", with this in it.", Toast.LENGTH_LONG).show());
                }));
        dialog.show();
    }

    /**
     * Inside a playlist or movie series: takes the video out of it (it stays in Home Media),
     * then runs {@code reload} so the page shows it gone.
     */
    public static void takeOut(@NonNull final Activity activity, @Nullable final String listUrl,
                               @Nullable final String url, @Nullable final String name,
                               @Nullable final Runnable reload) {
        final String id = HomeLibrary.itemId(url);
        if (id == null || !HomeLibrary.canTakeOutOf(listUrl)) {
            return;
        }
        final String kind = HomeLibrary.kindOf(listUrl);
        new AlertDialog.Builder(activity)
                .setTitle("Remove “" + shown(name) + "” from this " + kind + "?")
                .setMessage("It stays in Home Media; only this " + kind + " loses it.")
                .setPositiveButton("Remove", (d, w) -> background(activity,
                        () -> HomeLibrary.takeOut(listUrl, id), gone -> {
                            Toast.makeText(activity, gone ? "Removed from this " + kind + "."
                                    : "It wasn't in this " + kind + " any more.",
                                    Toast.LENGTH_SHORT).show();
                            if (reload != null) {
                                reload.run();
                            }
                        }))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Helpers
    //////////////////////////////////////////////////////////////////////////*/

    private interface Work<T> {
        T run() throws Exception;
    }

    private interface Then<T> {
        void with(T value);
    }

    /** Runs {@code work} off the UI thread, then {@code then} on it; says why when it fails. */
    private static <T> void background(final Activity activity, final Work<T> work,
                                       final Then<T> then) {
        new Thread(() -> {
            try {
                final T value = work.run();
                ui(activity, () -> then.with(value));
            } catch (final Exception e) {
                android.util.Log.w("LibraryMenu", "didn't work: " + e);
                // our own sentences are shown as they are; anything else is the network
                final String why = e instanceof ExtractionException && e.getMessage() != null
                        ? e.getMessage() + (e.getMessage().matches(".*[.!?]$") ? "" : ".")
                        : "Your home media server can't be reached right now. Turn on Tailscale, "
                        + "or join your home Wi-Fi, then try again.";
                ui(activity, () -> say(activity, "That didn't work", why));
            }
        }, "home-library").start();
    }

    private static void ui(final Activity activity, final Runnable run) {
        activity.runOnUiThread(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) {
                run.run();
            }
        });
    }

    private static void say(final Activity activity, final String title, final String message) {
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private static String shown(@Nullable final String name) {
        return name == null || name.trim().isEmpty() ? "this" : name.trim();
    }

    private static int number(final EditText field) {
        try {
            return Math.max(0, Integer.parseInt(field.getText().toString().trim()));
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    private static int dp(final Context context, final float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                context.getResources().getDisplayMetrics());
    }

    private static LinearLayout box(final Context context) {
        final LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        final int pad = dp(context, 22);
        box.setPadding(pad, dp(context, 8), pad, 0);
        return box;
    }

    private static TextView note(final Context context, final String text) {
        final TextView note = new TextView(context);
        note.setText(text);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        note.setPadding(0, 0, 0, dp(context, 8));
        return note;
    }

    private static EditText field(final Context context, final String hint,
                                  final boolean number) {
        final EditText field = new EditText(context);
        field.setHint(hint);
        field.setSingleLine(true);
        field.setInputType(number ? InputType.TYPE_CLASS_NUMBER
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        field.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return field;
    }
}

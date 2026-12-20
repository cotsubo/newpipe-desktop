package org.schabi.newpipe.torrents;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import org.schabi.newpipe.R;
import org.schabi.newpipe.homemedia.SaveToHome;
import org.schabi.newpipe.homemedia.SavesActivity;
import org.schabi.newpipe.util.ThemeHelper;

import java.util.function.Consumer;

/** What the Find torrents screens share: small views, the "save as" choice, and saving. */
final class TorrentUi {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private TorrentUi() {
    }

    static int dp(final Context c, final float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    static TextView text(final Context c, final CharSequence s, final float sp, final boolean bold,
                         final boolean secondary) {
        final TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) {
            t.setTypeface(t.getTypeface(), Typeface.BOLD);
        }
        if (secondary) {
            t.setTextColor(ThemeHelper.resolveColorFromAttr(c, android.R.attr.textColorSecondary));
        }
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

    static void post(final Runnable r) {
        MAIN.post(r);
    }

    /** Saving needs a signed-in Home Media; says so when it isn't. */
    static boolean signedIn(final Activity a) {
        if (SaveToHome.available()) {
            return true;
        }
        new AlertDialog.Builder(a)
                .setTitle("Save to Home Media")
                .setMessage("Sign in to your home media server first: Settings → Home media.")
                .setPositiveButton(android.R.string.ok, null)
                .show();
        return false;
    }

    /** Asks what to save it as (Video, Song, Audiobook, Ebook, Just the files). */
    static void pickKind(final Activity a, final String title, final Consumer<String> chosen) {
        final String[][] kinds = SaveToHome.torrentKinds();
        final String[] labels = new String[kinds.length];
        for (int i = 0; i < kinds.length; i++) {
            labels[i] = kinds[i][1];
        }
        new AlertDialog.Builder(a)
                .setTitle(title)
                .setItems(labels, (d, which) -> chosen.accept(kinds[which][0]))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * What Home Media takes for a result: its magnet link, its .torrent link, or (for other
     * download links, which the laptop might not be let in to) a magnet link made on the phone
     * from what that link gives. Network: not on the UI thread.
     */
    static String linkFor(final TorrentResult r) throws Exception {
        if (r.magnet != null && !r.magnet.isEmpty()) {
            return r.magnet;
        }
        if (r.torrentUrl == null || r.torrentUrl.isEmpty()) {
            throw new Exception("This result has no magnet or .torrent link.");
        }
        if (SaveToHome.isTorrent(r.torrentUrl)) {
            return r.torrentUrl;
        }
        final Web.TorrentLink t = Web.fetchTorrent(r.torrentUrl, r.pageUrl);
        if (t.magnet != null) {
            return t.magnet;
        }
        final Web.TorrentMeta meta = Web.torrentMeta(t.torrent);
        if (meta.infohash == null) {
            throw new Exception("That .torrent file couldn't be read.");
        }
        if (r.infohash == null) {
            r.infohash = meta.infohash;
        }
        return Web.magnetFor(meta, r.title);
    }

    /**
     * Keeps one result's request on the phone (not sent yet) and notes it in the history.
     * Network only for a .torrent link that must be read first: not on the UI thread.
     */
    static void queueBlocking(final Context c, final TorrentResult r, final String kind,
                              final String item) throws Exception {
        final String link = linkFor(r);
        SaveToHome.queueNow(c, link, kind, r.title);
        if (r.infohash == null) {
            r.infohash = Matching.infohashFromMagnet(link);
        }
        TorrentStore.addHistory(c, item, r, kind);
        r.picked = true;
        r.seen = true;
    }

    /** Saves one result to Home Media and notes it in the history. Network: not on the UI thread. */
    static String saveBlocking(final Context c, final TorrentResult r, final String kind,
                               final String item) throws Exception {
        queueBlocking(c, r, kind, item);
        final int left = SaveToHome.flush(c);
        return left == 0 ? "Saving to Home Media: " + r.title
                : "Saved on the phone; it goes to Home Media when the server can be reached: "
                + r.title;
    }

    /**
     * Saves one result in the background, then shows it on its way (Saving to Home Media, with
     * its bar) and runs {@code done}.
     */
    static void save(final Activity a, final TorrentResult r, final String kind,
                     final String item, final Runnable done) {
        final Context app = a.getApplicationContext();
        final long since = System.currentTimeMillis() / 1000;
        new Thread(() -> {
            String error = null;
            try {
                queueBlocking(app, r, kind, item);
            } catch (final Exception e) {
                error = "Couldn't save " + r.title + ": " + e.getMessage();
            }
            final String failed = error;
            post(() -> {
                if (failed != null) {
                    Toast.makeText(app, failed, Toast.LENGTH_LONG).show();
                } else {
                    showSaving(a, since);
                }
                if (done != null) {
                    done.run();
                }
            });
            if (failed == null) {
                SaveToHome.flush(app);
            }
        }, "torrent-save").start();
    }

    /** Saving to Home Media, the new ones marked; a toast when the screen is gone. */
    static void showSaving(final Activity a, final long since) {
        if (a.isFinishing() || a.isDestroyed()) {
            Toast.makeText(a.getApplicationContext(), "Saving to Home Media. Find torrents → "
                    + "menu → Saving to Home Media shows how it is going.", Toast.LENGTH_LONG)
                    .show();
            return;
        }
        SavesActivity.open(a, since);
    }

    /** "1 result", "2 results", "3 good matches". */
    static String plural(final int n, final String word) {
        if (n == 1) {
            return n + " " + word;
        }
        final boolean es = word.endsWith("ch") || word.endsWith("sh") || word.endsWith("s")
                || word.endsWith("x");
        return n + " " + word + (es ? "es" : "s");
    }
}

package org.schabi.newpipe.homemedia;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.util.ThemeHelper;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Saving to Home Media: what you saved and how it is doing, with a bar for each: on this phone
 * still, sent, in the laptop's queue, downloading (filling as it goes), saved or failed
 * ({@link SaveProgress}). Opens by itself after you save a torrent; also Find torrents' menu and
 * Settings → Home media. Looks again every few seconds while it is open, and sends what waits on
 * the phone. Tap a row to stop it (the laptop stops and deletes what it got), delete what it
 * saved from Home Media, not send it (still on the phone), or remove it from the list.
 */
public final class SavesActivity extends AppCompatActivity {
    private static final String EXTRA_SINCE = "since";
    private static final long EVERY_MS = 4000;
    private static final int FINISHED_SHOWN = 10;
    private static final int BAR_MAX = 1000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::load;
    private final Map<String, Row> rows = new HashMap<>();
    private LinearLayout list;
    private TextView header;
    private long since;
    private boolean resumed;
    private boolean busy;
    /** The laptop's last answer, kept for when the server is out of reach for a moment. */
    @Nullable
    private Map<String, Object> lastStatus;
    private long lastStatusAt;
    /** The laptop's last answers to moves of single videos ({command id: answer}). */
    @Nullable
    private Map<String, Object> lastMoves;

    /** Opens the screen; requests made from {@code since} (unix s) on are marked as new. */
    public static void open(final Context context, final long since) {
        open(context, since, !(context instanceof Activity));
    }

    /**
     * {@code ownTask}: in a task of its own (the manifest gives it its own affinity), started
     * afresh: after a share or a tapped link, so Back goes back to the browser, and the share's
     * task ends with the share (left holding this screen, Android would bring it back for the
     * next share instead of asking what to save, and that share would be lost).
     */
    public static void open(final Context context, final long since, final boolean ownTask) {
        final Intent i = new Intent(context, SavesActivity.class).putExtra(EXTRA_SINCE, since);
        if (ownTask) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        }
        try {
            context.startActivity(i);
        } catch (final RuntimeException e) {
            android.util.Log.w("SavesActivity", "couldn't open: " + e);
        }
    }

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this);
        super.onCreate(savedInstanceState);
        since = getIntent().getLongExtra(EXTRA_SINCE, 0);

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        final View bar = getLayoutInflater().inflate(R.layout.toolbar_layout, root, false);
        root.addView(bar);
        setSupportActionBar((Toolbar) bar.findViewById(R.id.toolbar));
        final ActionBar ab = getSupportActionBar();
        if (ab != null) {
            ab.setDisplayHomeAsUpEnabled(true);
            ab.setTitle("Saving to Home Media");
        }
        final ScrollView scroll = new ScrollView(this);
        final LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int pad = dp(16);
        header = text("Looking…", 14, false, true);
        header.setPadding(pad, pad / 2, pad, pad / 2);
        content.addView(header);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        content.addView(list);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));
        setContentView(root);
        // what the phone knows, at once; the laptop's answer follows in a moment
        rows(SaveProgress.build(SaveToHome.recent(this), null, System.currentTimeMillis() / 1000,
                FINISHED_SHOWN, true, SaveToHome.commands(this), SaveToHome.hidden(this), null));
        header.setText("Checking with your home media server…");
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        load();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        handler.removeCallbacks(tick);
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /** Sends what waits, asks the laptop how things are going, and shows it. */
    private void load() {
        handler.removeCallbacks(tick);
        if (busy) {
            return;
        }
        busy = true;
        final Context app = getApplicationContext();
        new Thread(() -> {
            Map<String, Object> status = null;
            Map<String, Object> moves = null;
            int waiting = 0;
            if (HomeMediaConfig.isSignedIn()) {
                waiting = SaveToHome.waiting(app) > 0 ? SaveToHome.flush(app) : 0;
                try {
                    final com.grack.nanojson.JsonObject[] both =
                            HomeMediaConfig.saveStatusAndMoves();
                    status = both[0];
                    moves = both[1];
                } catch (final Exception e) {
                    android.util.Log.w("SavesActivity", "no status: " + e);
                }
            }
            final List<SaveProgress.Sent> sent = SaveToHome.recent(app);
            final Map<String, Object> got = status;
            final Map<String, Object> gotMoves = moves;
            final int left = waiting;
            runOnUiThread(() -> {
                busy = false;
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (gotMoves != null) {
                    lastMoves = gotMoves;
                }
                show(sent, got, left);
                if (resumed) {
                    handler.postDelayed(tick, EVERY_MS);
                }
            });
        }, "home-media-saves").start();
    }

    private void show(final List<SaveProgress.Sent> sent,
                      @Nullable final Map<String, Object> status, final int waiting) {
        final long now = System.currentTimeMillis() / 1000;
        if (status != null) {
            lastStatus = status;
            lastStatusAt = now;
        }
        final List<SaveProgress.Entry> entries = SaveProgress.build(sent,
                status != null ? status : lastStatus, now, FINISHED_SHOWN, false,
                SaveToHome.commands(this), SaveToHome.hidden(this), lastMoves);

        int downloading = 0;
        int queued = 0;
        int notPickedUp = 0;
        int onPhone = 0;
        for (final SaveProgress.Entry e : entries) {
            switch (e.phase) {
                case DOWNLOADING:
                    downloading++;
                    break;
                case QUEUED:
                    queued++;
                    break;
                case SENT:
                    notPickedUp++;
                    break;
                case ON_PHONE:
                    onPhone++;
                    break;
                default:
                    break;
            }
        }
        final List<String> parts = new ArrayList<>();
        if (downloading > 0) {
            parts.add(downloading + " downloading on the laptop");
        }
        if (queued > 0) {
            parts.add(queued + " in the laptop's queue");
        }
        if (notPickedUp > 0) {
            parts.add(notPickedUp + " sent, not picked up yet");
        }
        if (onPhone > 0) {
            parts.add(onPhone + " waiting on this phone");
        }
        final StringBuilder h = new StringBuilder();
        if (!HomeMediaConfig.isSignedIn()) {
            h.append("Sign in to your home media server first: Settings → Home media.");
        } else {
            if (status == null) {
                h.append("Can't reach your home media server right now (Tailscale on, or the "
                        + "home Wi-Fi?)");
                if (lastStatus != null) {
                    h.append("; last news at ").append(time(lastStatusAt));
                }
                h.append(".\n");
            }
            if (parts.isEmpty()) {
                h.append(entries.isEmpty() ? "Nothing saved yet." : "Nothing on its way now.")
                        .append(" What you save to Home Media shows up here, with a bar that "
                                + "fills while the laptop downloads it.");
            } else {
                h.append(String.join(" · ", parts)).append('.');
            }
            if (status != null) {
                h.append("\nUpdated ").append(time(now)).append("; looks again every few "
                        + "seconds.");
            }
            if (!entries.isEmpty()) {
                h.append("\nStop or Delete is beside each one; tap a row for more (move it to "
                        + "Movies, Shows or Saved videos, take it off this list).");
            }
            if (waiting > 0 && onPhone == 0) {
                h.append('\n').append(waiting).append(waiting == 1 ? " request waits"
                        : " requests wait").append(" on this phone to be sent.");
            }
        }
        header.setText(h);
        rows(entries);
    }

    private void rows(final List<SaveProgress.Entry> entries) {
        list.removeAllViews();
        final Map<String, Row> keep = new HashMap<>();
        for (final SaveProgress.Entry e : entries) {
            Row row = rows.get(e.id);
            if (row == null) {
                row = new Row();
            }
            row.bind(e, since > 0 && e.at >= since - 5);
            keep.put(e.id, row);
            list.addView(row.root);
        }
        rows.clear();
        rows.putAll(keep);
    }

    /** One save: its name, where it goes and when, the bar, and how it is doing. */
    private final class Row {
        final LinearLayout root = new LinearLayout(SavesActivity.this);
        final TextView title = text("", 15, true, false);
        final TextView meta = text("", 12, false, true);
        final ProgressBar bar = new ProgressBar(SavesActivity.this, null,
                android.R.attr.progressBarStyleHorizontal);
        final TextView line = text("", 13, false, false);
        /** The one thing to do with it, beside its line: Stop, Delete, Don't send, Ask again. */
        final Button action = new Button(SavesActivity.this, null,
                android.R.attr.borderlessButtonStyle);

        SaveProgress.Entry entry;

        Row() {
            root.setOrientation(LinearLayout.VERTICAL);
            final int pad = dp(16);
            root.setPadding(pad, pad / 2, pad, pad / 2);
            root.setClickable(true);
            final TypedValue ripple = new TypedValue();
            if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple,
                    true) && ripple.resourceId != 0) {
                root.setForeground(androidx.core.content.ContextCompat.getDrawable(
                        SavesActivity.this, ripple.resourceId));
            }
            root.setOnClickListener(v -> {
                if (entry != null) {
                    choices(entry);
                }
            });
            root.addView(title);
            root.addView(meta);
            bar.setMax(BAR_MAX);
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(4);
            root.addView(bar, lp);
            final LinearLayout under = new LinearLayout(SavesActivity.this);
            under.setOrientation(LinearLayout.HORIZONTAL);
            under.setGravity(android.view.Gravity.CENTER_VERTICAL);
            under.addView(line, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            action.setMinWidth(0);
            action.setMinimumWidth(0);
            action.setOnClickListener(v -> {
                if (entry != null) {
                    act(entry);
                }
            });
            under.addView(action, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(under);
        }

        void bind(final SaveProgress.Entry e, final boolean isNew) {
            entry = e;
            title.setText(e.title);
            final StringBuilder m = new StringBuilder("To ").append(e.where);
            if (e.at > 0) {
                final long ms = System.currentTimeMillis();
                m.append(" · asked ").append(ms - e.at * 1000 < DateUtils.MINUTE_IN_MILLIS
                        ? "just now" : DateUtils.getRelativeTimeSpanString(e.at * 1000, ms,
                        DateUtils.MINUTE_IN_MILLIS));
            }
            if (isNew) {
                m.append(" · new");
            }
            meta.setText(m);
            line.setText(e.line);
            final String what = actionLabel(e);
            action.setVisibility(what == null ? View.GONE : View.VISIBLE);
            if (what != null) {
                action.setText(what);
            }
            if (e.busy()) {
                bar.setVisibility(View.VISIBLE);
                final boolean moving = e.fraction < 0;
                if (bar.isIndeterminate() != moving) {
                    bar.setIndeterminate(moving);
                }
                if (!moving) {
                    bar.setProgress((int) Math.round(e.fraction * BAR_MAX));
                }
            } else {
                bar.setVisibility(View.GONE);
            }
            root.setBackgroundColor(isNew && e.active()
                    ? (ThemeHelper.resolveColorFromAttr(SavesActivity.this,
                    android.R.attr.colorAccent) & 0x00FFFFFF) | 0x22000000
                    : 0);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Stop, delete, don't send, take off the list
    //////////////////////////////////////////////////////////////////////////*/

    /** The row's button: what it says, or null when there is nothing to do with it now. */
    @Nullable
    private static String actionLabel(final SaveProgress.Entry e) {
        if (!e.pending.isEmpty()) {
            return e.late ? "Ask again" : null;
        }
        if (e.move) {                         // one video's move: nothing to stop or delete
            return e.phase == SaveProgress.Phase.ON_PHONE ? "Don't ask" : null;
        }
        switch (e.phase) {
            case ON_PHONE:
                return "Don't send";
            case SENT:
            case QUEUED:
            case DOWNLOADING:
                return "Stop";
            case DONE:
            case FAILED:
                return "Delete";
            default:
                return null;                  // stopped, deleted: the row's menu takes it off
        }
    }

    /** The row's button: the same as its menu's first choice. */
    private void act(final SaveProgress.Entry e) {
        if (!e.pending.isEmpty()) {
            if (e.late) {
                ask(e.pending, e);
            }
            return;
        }
        if (e.move) {
            if (e.phase == SaveProgress.Phase.ON_PHONE) {
                dontMove(e);
            }
            return;
        }
        switch (e.phase) {
            case ON_PHONE:
                dontSend(e);
                break;
            case SENT:
            case QUEUED:
            case DOWNLOADING:
                confirmStop(e);
                break;
            case DONE:
                confirmDelete(e, true);
                break;
            case FAILED:
                confirmDelete(e, false);
                break;
            default:
                break;
        }
    }

    private void choices(final SaveProgress.Entry e) {
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        if (!e.pending.isEmpty() && e.late) {
            labels.add("stop".equals(e.pending) ? "Ask the laptop again to stop it"
                    : "move".equals(e.pending) ? "Ask the laptop again to move it"
                    : "Ask the laptop again to delete it");
            actions.add(() -> ask(e.pending, e));
            labels.add("Take it off this list");
            actions.add(() -> hide(e));
            new AlertDialog.Builder(this)
                    .setTitle(e.title)
                    .setItems(labels.toArray(new String[0]),
                            (d, which) -> actions.get(which).run())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        if (!e.pending.isEmpty()) {
            Toast.makeText(this, "stop".equals(e.pending)
                    ? "Already asked the laptop to stop it." : "move".equals(e.pending)
                    ? "Already asked the laptop to move it." : "Already asked the laptop to "
                    + "delete it.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (e.move) {                         // one video's move, answered or still on the phone
            if (e.phase == SaveProgress.Phase.ON_PHONE) {
                labels.add("Don't ask the laptop to move it");
                actions.add(() -> dontMove(e));
            } else {
                labels.add("Take it off this list");
                actions.add(() -> hide(e));
            }
            new AlertDialog.Builder(this)
                    .setTitle(e.title)
                    .setItems(labels.toArray(new String[0]),
                            (d, which) -> actions.get(which).run())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        switch (e.phase) {
            case ON_PHONE:
                labels.add("Don't send it");
                actions.add(() -> dontSend(e));
                break;
            case SENT:
            case QUEUED:
            case DOWNLOADING:
                labels.add("Stop and delete it…");
                actions.add(() -> confirmStop(e));
                break;
            case DONE:
                if (!e.playlist && LibraryMenu.placeOf(e.where) != null) {
                    // it went to the wrong place (many films saved as Video, say)
                    labels.add("Move it to Movies, Shows or Saved videos…");
                    actions.add(() -> LibraryMenu.moveSave(this, e.title, e.where, to -> {
                        SaveToHome.moveSave(getApplicationContext(), e.id, to);
                        asked("Asked the laptop to move it.");
                    }));
                }
                labels.add(e.playlist ? "Delete the playlist from Home Media…"
                        : "Delete it from Home Media…");
                actions.add(() -> confirmDelete(e, true));
                labels.add("Take it off this list");
                actions.add(() -> hide(e));
                break;
            case FAILED:
                labels.add("Delete what it downloaded…");
                actions.add(() -> confirmDelete(e, false));
                labels.add("Take it off this list");
                actions.add(() -> hide(e));
                break;
            default:                          // stopped, deleted
                labels.add("Take it off this list");
                actions.add(() -> hide(e));
        }
        new AlertDialog.Builder(this)
                .setTitle(e.title)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmStop(final SaveProgress.Entry e) {
        new AlertDialog.Builder(this)
                .setTitle("Stop " + e.title + "?")
                .setMessage("The laptop stops downloading it and deletes what it got so far."
                        + (e.playlist ? " Videos of the playlist it already saved stay." : "")
                        + " You can save it again later.")
                .setPositiveButton("Stop and delete", (d, w) -> ask("stop", e))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmDelete(final SaveProgress.Entry e, final boolean saved) {
        new AlertDialog.Builder(this)
                .setTitle("Delete " + e.title + "?")
                .setMessage(saved
                        ? "The laptop deletes " + (e.playlist ? "the playlist and its files"
                        : "its files") + " from " + e.where + ". It's gone from Home Media on "
                        + "every device (the TV too). This can't be undone."
                        : "The laptop deletes what it had downloaded of it. This can't be undone.")
                .setPositiveButton("Delete", (d, w) -> ask("delete", e))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * Keeps the stop or delete on the phone, shows it on its way, and sends it at once, on its
     * own thread: it goes even if you leave this screen right away (it stays on the phone, and
     * goes later, only when the server can't be reached).
     */
    private void ask(final String action, final SaveProgress.Entry e) {
        final Context app = getApplicationContext();
        if ("move".equals(action)) {
            if (!SaveToHome.moveAgain(app, e.id)) {
                return;
            }
        } else {
            SaveToHome.command(app, action, e.id);
        }
        asked("stop".equals(action) ? "Asked the laptop to stop it." : "move".equals(action)
                ? "Asked the laptop again to move it." : "Asked the laptop to delete it.");
    }

    /** Shows what was just asked as on its way, and sends it at once, on its own thread. */
    private void asked(final String said) {
        final Context app = getApplicationContext();
        Toast.makeText(this, said, Toast.LENGTH_SHORT).show();
        rows(SaveProgress.build(SaveToHome.recent(this), lastStatus,
                System.currentTimeMillis() / 1000, FINISHED_SHOWN, false,
                SaveToHome.commands(this), SaveToHome.hidden(this), lastMoves));
        new Thread(() -> {
            SaveToHome.flush(app);
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed() && resumed) {
                    load();                   // look again now that it has gone
                }
            });
        }, "home-media-command").start();
    }

    private void dontMove(final SaveProgress.Entry e) {
        if (SaveToHome.dontMove(getApplicationContext(), e.id)) {
            Toast.makeText(this, "Not asked: " + e.title + " stays where it is.",
                    Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "The laptop has just been asked; it is moving it.",
                    Toast.LENGTH_LONG).show();
        }
        load();
    }

    private void dontSend(final SaveProgress.Entry e) {
        if (SaveToHome.dontSend(getApplicationContext(), e.id)) {
            Toast.makeText(this, "Not sent: " + e.title, Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "It has just gone to the laptop; tap it again to stop it.",
                    Toast.LENGTH_LONG).show();
        }
        load();
    }

    private void hide(final SaveProgress.Entry e) {
        SaveToHome.hide(getApplicationContext(), e.id);
        final View v = rows.containsKey(e.id) ? rows.get(e.id).root : null;
        if (v != null) {
            list.removeView(v);
        }
        rows.remove(e.id);
    }

    private static String time(final long seconds) {
        return DateFormat.getTimeInstance(DateFormat.MEDIUM).format(new Date(seconds * 1000));
    }

    private int dp(final float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private TextView text(final CharSequence s, final float sp, final boolean bold,
                          final boolean secondary) {
        final TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) {
            t.setTypeface(t.getTypeface(), Typeface.BOLD);
        }
        if (secondary) {
            t.setTextColor(ThemeHelper.resolveColorFromAttr(this,
                    android.R.attr.textColorSecondary));
        }
        return t;
    }
}

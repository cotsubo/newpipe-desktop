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
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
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
 * the phone.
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

    /** Opens the screen; requests made from {@code since} (unix s) on are marked as new. */
    public static void open(final Context context, final long since) {
        final Intent i = new Intent(context, SavesActivity.class).putExtra(EXTRA_SINCE, since);
        if (!(context instanceof Activity)) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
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
                FINISHED_SHOWN, true));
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
            int waiting = 0;
            if (HomeMediaConfig.isSignedIn()) {
                waiting = SaveToHome.waiting(app) > 0 ? SaveToHome.flush(app) : 0;
                try {
                    status = HomeMediaConfig.saveStatus();
                } catch (final Exception e) {
                    android.util.Log.w("SavesActivity", "no status: " + e);
                }
            }
            final List<SaveProgress.Sent> sent = SaveToHome.recent(app);
            final Map<String, Object> got = status;
            final int left = waiting;
            runOnUiThread(() -> {
                busy = false;
                if (isFinishing() || isDestroyed()) {
                    return;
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
                status != null ? status : lastStatus, now, FINISHED_SHOWN);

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

        Row() {
            root.setOrientation(LinearLayout.VERTICAL);
            final int pad = dp(16);
            root.setPadding(pad, pad / 2, pad, pad / 2);
            root.addView(title);
            root.addView(meta);
            bar.setMax(BAR_MAX);
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(4);
            root.addView(bar, lp);
            root.addView(line);
        }

        void bind(final SaveProgress.Entry e, final boolean isNew) {
            title.setText(e.title);
            final StringBuilder m = new StringBuilder("To ").append(e.where);
            if (e.at > 0) {
                m.append(" · asked ").append(DateUtils.getRelativeTimeSpanString(e.at * 1000,
                        System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS));
            }
            if (isNew) {
                m.append(" · just now");
            }
            meta.setText(m);
            line.setText(e.line);
            if (e.active()) {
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

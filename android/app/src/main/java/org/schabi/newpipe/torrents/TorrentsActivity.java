package org.schabi.newpipe.torrents;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import org.schabi.newpipe.homemedia.SaveToHome;
import org.schabi.newpipe.homemedia.SavesActivity;
import org.schabi.newpipe.util.ThemeHelper;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Find torrents: Torrent Finder's Find page inside NewPipe Sync. Type what to look for (one per
 * line for a list, or load a .txt or .csv list); each item is searched across your sources and
 * the results are ranked, best match first. Tap a result to save it to Home Media (the laptop
 * downloads it); on a list the best matches are ticked, and "Save ticked" saves them all.
 * "Save the best match by itself" works through a whole list without asking.
 */
public final class TorrentsActivity extends AppCompatActivity {
    private static final int MENU_SOURCES = 1;
    private static final int MENU_RULES = 2;
    private static final int MENU_HISTORY = 3;
    private static final int MENU_SAVING = 4;
    private static final int TYPE_ITEM = 0;
    private static final int TYPE_RESULT = 1;
    private static final int TYPE_MORE = 2;

    /** The search in progress or last done; kept while the app runs. */
    private static Finder.Job job;
    private static String lastText = "";
    /** The screen showing it (a search outlives the screen that started it). */
    private static java.lang.ref.WeakReference<TorrentsActivity> shown =
            new java.lang.ref.WeakReference<>(null);
    private static final Finder.Listener LISTENER = new Finder.Listener() {
        @Override
        public void changed(final Finder.Job j, final Finder.Item it) {
            TorrentUi.post(() -> show(j));
        }

        @Override
        public void finished(final Finder.Job j) {
            TorrentUi.post(() -> show(j));
        }
    };

    private static void show(final Finder.Job j) {
        final TorrentsActivity a = shown.get();
        if (a != null && j == job && !a.isFinishing()) {
            a.refresh();
        }
    }

    private EditText input;
    private CheckBox auto;
    private TextView status;
    private Button stop;
    private Button saveTicked;
    private final Adapter adapter = new Adapter();
    private final List<int[]> rows = new ArrayList<>(); // {type, item, result}
    private final Map<String, TorrentResult> ticked = new LinkedHashMap<>();
    private final Set<Integer> expanded = new HashSet<>();
    private final Set<Integer> preselected = new HashSet<>();
    private ActivityResultLauncher<String[]> openList;

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this);
        super.onCreate(savedInstanceState);
        final LinearLayout root = TorrentUi.screen(this, "Find torrents");
        final ListView list = new ListView(this);
        list.addHeaderView(header(), null, false);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> tapRow(pos - 1));
        list.setOnItemLongClickListener((p, v, pos, id) -> holdRow(pos - 1));
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));
        saveTicked = new Button(this);
        saveTicked.setVisibility(View.GONE);
        saveTicked.setOnClickListener(v -> saveTickedOnes());
        root.addView(saveTicked, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        openList = registerForActivityResult(new ActivityResultContracts.OpenDocument(),
                this::loadList);
        input.setText(lastText);
        shown = new java.lang.ref.WeakReference<>(this);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        shown = new java.lang.ref.WeakReference<>(this);
        refresh();
    }

    private View header() {
        final int pad = TorrentUi.dp(this, 16);
        final LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.VERTICAL);
        h.setPadding(pad, pad / 2, pad, pad / 2);
        input = new EditText(this);
        input.setHint("What to look for (one per line for a list)");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(1);
        input.setMaxLines(6);
        h.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        final LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        final Button search = new Button(this);
        search.setText("Search");
        search.setOnClickListener(v -> search());
        buttons.addView(search);
        final Button load = new Button(this);
        load.setText("Load a list");
        load.setOnClickListener(v -> openList.launch(new String[]{"text/*", "text/csv",
                "text/comma-separated-values", "application/csv"}));
        buttons.addView(load);
        stop = new Button(this);
        stop.setText("Stop");
        stop.setOnClickListener(v -> {
            if (job != null) {
                job.cancel();
            }
        });
        buttons.addView(stop);
        h.addView(buttons);
        auto = new CheckBox(this);
        auto.setText("Save the best match of each to Home Media by itself");
        h.addView(auto);
        status = TorrentUi.text(this, "", 14, false, true);
        status.setPadding(0, pad / 4, 0, 0);
        status.setOnClickListener(v -> {          // "… saved to Home Media (tap: …)"
            if (job != null && job.auto) {
                SavesActivity.open(this, 0);
            }
        });
        h.addView(status);
        return h;
    }

    @Override
    public boolean onCreateOptionsMenu(final Menu menu) {
        menu.add(0, MENU_SAVING, 0, "Saving to Home Media");
        menu.add(0, MENU_SOURCES, 0, "Sources");
        menu.add(0, MENU_RULES, 1, "Picking the best match");
        menu.add(0, MENU_HISTORY, 2, "Saved torrents");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        switch (item.getItemId()) {
            case android.R.id.home:
                finish();
                return true;
            case MENU_SOURCES:
                startActivity(new Intent(this, TorrentSourcesActivity.class));
                return true;
            case MENU_RULES:
                startActivity(new Intent(this, TorrentRulesActivity.class));
                return true;
            case MENU_HISTORY:
                startActivity(new Intent(this, TorrentHistoryActivity.class));
                return true;
            case MENU_SAVING:
                SavesActivity.open(this, 0);
                return true;
            default:
                return super.onOptionsItemSelected(item);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Searching
    //////////////////////////////////////////////////////////////////////////*/

    private void search() {
        lastText = input.getText().toString();
        final List<String> items = Finder.items(lastText);
        if (items.isEmpty()) {
            Toast.makeText(this, "Type what to look for first", Toast.LENGTH_SHORT).show();
            return;
        }
        final InputMethodManager imm = (InputMethodManager) getSystemService(
                Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
        if (auto.isChecked()) {
            if (!TorrentUi.signedIn(this)) {
                return;
            }
            TorrentUi.pickKind(this, "Save the best matches as", kind -> start(items, kind));
        } else {
            start(items, null);
        }
    }

    private void start(final List<String> items, @Nullable final String autoKind) {
        if (job != null) {
            job.cancel();
        }
        ticked.clear();
        expanded.clear();
        preselected.clear();
        final Context app = getApplicationContext();
        job = Finder.start(items, autoKind != null, TorrentStore.sources(app),
                TorrentStore.settings(app), TorrentStore.historyView(app),
                (r, item) -> TorrentUi.saveBlocking(app, r, autoKind, item), LISTENER);
        refresh();
    }

    private void loadList(@Nullable final Uri uri) {
        if (uri == null) {
            return;
        }
        String name = "";
        try (Cursor c = getContentResolver().query(uri, new String[]{
                OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
            }
        } catch (final RuntimeException ignored) {
            // no name: read it as a plain list
        }
        final boolean csv = name != null && name.toLowerCase(Locale.ROOT).endsWith(".csv")
                || "text/csv".equals(getContentResolver().getType(uri));
        final StringBuilder sb = new StringBuilder();
        try (InputStream in = getContentResolver().openInputStream(uri);
             BufferedReader r = new BufferedReader(new InputStreamReader(in,
                     StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                final String item = csv ? firstColumn(line) : line;
                if (!item.trim().isEmpty()) {
                    sb.append(item.trim()).append('\n');
                }
            }
        } catch (final Exception e) {
            Toast.makeText(this, "Couldn't read that file: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
            return;
        }
        input.setText(sb.toString().trim());
        Toast.makeText(this, TorrentUi.plural(Finder.items(sb.toString()).size(), "item")
                + " loaded. Tap Search.", Toast.LENGTH_SHORT).show();
    }

    /** A CSV line's first column ("a, b" in quotes stays one). */
    static String firstColumn(final String line) {
        final String s = line.startsWith("﻿") ? line.substring(1) : line;
        if (!s.startsWith("\"")) {
            final int comma = s.indexOf(',');
            return comma < 0 ? s : s.substring(0, comma);
        }
        final StringBuilder out = new StringBuilder();
        for (int i = 1; i < s.length(); i++) {
            final char ch = s.charAt(i);
            if (ch == '"') {
                if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
                    out.append('"');
                    i++;
                } else {
                    break;
                }
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Showing
    //////////////////////////////////////////////////////////////////////////*/

    private boolean listMode() {
        return job != null && !job.auto && job.items.size() > 1;
    }

    /** Which results an item shows: its good matches (8), or all when opened up. */
    private List<Integer> visible(final Finder.Item it, final int i) {
        final List<Integer> out = new ArrayList<>();
        final List<TorrentResult> res = it.results;
        if (expanded.contains(i)) {
            for (int j = 0; j < res.size(); j++) {
                out.add(j);
            }
            return out;
        }
        for (int j = 0; j < res.size() && out.size() < 8; j++) {
            if (res.get(j).eligible) {
                out.add(j);
            }
        }
        if (out.isEmpty()) {
            for (int j = 0; j < res.size() && j < 5; j++) {
                out.add(j);
            }
        }
        return out;
    }

    private void refresh() {
        rows.clear();
        if (job == null) {
            status.setText("Searches your sources (menu → Sources). Only save what you have "
                    + "the right to.");
            stop.setVisibility(View.GONE);
            saveTicked.setVisibility(View.GONE);
            adapter.notifyDataSetChanged();
            return;
        }
        final boolean running = "running".equals(job.state);
        stop.setVisibility(running ? View.VISIBLE : View.GONE);
        for (int i = 0; i < job.items.size(); i++) {
            final Finder.Item it = job.items.get(i);
            if ("done".equals(it.state) && listMode() && preselected.add(i)) {
                for (int j = 0; j < it.results.size(); j++) {
                    final TorrentResult r = it.results.get(j);
                    if (r.eligible && !r.seen) {
                        ticked.put(i + ":" + j, r);
                        break;
                    }
                }
            }
            rows.add(new int[]{TYPE_ITEM, i, -1});
            final List<Integer> vis = visible(it, i);
            for (final int j : vis) {
                rows.add(new int[]{TYPE_RESULT, i, j});
            }
            if (it.results.size() > vis.size() || expanded.contains(i)) {
                rows.add(new int[]{TYPE_MORE, i, -1});
            }
        }
        status.setText(summary(running));
        final int n = ticked.size();
        saveTicked.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
        saveTicked.setText("Save " + TorrentUi.plural(n, "ticked result") + " to Home Media");
        adapter.notifyDataSetChanged();
    }

    private String summary(final boolean running) {
        final StringBuilder sb = new StringBuilder();
        if (!job.notice.isEmpty()) {
            sb.append(job.notice).append('\n');
        }
        final int total = job.items.size();
        if (running) {
            sb.append("Searching… ").append(job.done()).append(" of ").append(total)
                    .append(" done");
            return sb.toString();
        }
        int found = 0;
        int missing = 0;
        int skipped = 0;
        int sent = 0;
        for (final Finder.Item it : job.items) {
            final boolean isSkipped = "skipped".equals(it.outcome);
            if (it.eligibleCount() > 0) {
                found++;
            } else if (!isSkipped) {
                missing++;
            }
            skipped += isSkipped ? 1 : 0;
            sent += "added".equals(it.outcome) ? 1 : 0;
        }
        sb.append(TorrentUi.plural(total, "item"));
        if (found > 0) {
            sb.append(" · ").append(found).append(" found");
        }
        if (missing > 0) {
            sb.append(" · ").append(missing).append(" without a good match");
        }
        if (job.auto) {
            sb.append(" · ").append(sent).append(" saved to Home Media");
            if (sent > 0) {
                sb.append(" (tap to see how they're doing)");
            }
            if (skipped > 0) {
                sb.append(" · ").append(skipped).append(" skipped (saved before)");
            }
        }
        if ("cancelled".equals(job.state)) {
            sb.append(" · stopped");
        }
        return sb.toString();
    }

    private String itemLine(final Finder.Item it) {
        final StringBuilder sb = new StringBuilder();
        switch (it.state) {
            case "waiting":
                sb.append("waiting");
                break;
            case "searching":
                sb.append("searching…");
                break;
            case "cancelled":
                sb.append("stopped");
                break;
            default:
                if ("skipped".equals(it.outcome)) {
                    sb.append("Saved before, so it wasn't searched again (Picking the best match "
                            + "→ Skip what was saved before).");
                } else if (it.results.isEmpty()) {
                    sb.append("nothing found");
                } else {
                    final int good = it.eligibleCount();
                    sb.append(good > 0 ? TorrentUi.plural(good, "good match")
                            : "no good match").append(" · ")
                            .append(TorrentUi.plural(it.results.size(), "result"));
                }
        }
        if (it.outcome != null && !"skipped".equals(it.outcome) && !it.outcomeMessage.isEmpty()) {
            sb.append('\n').append(it.outcomeMessage);
        }
        if (it.hidden > 0) {
            sb.append('\n').append(TorrentUi.plural(it.hidden, "result"))
                    .append(" hidden by your filters (Picking the best match).");
        }
        for (final Finder.SourceError e : it.errors) {
            sb.append('\n').append(e.source).append(": ").append(e.error);
        }
        return sb.toString();
    }

    static String details(final TorrentResult r) {
        final List<String> parts = new ArrayList<>();
        if (r.size != null) {
            parts.add(Matching.humanSize(r.size));
        }
        if (r.seeders != null) {
            parts.add(TorrentUi.plural(r.seeders, "seeder"));
        } else if (r.webseed) {
            parts.add("always seeded");
        }
        if (r.leechers != null) {
            parts.add(r.leechers + " leeching");
        }
        if (!r.source.isEmpty()) {
            parts.add(r.source);
        }
        parts.add(Math.round(r.match * 100) + "% of your words");
        return String.join(" · ", parts);
    }

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(final int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(final int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 3;
        }

        @Override
        public int getItemViewType(final int position) {
            return rows.get(position)[0];
        }

        @Override
        public boolean isEnabled(final int position) {
            return rows.get(position)[0] != TYPE_ITEM;
        }

        @Override
        public View getView(final int position, final View convert, final ViewGroup parent) {
            final int[] row = rows.get(position);
            final Context c = TorrentsActivity.this;
            final int pad = TorrentUi.dp(c, 16);
            final Finder.Item it = job.items.get(row[1]);
            if (row[0] == TYPE_ITEM) {
                final LinearLayout v = new LinearLayout(c);
                v.setOrientation(LinearLayout.VERTICAL);
                v.setPadding(pad, pad, pad, pad / 4);
                v.addView(TorrentUi.text(c, it.query, 17, true, false));
                v.addView(TorrentUi.text(c, itemLine(it), 13, false, true));
                return v;
            }
            if (row[0] == TYPE_MORE) {
                final int hiddenOnes = it.results.size() - visible(it, row[1]).size();
                final TextView t = TorrentUi.text(c, expanded.contains(row[1])
                        ? "Show only the best matches"
                        : "Show " + TorrentUi.plural(hiddenOnes, "more result"), 14, false, false);
                t.setPadding(pad * 2, pad / 2, pad, pad / 2);
                t.setTypeface(t.getTypeface(), Typeface.ITALIC);
                return t;
            }
            final TorrentResult r = it.results.get(row[2]);
            final LinearLayout v = new LinearLayout(c);
            v.setOrientation(LinearLayout.HORIZONTAL);
            v.setGravity(Gravity.CENTER_VERTICAL);
            v.setPadding(pad, pad / 3, pad, pad / 3);
            final String key = row[1] + ":" + row[2];
            if (listMode()) {
                final CheckBox box = new CheckBox(c);
                box.setChecked(ticked.containsKey(key));
                box.setFocusable(false);
                box.setClickable(false);
                v.addView(box);
            }
            final LinearLayout texts = new LinearLayout(c);
            texts.setOrientation(LinearLayout.VERTICAL);
            final TextView title = TorrentUi.text(c, r.title.isEmpty() ? "(no name)" : r.title,
                    15, r.eligible, false);
            title.setMaxLines(3);
            texts.addView(title);
            texts.addView(TorrentUi.text(c, details(r), 12, false, true));
            final List<String> tags = new ArrayList<>();
            if (row[2] == firstEligible(it) && r.eligible) {
                tags.add("best match");
            }
            if (r.picked) {
                tags.add("saved");
            } else if (r.seen) {
                tags.add("saved before");
            }
            if (!r.eligible) {
                tags.add(r.hasLink() ? "not enough of your words" : "nothing to download");
            }
            if (!tags.isEmpty()) {
                texts.addView(TorrentUi.text(c, String.join(" · ", tags), 12, true, false));
            }
            v.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            v.setAlpha(r.eligible ? 1f : 0.6f);
            return v;
        }
    }

    private static int firstEligible(final Finder.Item it) {
        for (int j = 0; j < it.results.size(); j++) {
            if (it.results.get(j).eligible && !it.results.get(j).seen) {
                return j;
            }
        }
        return -1;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Tapping
    //////////////////////////////////////////////////////////////////////////*/

    private void tapRow(final int position) {
        if (position < 0 || position >= rows.size()) {
            return;
        }
        final int[] row = rows.get(position);
        if (row[0] == TYPE_MORE) {
            if (!expanded.remove(row[1])) {
                expanded.add(row[1]);
            }
            refresh();
            return;
        }
        if (row[0] != TYPE_RESULT) {
            return;
        }
        final Finder.Item it = job.items.get(row[1]);
        final TorrentResult r = it.results.get(row[2]);
        if (listMode()) {
            final String key = row[1] + ":" + row[2];
            if (ticked.remove(key) == null) {
                ticked.put(key, r);
            }
            refresh();
            return;
        }
        saveOne(it, r);
    }

    private void saveOne(final Finder.Item it, final TorrentResult r) {
        if (!r.hasLink()) {
            Toast.makeText(this, "This result has no magnet or .torrent link.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (!TorrentUi.signedIn(this)) {
            return;
        }
        TorrentUi.pickKind(this, "Save to Home Media: " + r.title,
                kind -> TorrentUi.save(this, r, kind, it.query, this::refresh));
    }

    private boolean holdRow(final int position) {
        if (position < 0 || position >= rows.size() || rows.get(position)[0] != TYPE_RESULT) {
            return false;
        }
        final int[] row = rows.get(position);
        final Finder.Item it = job.items.get(row[1]);
        final TorrentResult r = it.results.get(row[2]);
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        labels.add("Save to Home Media…");
        actions.add(() -> saveOne(it, r));
        if (!r.pageUrl.isEmpty()) {
            labels.add("Open its page");
            actions.add(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(r.pageUrl)));
                } catch (final RuntimeException e) {
                    Toast.makeText(this, "No app can open it", Toast.LENGTH_SHORT).show();
                }
            });
        }
        if (r.hasLink()) {
            labels.add(r.magnet.isEmpty() ? "Copy the .torrent link" : "Copy the magnet link");
            actions.add(() -> {
                final ClipboardManager cm = (ClipboardManager) getSystemService(
                        Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText(r.title, r.link()));
                    Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
                }
            });
        }
        new AlertDialog.Builder(this)
                .setTitle(r.title)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
        return true;
    }

    private void saveTickedOnes() {
        if (ticked.isEmpty() || !TorrentUi.signedIn(this)) {
            return;
        }
        final Map<String, TorrentResult> chosen = new LinkedHashMap<>(ticked);
        TorrentUi.pickKind(this, "Save " + TorrentUi.plural(chosen.size(), "torrent") + " as",
                kind -> {
                    final Context app = getApplicationContext();
                    final Finder.Job j = job;
                    final long since = System.currentTimeMillis() / 1000;
                    Toast.makeText(app, "Saving " + TorrentUi.plural(chosen.size(), "torrent")
                            + "…", Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        int ok = 0;
                        final List<String> failed = new ArrayList<>();
                        for (final Map.Entry<String, TorrentResult> e : chosen.entrySet()) {
                            final int item = Integer.parseInt(e.getKey().split(":")[0]);
                            try {
                                TorrentUi.queueBlocking(app, e.getValue(), kind,
                                        j.items.get(item).query);
                                ok++;
                            } catch (final Exception ex) {
                                failed.add(e.getValue().title + ": " + ex.getMessage());
                            }
                        }
                        final int saved = ok;
                        TorrentUi.post(() -> {
                            if (j == job) {
                                ticked.keySet().removeAll(chosen.keySet());
                                refresh();
                            }
                            if (failed.isEmpty()) {
                                TorrentUi.showSaving(this, since);
                            } else if (!isFinishing()) {
                                // the list of what didn't go first; then the bars
                                new AlertDialog.Builder(this).setMessage(saved
                                                + " saved; couldn't save:\n"
                                                + String.join("\n", failed))
                                        .setPositiveButton(android.R.string.ok, (d, w) -> {
                                            if (saved > 0) {
                                                TorrentUi.showSaving(this, since);
                                            }
                                        }).show();
                            }
                        });
                        if (saved > 0) {
                            SaveToHome.flush(app);
                        }
                    }, "torrent-save-ticked").start();
                });
    }
}

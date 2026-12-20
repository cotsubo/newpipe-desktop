package org.schabi.newpipe.torrents;

import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import org.schabi.newpipe.util.ThemeHelper;

import java.util.List;

/**
 * Find torrents' Sources (Torrent Finder's Sources page): your sites, set up from their address
 * (the search address is found by itself: OpenSearch first, then the search box), Jackett,
 * Prowlarr, any RSS or Torznab feed, the Internet Archive, or a search address typed in. Each
 * can be tested, edited and turned on or off.
 */
public final class TorrentSourcesActivity extends AppCompatActivity {
    private static final int MENU_ADD = 1;
    private static final String[][] MEDIATYPES = {
            {"", "Everything"}, {"movies", "Films & video"}, {"audio", "Audio & music"},
            {"etree", "Live concerts"}, {"texts", "Books & texts"}, {"software", "Software"},
            {"image", "Images"}};
    private static final String SERVER_NOTE = "On the phone, 127.0.0.1 is the phone itself: "
            + "put the address of the computer that runs it instead (its Tailscale name, or its "
            + "address on the home Wi-Fi). ";

    private List<Sources.Source> sources;
    private final BaseAdapter adapter = new Adapter();

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this);
        super.onCreate(savedInstanceState);
        final LinearLayout root = TorrentUi.screen(this, "Torrent sources");
        sources = TorrentStore.sources(this);
        final ListView list = new ListView(this);
        final int pad = TorrentUi.dp(this, 16);
        final TextView intro = TorrentUi.text(this, "Find torrents searches the sources that are "
                + "on. Tap one to change it, hold it to test, move or delete it. Sites built like "
                + "The Pirate Bay are read through their search service by themselves. Other sites "
                + "that draw their results with JavaScript, need a login or check for bots can't "
                + "be read directly: add them through Jackett or Prowlarr instead.", 13, false,
                true);
        intro.setPadding(pad, pad / 2, pad, pad / 2);
        list.addHeaderView(intro, null, false);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            if (pos >= 1) {
                edit(pos - 1, copy(sources.get(pos - 1)), null);
            }
        });
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos >= 1) {
                hold(pos - 1);
            }
            return true;
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));
        final Button add = new Button(this);
        add.setText("Add a source");
        add.setOnClickListener(v -> add());
        root.addView(add);
        setContentView(root);
    }

    @Override
    public boolean onCreateOptionsMenu(final Menu menu) {
        menu.add(0, MENU_ADD, 0, "Add a source");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        if (item.getItemId() == MENU_ADD) {
            add();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void saveAll() {
        TorrentStore.saveSources(this, sources);
        adapter.notifyDataSetChanged();
    }

    private static Sources.Source copy(final Sources.Source s) {
        final Sources.Source c = new Sources.Source();
        c.id = s.id;
        c.name = s.name;
        c.type = s.type;
        c.enabled = s.enabled;
        c.url = s.url;
        c.pages = s.pages;
        c.follow = s.follow;
        c.maxFollow = s.maxFollow;
        c.mediatype = s.mediatype;
        c.trackers = s.trackers;
        c.resultPage = s.resultPage;
        return c;
    }

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return sources.size();
        }

        @Override
        public Object getItem(final int position) {
            return sources.get(position);
        }

        @Override
        public long getItemId(final int position) {
            return position;
        }

        @Override
        public View getView(final int position, final View convert, final ViewGroup parent) {
            final Context c = TorrentSourcesActivity.this;
            final Sources.Source s = sources.get(position);
            final int pad = TorrentUi.dp(c, 16);
            final LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(pad, pad / 2, pad / 2, pad / 2);
            row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            final LinearLayout texts = new LinearLayout(c);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(TorrentUi.text(c, s.displayName(), 16, true, false));
            final String where = "archive".equals(s.type)
                    ? "archive.org" + (s.mediatype.isEmpty() ? "" : " (" + s.mediatype + ")")
                    : s.url;
            texts.addView(TorrentUi.text(c, s.kind() + " · " + where, 12, false, true));
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            final SwitchCompat on = new SwitchCompat(c);
            on.setChecked(s.enabled);
            on.setFocusable(false);
            on.setOnCheckedChangeListener((b, checked) -> {
                s.enabled = checked;
                TorrentStore.saveSources(c, sources);
            });
            row.addView(on);
            return row;
        }
    }

    private void hold(final int index) {
        final Sources.Source s = sources.get(index);
        new AlertDialog.Builder(this)
                .setTitle(s.displayName())
                .setItems(new String[]{"Test", "Move up", "Move down", "Delete"}, (d, which) -> {
                    switch (which) {
                        case 0:
                            testDialog(copy(s));
                            break;
                        case 1:
                            if (index > 0) {
                                sources.add(index - 1, sources.remove(index));
                                saveAll();
                            }
                            break;
                        case 2:
                            if (index < sources.size() - 1) {
                                sources.add(index + 1, sources.remove(index));
                                saveAll();
                            }
                            break;
                        default:
                            new AlertDialog.Builder(this)
                                    .setMessage("Delete " + s.displayName() + "?")
                                    .setPositiveButton("Delete", (d2, w2) -> {
                                        sources.remove(index);
                                        saveAll();
                                    })
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show();
                    }
                })
                .show();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Adding
    //////////////////////////////////////////////////////////////////////////*/

    private void add() {
        new AlertDialog.Builder(this)
                .setTitle("Add a source")
                .setItems(new String[]{
                        "A website (find its search address)",
                        "Jackett (all its indexers)",
                        "Prowlarr (one indexer)",
                        "RSS or Torznab feed",
                        "Internet Archive",
                        "Type a search address"}, (d, which) -> {
                    final Sources.Source s = new Sources.Source();
                    switch (which) {
                        case 0:
                            detect();
                            return;
                        case 1:
                            s.name = "Jackett (all indexers)";
                            s.url = "http://127.0.0.1:9117/api/v2.0/indexers/all/results/torznab/"
                                    + "api?apikey=PASTE_API_KEY&t=search&q={query}";
                            edit(-1, s, SERVER_NOTE + "Replace PASTE_API_KEY with the API key "
                                    + "shown at the top of Jackett's dashboard.");
                            return;
                        case 2:
                            s.name = "Prowlarr";
                            s.url = "http://127.0.0.1:9696/1/api?apikey=PASTE_API_KEY&t=search"
                                    + "&q={query}";
                            edit(-1, s, SERVER_NOTE + "In Prowlarr, each indexer has a number "
                                    + "(the 1 here); its API key is under Settings › General. "
                                    + "Add one source per indexer.");
                            return;
                        case 3:
                            s.name = "RSS feed";
                            edit(-1, s, "Paste the feed address. If the feed can search, put "
                                    + "{query} where your words go; otherwise its latest items "
                                    + "are filtered by your words.");
                            return;
                        case 4:
                            s.name = "Internet Archive";
                            s.type = "archive";
                            edit(-1, s, "Free, legal films, music, books and software. Every "
                                    + "item downloads by torrent.");
                            return;
                        default:
                            s.url = "https://";
                            edit(-1, s, "Search for something on the site, copy the results "
                                    + "page address, and replace your search words with "
                                    + "{query}.");
                    }
                })
                .show();
    }

    private void detect() {
        final EditText address = new EditText(this);
        address.setHint("The site's address, like example.org");
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final int pad = TorrentUi.dp(this, 20);
        final LinearLayout box = new LinearLayout(this);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(address, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("A website")
                .setMessage("Paste the site's address; its search address is worked out.")
                .setView(box)
                .setPositiveButton("Find its search", (d, w) -> {
                    final String url = address.getText().toString().trim();
                    if (url.isEmpty()) {
                        return;
                    }
                    final AlertDialog wait = new AlertDialog.Builder(this)
                            .setMessage("Looking at " + url + "…").setCancelable(false).show();
                    new Thread(() -> {
                        Sources.Detected found = null;
                        String error = null;
                        try {
                            found = Sources.detectSearch(url);
                        } catch (final Sources.SourceException e) {
                            error = e.getMessage();
                        } catch (final RuntimeException e) {
                            error = "Unexpected problem: " + e;
                        }
                        final Sources.Detected f = found;
                        final String err = error;
                        TorrentUi.post(() -> {
                            wait.dismiss();
                            if (isFinishing()) {
                                return;
                            }
                            if (f == null) {
                                new AlertDialog.Builder(this).setTitle("Couldn't set it up")
                                        .setMessage(err)
                                        .setPositiveButton(android.R.string.ok, null).show();
                                return;
                            }
                            final Sources.Source s = new Sources.Source();
                            s.url = f.url;
                            s.name = f.name;
                            s.trackers = f.trackers;
                            s.resultPage = f.resultPage;
                            edit(-1, s, f.note + " Test it, then save.");
                        });
                    }, "torrent-detect").start();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Editing and testing
    //////////////////////////////////////////////////////////////////////////*/

    private EditText field(final LinearLayout box, final String label, final String value,
                           final String help, final int inputType) {
        final TextView l = TorrentUi.text(this, label, 13, true, false);
        l.setPadding(0, TorrentUi.dp(this, 10), 0, 0);
        box.addView(l);
        final EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(inputType);
        box.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        if (help != null) {
            box.addView(TorrentUi.text(this, help, 12, false, true));
        }
        return e;
    }

    private void edit(final int index, final Sources.Source s, @Nullable final String note) {
        final int pad = TorrentUi.dp(this, 20);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, pad / 2);
        if (note != null) {
            box.addView(TorrentUi.text(this, note, 13, false, true));
        }
        final EditText name = field(box, "Name", s.name, null, InputType.TYPE_CLASS_TEXT);
        final TextView typeLabel = TorrentUi.text(this, "Kind", 13, true, false);
        typeLabel.setPadding(0, TorrentUi.dp(this, 10), 0, 0);
        box.addView(typeLabel);
        final Spinner type = new Spinner(this);
        type.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Website or feed", "Internet Archive"}));
        type.setSelection("archive".equals(s.type) ? 1 : 0);
        box.addView(type);

        final LinearLayout web = new LinearLayout(this);
        web.setOrientation(LinearLayout.VERTICAL);
        final int uri = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        final EditText url = field(web, "Search address", s.url,
                "Put {query} where the search words go and {page} for a page number. Leave "
                        + "{query} out to read a listing page (or feed) and pick out matches.",
                uri);
        final EditText pages = field(web, "Pages of results to read", String.valueOf(s.pages),
                null, InputType.TYPE_CLASS_NUMBER);
        final EditText follow = field(web, "Open links whose address contains", s.follow,
                "For sites that only show the magnet on each result's own page. Blank = work it "
                        + "out by itself.", InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final EditText maxFollow = field(web, "Most result pages to open",
                s.maxFollow == null ? "" : String.valueOf(s.maxFollow),
                "Blank = " + TorrentStore.settings(this).maxFollow
                        + " (Picking the best match → Reading sites).",
                InputType.TYPE_CLASS_NUMBER);
        box.addView(web);

        final LinearLayout arch = new LinearLayout(this);
        arch.setOrientation(LinearLayout.VERTICAL);
        final TextView mtLabel = TorrentUi.text(this, "Kind of items", 13, true, false);
        mtLabel.setPadding(0, TorrentUi.dp(this, 10), 0, 0);
        arch.addView(mtLabel);
        final Spinner media = new Spinner(this);
        final String[] mtLabels = new String[MEDIATYPES.length];
        int mtSel = 0;
        for (int i = 0; i < MEDIATYPES.length; i++) {
            mtLabels[i] = MEDIATYPES[i][1];
            if (MEDIATYPES[i][0].equals(s.mediatype)) {
                mtSel = i;
            }
        }
        media.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                mtLabels));
        media.setSelection(mtSel);
        arch.addView(media);
        box.addView(arch);

        final Runnable sync = () -> {
            final boolean isArchive = type.getSelectedItemPosition() == 1;
            web.setVisibility(isArchive ? View.GONE : View.VISIBLE);
            arch.setVisibility(isArchive ? View.VISIBLE : View.GONE);
        };
        type.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(final AdapterView<?> p, final View v, final int pos,
                                       final long id) {
                sync.run();
            }

            @Override
            public void onNothingSelected(final AdapterView<?> p) {
            }
        });
        sync.run();

        final TextView testLabel = TorrentUi.text(this, "Try it", 13, true, false);
        testLabel.setPadding(0, TorrentUi.dp(this, 14), 0, 0);
        box.addView(testLabel);
        final LinearLayout testRow = new LinearLayout(this);
        final EditText words = new EditText(this);
        words.setHint("Test search words");
        words.setSingleLine(true);
        testRow.addView(words, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final Button test = new Button(this);
        test.setText("Test");
        testRow.addView(test);
        box.addView(testRow);
        final TextView testOut = TorrentUi.text(this, "", 13, false, true);
        box.addView(testOut);

        final Runnable read = () -> {
            s.name = name.getText().toString().trim();
            s.type = type.getSelectedItemPosition() == 1 ? "archive" : "web";
            if ("archive".equals(s.type)) {
                s.mediatype = MEDIATYPES[media.getSelectedItemPosition()][0];
                s.url = "";
            } else {
                s.url = url.getText().toString().trim();
                s.pages = parseInt(pages.getText().toString(), 1, 1, 10);
                s.follow = follow.getText().toString().trim();
                final String mf = maxFollow.getText().toString().trim();
                s.maxFollow = mf.isEmpty() ? null : parseInt(mf, 8, 1, 30);
                s.mediatype = "";
            }
        };
        test.setOnClickListener(v -> {
            read.run();
            runTest(s, words.getText().toString().trim(), testOut);
        });

        final ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(index < 0 ? "New source" : "Change source")
                .setView(scroll)
                .setPositiveButton("Save", null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            read.run();
            if ("web".equals(s.type) && (s.url.isEmpty() || "https://".equals(s.url))) {
                Toast.makeText(this, "Type the search address first", Toast.LENGTH_SHORT).show();
                return;
            }
            if (s.name.isEmpty()) {
                s.name = s.displayName();
            }
            if (index < 0) {
                sources.add(s);
            } else {
                sources.set(index, s);
            }
            saveAll();
            dialog.dismiss();
        });
    }

    private static int parseInt(final String s, final int def, final int min, final int max) {
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(s.trim())));
        } catch (final NumberFormatException e) {
            return def;
        }
    }

    private void testDialog(final Sources.Source s) {
        final int pad = TorrentUi.dp(this, 20);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        final EditText words = new EditText(this);
        words.setHint("Test search words");
        words.setSingleLine(true);
        box.addView(words);
        final TextView out = TorrentUi.text(this, "", 13, false, true);
        box.addView(out);
        final AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("Test " + s.displayName())
                .setView(box)
                .setPositiveButton("Test", null)
                .setNegativeButton("Close", null)
                .show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v ->
                runTest(s, words.getText().toString().trim(), out));
    }

    /** Searches this one source and says what came back. */
    private void runTest(final Sources.Source s, final String words, final TextView out) {
        if (words.isEmpty() && s.url != null && s.url.contains("{query}")) {
            out.setText("Type some test search words first.");
            return;
        }
        out.setText("Searching…");
        final FinderSettings settings = TorrentStore.settings(this);
        new Thread(() -> {
            String text;
            try {
                Web.setDelay(settings.requestDelay);
                final List<TorrentResult> found = Sources.search(s, words, settings);
                final Matching.Ranked r = Matching.rank(found, words, settings);
                int good = 0;
                for (final TorrentResult x : r.results) {
                    good += x.eligible ? 1 : 0;
                }
                final StringBuilder sb = new StringBuilder(TorrentUi.plural(r.results.size(),
                        "result")).append(", ").append(good).append(" good enough to pick");
                if (r.hidden > 0) {
                    sb.append(", ").append(r.hidden).append(" hidden by your filters");
                }
                sb.append('.');
                for (int i = 0; i < Math.min(5, r.results.size()); i++) {
                    final TorrentResult x = r.results.get(i);
                    sb.append("\n• ").append(x.title).append(" (")
                            .append(TorrentsActivity.details(x)).append(')');
                }
                if (found.isEmpty()) {
                    sb.append("\nThe page was read but had no magnet or .torrent links. If the "
                            + "site shows its results with JavaScript, add it through Jackett "
                            + "or Prowlarr.");
                }
                text = sb.toString();
            } catch (final Sources.SourceException e) {
                text = e.getMessage();
            } catch (final RuntimeException e) {
                text = "Unexpected problem: " + e;
            }
            final String t = text;
            TorrentUi.post(() -> out.setText(t));
        }, "torrent-test").start();
    }
}

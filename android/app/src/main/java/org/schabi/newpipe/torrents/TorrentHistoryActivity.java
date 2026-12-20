package org.schabi.newpipe.torrents;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONObject;
import org.schabi.newpipe.util.ThemeHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Saved torrents: what Find torrents saved to Home Media (Torrent Finder's History page). */
public final class TorrentHistoryActivity extends AppCompatActivity {
    private static final int MENU_CLEAR = 1;
    private final List<JSONObject> entries = new ArrayList<>();
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override
        public int getCount() {
            return entries.size();
        }

        @Override
        public Object getItem(final int position) {
            return entries.get(position);
        }

        @Override
        public long getItemId(final int position) {
            return position;
        }

        @Override
        public View getView(final int position, final View convert, final ViewGroup parent) {
            final Context c = TorrentHistoryActivity.this;
            final JSONObject e = entries.get(position);
            final int pad = TorrentUi.dp(c, 16);
            final LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(pad, pad / 2, pad, pad / 2);
            row.addView(TorrentUi.text(c, e.optString("title", "(no name)"), 15, true, false));
            final List<String> parts = new ArrayList<>();
            final long at = e.optLong("time", 0) * 1000;
            if (at > 0) {
                parts.add(DateUtils.getRelativeTimeSpanString(at).toString());
            }
            if (!e.optString("kind").isEmpty()) {
                parts.add("as " + e.optString("kind"));
            }
            if (!e.optString("item").isEmpty()) {
                parts.add("for “" + e.optString("item") + "”");
            }
            if (!e.optString("source").isEmpty()) {
                parts.add("from " + e.optString("source"));
            }
            row.addView(TorrentUi.text(c, String.join(" · ", parts), 12, false, true));
            return row;
        }
    };

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this);
        super.onCreate(savedInstanceState);
        final LinearLayout root = TorrentUi.screen(this, "Saved torrents");
        final ListView list = new ListView(this);
        final TextView empty = TorrentUi.text(this, "Nothing saved yet. What Find torrents "
                + "saves to Home Media shows up here; Find torrents → menu → Saving to Home "
                + "Media shows how the downloads are going.", 14, false, true);
        final int pad = TorrentUi.dp(this, 16);
        empty.setPadding(pad, pad, pad, pad);
        root.addView(empty);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1));
        list.setEmptyView(empty);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            final String page = entries.get(pos).optString("page_url", "");
            if (page.isEmpty()) {
                return;
            }
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(page)));
            } catch (final RuntimeException e) {
                Toast.makeText(this, "No app can open it", Toast.LENGTH_SHORT).show();
            }
        });
        setContentView(root);
        load();
    }

    private void load() {
        entries.clear();
        entries.addAll(TorrentStore.history(this));
        Collections.reverse(entries);
        adapter.notifyDataSetChanged();
    }

    @Override
    public boolean onCreateOptionsMenu(final Menu menu) {
        menu.add(0, MENU_CLEAR, 0, "Clear");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        if (item.getItemId() == MENU_CLEAR) {
            new AlertDialog.Builder(this)
                    .setMessage("Clear the list? (What was saved stays in Home Media; lists "
                            + "will no longer skip it.)")
                    .setPositiveButton("Clear", (d, w) -> {
                        TorrentStore.clearHistory(this);
                        load();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}

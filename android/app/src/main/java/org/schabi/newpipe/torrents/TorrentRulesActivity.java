package org.schabi.newpipe.torrents;

import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;

import org.schabi.newpipe.util.ThemeHelper;

/** Picking the best match, and reading sites: Torrent Finder's match rules and advanced settings. */
public final class TorrentRulesActivity extends AppCompatActivity {
    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        ThemeHelper.setTheme(this);
        super.onCreate(savedInstanceState);
        final LinearLayout root = TorrentUi.screen(this, "Picking the best match");
        final FrameLayout box = new FrameLayout(this);
        box.setId(View.generateViewId());
        root.addView(box, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction().replace(box.getId(), new Rules())
                    .commit();
        }
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    public static final class Rules extends PreferenceFragmentCompat {
        @Override
        public void onCreatePreferences(@Nullable final Bundle state, @Nullable final String key) {
            getPreferenceManager().setSharedPreferencesName(TorrentStore.PREFS);
            final Context c = getPreferenceManager().getContext();
            final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(c);
            setPreferenceScreen(screen);

            final PreferenceCategory best = category(screen, "Picking the best match");
            final ListPreference words = new ListPreference(c);
            words.setKey(TorrentStore.K_MIN_MATCH);
            words.setTitle("Words that must be in the name");
            words.setEntries(new String[]{"All of them", "Most of them (3 in 4)",
                    "At least half"});
            words.setEntryValues(new String[]{"1", "0.75", "0.5"});
            words.setDefaultValue("1");
            words.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
            add(best, words);
            add(best, number(c, TorrentStore.K_MIN_SEEDERS, "Fewest seeders", "1",
                    "Internet Archive items always count as seeded.", false));
            add(best, text(c, TorrentStore.K_PREFER, "Prefer names with",
                    "Words or phrases, separated by commas, like: 1080p, remastered"));
            add(best, text(c, TorrentStore.K_EXCLUDE, "Leave out names with",
                    "Words or phrases, separated by commas, like: cam, trailer"));
            add(best, number(c, TorrentStore.K_MAX_SIZE, "Largest size (GB)", "0",
                    "0 means any size.", true));
            final SwitchPreferenceCompat skip = new SwitchPreferenceCompat(c);
            skip.setKey(TorrentStore.K_SKIP);
            skip.setTitle("Skip what was saved before");
            skip.setSummary("When saving the best matches of a list by itself: don't search "
                    + "an item again, or pick a torrent, that is in Saved torrents.");
            skip.setDefaultValue(true);
            add(best, skip);

            final PreferenceCategory reading = category(screen, "Reading sites");
            add(reading, number(c, TorrentStore.K_DELAY,
                    "Seconds between requests to the same site", "1",
                    "Politer to sites, and less likely to be blocked.", true));
            add(reading, number(c, TorrentStore.K_FOLLOW, "Most result pages to open", "8",
                    "For sites that only show the magnet on each result's own page.", false));
        }

        private static PreferenceCategory category(final PreferenceScreen screen,
                                                   final String title) {
            final PreferenceCategory cat = new PreferenceCategory(screen.getContext());
            cat.setTitle(title);
            cat.setIconSpaceReserved(false);
            screen.addPreference(cat);
            return cat;
        }

        private static void add(final PreferenceCategory cat,
                                final androidx.preference.Preference p) {
            p.setIconSpaceReserved(false);
            p.setSingleLineTitle(false);
            cat.addPreference(p);
        }

        private static EditTextPreference text(final Context c, final String key,
                                               final String title, final String hint) {
            final EditTextPreference p = new EditTextPreference(c);
            p.setKey(key);
            p.setTitle(title);
            p.setDialogMessage(hint);
            p.setDefaultValue("");
            p.setSummaryProvider(pref -> {
                final String v = ((EditTextPreference) pref).getText();
                return v == null || v.trim().isEmpty() ? "None" : v;
            });
            return p;
        }

        private static EditTextPreference number(final Context c, final String key,
                                                 final String title, final String def,
                                                 final String note, final boolean decimal) {
            final EditTextPreference p = new EditTextPreference(c);
            p.setKey(key);
            p.setTitle(title);
            p.setDialogMessage(note);
            p.setDefaultValue(def);
            p.setOnBindEditTextListener(e -> e.setInputType(InputType.TYPE_CLASS_NUMBER
                    | (decimal ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0)));
            p.setSummaryProvider(pref -> {
                final String v = ((EditTextPreference) pref).getText();
                return (v == null || v.trim().isEmpty() ? def : v) + " · " + note;
            });
            return p;
        }
    }
}

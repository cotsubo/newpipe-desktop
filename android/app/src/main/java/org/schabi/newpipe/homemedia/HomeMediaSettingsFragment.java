package org.schabi.newpipe.homemedia;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;

import org.schabi.newpipe.extractor.services.home.HomeMediaConfig;
import org.schabi.newpipe.settings.BasePreferenceFragment;

import java.io.IOException;
import java.util.Locale;

/** Settings → Home media: sign in to the home media server, addresses, Smart Play. */
public final class HomeMediaSettingsFragment extends BasePreferenceFragment {
    private Preference status;
    private Preference quickConnect;
    private Preference password;
    private Preference signOut;
    private Preference saved;
    private Preference saves;

    @Override
    public void onCreatePreferences(@Nullable final Bundle savedInstanceState,
                                    @Nullable final String rootKey) {
        final Context c = requireContext();
        final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(c);
        screen.setTitle("Home media");
        setPreferenceScreen(screen);

        status = add(screen, "Not signed in", null);
        quickConnect = add(screen, "Sign in with a code",
                "Easiest: this phone shows a code; type it into the Jellyfin app (Settings → "
                        + "Quick Connect) on any device that is already signed in.");
        quickConnect.setOnPreferenceClickListener(p -> {
            quickConnect();
            return true;
        });
        password = add(screen, "Sign in with user name and password", null);
        password.setOnPreferenceClickListener(p -> {
            passwordDialog();
            return true;
        });

        final PreferenceCategory playback = category(screen, "Playing");
        final SwitchPreferenceCompat smart = new SwitchPreferenceCompat(c);
        smart.setTitle("Smart Play");
        smart.setSummary("Films play in Auto: they start within a few seconds, and the picture "
                + "follows your connection. For a size you pick yourself (the quality button), "
                + "Smart Play downloads ahead and starts only when the film can play to the end "
                + "without pausing; on a slow connection it says how long that takes.");
        smart.setPersistent(false);
        smart.setChecked(HomeMedia.smartPlayOn(c));
        smart.setIconSpaceReserved(false);
        smart.setSingleLineTitle(false);
        smart.setOnPreferenceChangeListener((p, v) -> {
            HomeMedia.setSmartPlay(c.getApplicationContext(), (Boolean) v);
            return true;
        });
        playback.addPreference(smart);
        saved = add(playback, "Saved video", null);
        saved.setOnPreferenceClickListener(p -> {
            new AlertDialog.Builder(requireContext())
                    .setTitle("Delete saved video?")
                    .setMessage("Smart Play keeps what it downloaded so watching again starts "
                            + "at once. Deleting it frees the space; nothing on your server "
                            + "changes.")
                    .setPositiveButton("Delete", (d, w) -> new Thread(() -> {
                        SmartPlay.clearCache();
                        ui(this::refresh);
                    }, "home-media-clear").start())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });

        final PreferenceCategory youtube = category(screen, "Save to Home Media");
        add(youtube, "How to save a video, song or audiobook",
                "On a YouTube or Internet Archive video's page, tap its title, then Save to "
                        + "Home. Or Share → Save to Home Media, or long-press a video in a list "
                        + "→ Save to Home Media. Choose Video (Home Media → Saved videos), Song "
                        + "(Music) or Audiobook (Audiobookshelf). Your laptop downloads it; it "
                        + "shows up in a few minutes.");
        add(youtube, "Whole playlists",
                "On a YouTube playlist's page, tap Save to Home Media (under Play all), or "
                        + "long-press a playlist in a list. Choose Songs (Music) or Videos (Saved "
                        + "videos). Every video in it is saved in order, in a folder of its own, "
                        + "and the playlist shows up under Home Media → Playlists. Saving it again "
                        + "later adds only what is new.");
        add(youtube, "Torrents",
                "Tap a magnet link in the browser (or share it, or a link to a .torrent file) → "
                        + "Save to Home Media, then choose what it is: a Movie goes to Home Media "
                        + "→ Movies (a series of them together), a TV show to Shows. The laptop "
                        + "downloads it, "
                        + "puts it in the right place, and shares it back only until it has sent "
                        + "as much as it got (or for 30 minutes).");
        saves = add(youtube, "Saving to Home Media", "What you saved, with a bar for each "
                + "while the laptop downloads it.");
        saves.setOnPreferenceClickListener(p -> {
            SavesActivity.open(requireContext(), 0);
            return true;
        });

        final PreferenceCategory server = category(screen, "Server");
        final Preference addresses = add(server, "Server addresses", null);
        addresses.setOnPreferenceClickListener(p -> {
            addressesDialog(addresses);
            return true;
        });
        addresses.setSummary(addressSummary(c));
        signOut = add(server, "Sign out", "Also deletes the video saved on this phone.");
        signOut.setOnPreferenceClickListener(p -> {
            new AlertDialog.Builder(requireContext())
                    .setTitle("Sign out of home media?")
                    .setPositiveButton("Sign out", (d, w) -> new Thread(() -> {
                        HomeMedia.signOut(c.getApplicationContext());
                        ui(this::refresh);
                    }, "home-media-signout").start())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return true;
        });
        refresh();
    }

    @Override
    public void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        final Context c = getContext();
        if (c == null || status == null) {
            return;
        }
        final boolean in = HomeMediaConfig.isSignedIn();
        final String again = HomeMedia.signInAgainAs(c);
        status.setTitle(in ? "Signed in as " + HomeMedia.userName(c) : "Not signed in");
        status.setSummary(in
                ? "Your movies, courses, shows and music are under Home Media: open the menu "
                + "(☰), tap the service name at the top, and choose Home Media."
                : !again.isEmpty()
                ? "Your server and settings came with the import; the sign-in never does. "
                + "Sign in again here, as " + again + " (as on your other phone). With a "
                + "code is quickest."
                : "Sign in to watch your own movies, courses and music from your home media "
                + "server here, sorted like the rest of NewPipe.");
        quickConnect.setVisible(!in);
        password.setVisible(!in);
        signOut.setVisible(in);
        if (in) {
            refreshSaves();
        }
        saves.setVisible(in);
        new Thread(() -> {
            final long bytes = SmartPlay.cachedBytes();
            ui(() -> saved.setSummary(String.format(Locale.ROOT, "%.0f MB on this phone. "
                    + "Tap to delete it.", bytes / 1e6)));
        }, "home-media-size").start();
    }

    /** In short, how what you saved is doing; the bars are a tap away ({@link SavesActivity}). */
    private void refreshSaves() {
        final Context app = requireContext().getApplicationContext();
        new Thread(() -> {
            SaveToHome.flush(app);
            java.util.Map<String, Object> status = null;
            try {
                status = HomeMediaConfig.saveStatus();
            } catch (final Exception e) {
                // said below
            }
            final java.util.List<SaveProgress.Entry> entries = SaveProgress.build(
                    SaveToHome.recent(app), status, System.currentTimeMillis() / 1000, 1);
            int busy = 0;
            int notYet = 0;
            for (final SaveProgress.Entry e : entries) {
                if (e.phase == SaveProgress.Phase.DOWNLOADING
                        || e.phase == SaveProgress.Phase.QUEUED) {
                    busy++;
                } else if (e.active()) {
                    notYet++;
                }
            }
            final StringBuilder text = new StringBuilder();
            if (status == null) {
                text.append("Can't reach your home media server right now. ");
            }
            if (busy > 0) {
                text.append(busy).append(busy == 1 ? " download" : " downloads")
                        .append(" on the laptop (or in its queue). ");
            }
            if (notYet > 0) {
                text.append(notYet).append(" not picked up by the laptop yet. ");
            }
            if (busy == 0 && notYet == 0 && !entries.isEmpty()) {
                text.append("Last: ").append(entries.get(0).title).append(" — ")
                        .append(entries.get(0).line).append(' ');
            }
            text.append("Tap to see the progress bars.");
            final String summary = text.toString();
            ui(() -> saves.setSummary(summary));
        }, "home-media-saves").start();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Signing in
    //////////////////////////////////////////////////////////////////////////*/

    private void quickConnect() {
        final Context app = requireContext().getApplicationContext();
        final TextView text = message("Asking your server for a code…");
        final boolean[] closed = {false};
        final AlertDialog dialog = new AlertDialog.Builder(requireContext())
                .setTitle("Sign in with a code")
                .setView(padded(text))
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(d -> closed[0] = true);
        dialog.show();
        new Thread(() -> {
            try {
                final String address = HomeMedia.reachableAddress();
                if (address == null) {
                    ui(() -> text.setText(R_UNREACHABLE));
                    return;
                }
                final String[] secretAndCode = HomeMediaConfig.quickConnectStart(address);
                ui(() -> text.setText("Your code:  " + secretAndCode[1] + "\n\nOn a phone or "
                        + "computer that is signed in to Jellyfin (for example the Jellyfin "
                        + "app): Settings → Quick Connect, then type this code. This screen "
                        + "finishes by itself."));
                final long until = System.currentTimeMillis() + 10 * 60_000;
                while (!closed[0] && System.currentTimeMillis() < until) {
                    Thread.sleep(3000);
                    final HomeMediaConfig.Account account;
                    try {
                        if (!HomeMediaConfig.quickConnectApproved(address, secretAndCode[0])) {
                            continue;
                        }
                        account = HomeMediaConfig.quickConnectFinish(address, secretAndCode[0]);
                    } catch (final IOException e) {
                        // a blip (the Wi-Fi, Tailscale's name lookup): ask again in 3 seconds,
                        // the code stays good until it runs out. Seen on 2026-12-19: one failed
                        // lookup of the server's name ended the whole sign-in.
                        continue;
                    }
                    HomeMedia.signedIn(app, address, account);
                    ui(() -> {
                        dialog.dismiss();
                        Toast.makeText(app, "Signed in as " + account.userName,
                                Toast.LENGTH_LONG).show();
                        refresh();
                    });
                    return;
                }
                ui(() -> text.setText("The code ran out. Try again."));
            } catch (final InterruptedException e) {
                // closed
            } catch (final Exception e) {
                ui(() -> text.setText("Signing in didn't work: " + e.getMessage()));
            }
        }, "home-media-quick-connect").start();
    }

    private void passwordDialog() {
        final Context c = requireContext();
        final Context app = c.getApplicationContext();
        final EditText user = new EditText(c);
        user.setHint("User name");
        user.setInputType(InputType.TYPE_CLASS_TEXT);
        user.setSingleLine(true);
        final EditText pw = new EditText(c);
        pw.setHint("Password");
        pw.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pw.setSingleLine(true);
        final AlertDialog dialog = new AlertDialog.Builder(c)
                .setTitle("Sign in")
                .setView(padded(user, pw))
                .setPositiveButton("Sign in", null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    final String name = user.getText().toString().trim();
                    final String secret = pw.getText().toString();
                    v.setEnabled(false);
                    new Thread(() -> {
                        try {
                            final String address = HomeMedia.reachableAddress();
                            if (address == null) {
                                throw new IllegalStateException(R_UNREACHABLE);
                            }
                            final HomeMediaConfig.Account account =
                                    HomeMediaConfig.signIn(address, name, secret);
                            HomeMedia.signedIn(app, address, account);
                            ui(() -> {
                                dialog.dismiss();
                                Toast.makeText(app, "Signed in as " + account.userName,
                                        Toast.LENGTH_LONG).show();
                                refresh();
                            });
                        } catch (final Exception e) {
                            ui(() -> {
                                v.setEnabled(true);
                                Toast.makeText(app, e.getMessage(), Toast.LENGTH_LONG).show();
                            });
                        }
                    }, "home-media-sign-in").start();
                }));
        dialog.show();
    }

    private void addressesDialog(final Preference pref) {
        final Context c = requireContext();
        final EditText server = new EditText(c);
        server.setHint("Away (Tailscale), e.g. https://media.example.ts.net");
        server.setText(HomeMedia.server(c));
        server.setSingleLine(true);
        server.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        final EditText lan = new EditText(c);
        lan.setHint("At home (Wi-Fi), optional: found by itself when empty");
        lan.setText(HomeMedia.lan(c));
        lan.setSingleLine(true);
        lan.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(c)
                .setTitle("Server addresses")
                .setMessage("At home the app goes straight to the server over your Wi-Fi, "
                        + "which works without internet too. It finds the server there by "
                        + "itself; a fixed home address is only needed if that fails.\n\n"
                        + "The Tailscale address is for when you are away, with Tailscale on.")
                .setView(padded(server, lan))
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    HomeMedia.setAddresses(c.getApplicationContext(),
                            server.getText().toString(), lan.getText().toString());
                    pref.setSummary(addressSummary(c));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static final String R_UNREACHABLE = "Can't reach your home media server. Join your "
            + "home Wi-Fi, or turn on Tailscale when you are away, then try again.";

    /*//////////////////////////////////////////////////////////////////////////
    // Helpers
    //////////////////////////////////////////////////////////////////////////*/

    private static String addressSummary(final Context c) {
        final String s = HomeMedia.server(c);
        final String l = HomeMedia.lan(c);
        return "At home: over your Wi-Fi" + (l.isEmpty() ? "" : " (" + l + ")")
                + "\nAway: " + (s.isEmpty() ? "(none)" : s);
    }

    private TextView message(final String text) {
        final TextView t = new TextView(requireContext());
        t.setText(text);
        t.setTextSize(16);
        t.setTextIsSelectable(true);
        return t;
    }

    private LinearLayout padded(final android.view.View... views) {
        final LinearLayout box = new LinearLayout(requireContext());
        box.setOrientation(LinearLayout.VERTICAL);
        final int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        for (final android.view.View v : views) {
            box.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return box;
    }

    private void ui(final Runnable r) {
        final Activity a = getActivity();
        if (a != null) {
            a.runOnUiThread(() -> {
                if (isAdded()) {
                    r.run();
                }
            });
        }
    }

    private PreferenceCategory category(final PreferenceScreen screen, final String title) {
        final PreferenceCategory cat = new PreferenceCategory(screen.getContext());
        cat.setTitle(title);
        cat.setIconSpaceReserved(false);
        screen.addPreference(cat);
        return cat;
    }

    private Preference add(final PreferenceGroup group, final String title,
                           @Nullable final String summary) {
        final Preference p = new Preference(group.getContext());
        p.setTitle(title);
        p.setSummary(summary);
        p.setIconSpaceReserved(false);
        p.setSingleLineTitle(false);
        p.setPersistent(false);
        group.addPreference(p);
        return p;
    }
}

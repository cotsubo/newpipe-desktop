package org.schabi.newpipe.homemedia;

import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Share → "Save to Home Media": NewPipe's share button (in the player and on every video), and any
 * other app's, hands a YouTube link here; it asks video or song, and sends the request.
 */
public final class SaveToHomeActivity extends AppCompatActivity {
    private static final Pattern URL = Pattern.compile("https?://\\S+");

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Intent intent = getIntent();
        final String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        String title = intent.getStringExtra(Intent.EXTRA_SUBJECT);
        String url = null;
        if (text != null) {
            final Matcher m = URL.matcher(text);
            if (m.find()) {
                url = m.group();
                if (title == null || title.isBlank()) {
                    title = text.replace(url, "").trim();
                }
            }
        }
        SaveToHome.ask(this, url, title, this::finish);
    }
}

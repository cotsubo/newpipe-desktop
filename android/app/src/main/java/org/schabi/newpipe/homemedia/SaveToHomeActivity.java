package org.schabi.newpipe.homemedia;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Save to Home Media" from outside a video page: NewPipe's share button (in the player and on
 * every video) or any other app's hands a link here, and tapping a magnet link in the browser
 * opens it too. It asks what to save it as, and sends the request.
 */
public final class SaveToHomeActivity extends AppCompatActivity {
    private static final Pattern LINK = Pattern.compile("(?:https?://|magnet:\\?)\\S+",
            Pattern.CASE_INSENSITIVE);

    @Override
    protected void onCreate(@Nullable final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Intent intent = getIntent();
        String url = null;
        String title = intent.getStringExtra(Intent.EXTRA_SUBJECT);
        final Uri data = intent.getData();
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && data != null) {
            url = data.toString();                          // a magnet link someone tapped
        } else {
            final String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text != null) {
                final Matcher m = LINK.matcher(text);
                if (m.find()) {
                    url = m.group();
                    if (title == null || title.isBlank()) {
                        title = text.replace(url, "").trim();
                    }
                }
            }
        }
        final String magnetName = SaveToHome.magnetName(url);
        if (magnetName != null && (title == null || title.isBlank())) {
            title = magnetName;
        }
        SaveToHome.ask(this, url, title, false, this::finish);
    }
}

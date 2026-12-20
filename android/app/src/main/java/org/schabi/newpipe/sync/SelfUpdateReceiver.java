package org.schabi.newpipe.sync;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * NewPipe Sync's own updates ({@link SelfUpdate}): Android's installer reports here how an
 * install went, and Android says here that a new version of NewPipe Sync was installed.
 */
public final class SelfUpdateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(final Context context, final Intent intent) {
        try {
            final String action = intent.getAction();
            if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
                SelfUpdate.updated(context);
            } else if (SelfUpdate.ACTION_STATUS.equals(action)) {
                SelfUpdate.status(context, intent);
            }
        } catch (final RuntimeException | LinkageError e) {
            // never crash over an update: NewPipe's own check still offers it in the browser
            Log.w(SelfUpdate.TAG, "update report failed", e);
        }
    }
}

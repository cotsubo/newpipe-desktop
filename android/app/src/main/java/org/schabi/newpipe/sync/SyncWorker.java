package org.schabi.newpipe.sync;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.concurrent.TimeUnit;

/** Runs syncs in the background (Android lets them finish even after NewPipe is closed). */
public final class SyncWorker extends Worker {
    private static final String PERIODIC = "npd_sync_periodic";
    private static final String NOW = "npd_sync_now";
    private static final String MANUAL = "manual";

    public SyncWorker(@NonNull final Context context, @NonNull final WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        final Context context = getApplicationContext();
        NpdSync.syncBlocking(context, getInputData().getBoolean(MANUAL, false));
        Upstream.checkIfDue(context);
        SelfUpdate.checkIfDue(context); // NewPipe Sync's own updates
        return Result.success();
    }

    private static Constraints online() {
        return new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
    }

    /** About every hour, while the phone is online (and every day, the NewPipe release check). */
    static void schedulePeriodic(final Context context) {
        final PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(
                SyncWorker.class, 1, TimeUnit.HOURS)
                .setConstraints(online())
                .build();
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request);
    }

    /**
     * A sync soon. One already running finishes first (it is never cut off halfway); this one
     * then follows, so changes made meanwhile go along too.
     */
    static void now(final Context context, final boolean manual, final long delaySeconds) {
        final OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SyncWorker.class)
                .setConstraints(online())
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setInputData(new Data.Builder().putBoolean(MANUAL, manual).build())
                .build();
        WorkManager.getInstance(context).enqueueUniqueWork(
                NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, request);
    }
}

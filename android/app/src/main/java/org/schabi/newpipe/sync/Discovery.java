package org.schabi.newpipe.sync;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Finds the paired Mac on the home network by its Bonjour announcement ({@code _npdsync._tcp},
 * with the Mac's id in the TXT record), for when its address changed since pairing.
 */
final class Discovery {
    private static final String TYPE = "_npdsync._tcp";

    private Discovery() {
    }

    /** {host, port} of the Mac with this id; empty if it was not found in time. */
    @SuppressWarnings("deprecation") // resolveService: its replacement needs Android 14
    static List<String[]> find(final Context context, final String macId, final long timeoutMs) {
        final List<String[]> found = new ArrayList<>();
        final NsdManager nsd = (NsdManager) context.getApplicationContext()
                .getSystemService(Context.NSD_SERVICE);
        if (nsd == null || macId == null) {
            return found;
        }
        final BlockingQueue<NsdServiceInfo> seen = new LinkedBlockingQueue<>();
        final NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(final String type, final int code) {
                Log.w(NpdSync.TAG, "network search failed to start: " + code);
            }

            @Override
            public void onStopDiscoveryFailed(final String type, final int code) {
            }

            @Override
            public void onDiscoveryStarted(final String type) {
            }

            @Override
            public void onDiscoveryStopped(final String type) {
            }

            @Override
            public void onServiceFound(final NsdServiceInfo info) {
                seen.add(info);
            }

            @Override
            public void onServiceLost(final NsdServiceInfo info) {
            }
        };
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (final RuntimeException e) {
            Log.w(NpdSync.TAG, "network search failed", e);
            return found;
        }
        final long end = System.currentTimeMillis() + timeoutMs;
        try {
            while (found.isEmpty()) {
                final long left = end - System.currentTimeMillis();
                if (left <= 0) {
                    break;
                }
                final NsdServiceInfo info = seen.poll(left, TimeUnit.MILLISECONDS);
                if (info == null) {
                    break;
                }
                // one resolve at a time (older Android refuses a second one meanwhile)
                final CountDownLatch done = new CountDownLatch(1);
                nsd.resolveService(info, new NsdManager.ResolveListener() {
                    @Override
                    public void onResolveFailed(final NsdServiceInfo s, final int code) {
                        done.countDown();
                    }

                    @Override
                    public void onServiceResolved(final NsdServiceInfo s) {
                        final Map<String, byte[]> txt = s.getAttributes();
                        final byte[] id = txt == null ? null : txt.get("id");
                        if (id != null && macId.equals(new String(id, StandardCharsets.UTF_8))
                                && s.getHost() != null) {
                            synchronized (found) {
                                found.add(new String[]{s.getHost().getHostAddress(),
                                        String.valueOf(s.getPort())});
                            }
                        }
                        done.countDown();
                    }
                });
                done.await(3, TimeUnit.SECONDS);
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (final RuntimeException e) {
            Log.w(NpdSync.TAG, "network search failed", e);
        } finally {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (final RuntimeException ignored) {
                // already stopped
            }
        }
        synchronized (found) {
            return new ArrayList<>(found);
        }
    }
}

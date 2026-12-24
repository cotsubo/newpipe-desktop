package npd.vpntest;

import android.content.Intent;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.util.Log;

/**
 * A VPN for one address of YouTube's, the one NewPipe Sync asks Android about (VpnRefusal). To the
 * app it looks like a VPN for everything, while YouTube's other addresses are reached as ever, and
 * YouTube refuses this machine by itself: GitHub's are data-centre addresses, as a VPN's are.
 */
public class Tunnel extends VpnService {
    private ParcelFileDescriptor tun;

    @Override
    public int onStartCommand(final Intent intent, final int flags, final int id) {
        try {
            tun = new Builder().setSession("Test VPN").addAddress("198.18.0.2", 32)
                    .addRoute("142.250.64.78", 32).establish();
        } catch (final Exception e) {
            Log.e("TestVpn", "no VPN", e);
        }
        Log.i("TestVpn", tun == null ? "not up" : "up");
        return START_NOT_STICKY;
    }
}

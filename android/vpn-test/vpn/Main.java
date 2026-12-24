package npd.vpntest;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;
import android.widget.TextView;

/** Opened with "on", it starts the VPN; otherwise it only shows that it was opened. */
public class Main extends Activity {
    @Override
    protected void onCreate(final Bundle state) {
        super.onCreate(state);
        final TextView text = new TextView(this);
        text.setText("The VPN's own app");
        setContentView(text);
        if (getIntent().getBooleanExtra("on", false)) {
            if (VpnService.prepare(this) != null) {
                throw new IllegalStateException("not allowed: appops set <package> ACTIVATE_VPN allow");
            }
            startService(new Intent(this, Tunnel.class));
            finish();
        }
    }
}

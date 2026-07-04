package com.yourcompany.parentaldns;

import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Required by Android for any app that wants to become a Profile Owner
 * or Device Owner. Must be declared in AndroidManifest.xml with the
 * BIND_DEVICE_ADMIN permission - see AndroidManifest_additions.xml.
 */
public class AdminReceiver extends DeviceAdminReceiver {

    private static final String TAG = "AdminReceiver";

    @Override
    public void onEnabled(Context context, Intent intent) {
        super.onEnabled(context, intent);
        Log.i(TAG, "Device admin enabled");
    }

    @Override
    public void onProfileProvisioningComplete(Context context, Intent intent) {
        super.onProfileProvisioningComplete(context, intent);
        // This fires once the user finishes Android's own "Setting up your
        // profile" screens. This is the moment to lock down VPN/DNS config
        // so the kid can't bypass the filter afterward.
        Log.i(TAG, "Managed profile provisioning complete - applying restrictions");
        ProfileLockdown.applyRestrictions(context);

        // Also make sure the DNS filter VPN is running inside the new profile.
        Intent startVpn = new Intent(context, DnsFilterVpnService.class);
        startVpn.setAction(DnsFilterVpnService.ACTION_START);
        context.startService(startVpn);
    }

    @Override
    public void onDisabled(Context context, Intent intent) {
        super.onDisabled(context, intent);
        Log.w(TAG, "Device admin disabled - filtering protections are no longer enforced");
    }
}

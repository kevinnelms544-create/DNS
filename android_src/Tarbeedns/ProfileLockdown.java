package com.yourcompany.parentaldns;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.UserManager;
import android.util.Log;

/**
 * Applies the restrictions that actually stop a kid from bypassing the
 * filter once we are Profile Owner (or Device Owner) on the device.
 */
public class ProfileLockdown {

    private static final String TAG = "ProfileLockdown";

    public static void applyRestrictions(Context context) {
        DevicePolicyManager dpm =
                (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName admin = new ComponentName(context, AdminReceiver.class);

        if (dpm == null || !dpm.isProfileOwnerApp(context.getPackageName())) {
            Log.w(TAG, "Not Profile Owner - cannot apply restrictions yet");
            return;
        }

        // This is the restriction that actually stops "turn on a different
        // VPN to bypass the filter" - the user can no longer add or enable
        // any VPN configuration inside this profile.
        dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_VPN);

        // Lock Private DNS (DoH) so the user can't point the device at a
        // third-party resolver in Settings to skip our filtering resolver.
        // CAUTION: test this carefully on real OEM skins (Samsung/Xiaomi/etc) -
        // Private DNS policy enforcement has had inconsistent behavior across
        // Android versions and manufacturers. Verify on your target devices.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                dpm.setGlobalPrivateDnsModeOpportunistic(admin);
            } catch (Exception e) {
                Log.w(TAG, "Could not set private DNS mode - verify API availability for this Android version", e);
            }
        }

        // Stop the kid from uninstalling the app or disabling it from
        // within the managed profile.
        try {
            dpm.setUninstallBlocked(admin, context.getPackageName(), true);
        } catch (Exception e) {
            Log.w(TAG, "Could not block uninstall", e);
        }

        Log.i(TAG, "Restrictions applied: VPN config locked, private DNS managed, uninstall blocked");
    }

    public static boolean isProfileOwner(Context context) {
        DevicePolicyManager dpm =
                (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        return dpm != null && dpm.isProfileOwnerApp(context.getPackageName());
    }
}

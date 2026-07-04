"""

Every direct Android-API / pyjnius call lives in this file so the rest of
the app stays plain Python. This calls into:
  - android.net.VpnService            (built into Android)
  - android.app.admin.DevicePolicyManager  (built into Android)
  - com.yourcompany.parentaldns.DnsFilterVpnService  (our Java class)
  - com.yourcompany.parentaldns.AdminReceiver         (our Java class)

IMPORTANT FOR YOUR ANDROID DEV:
  Replace every occurrence of "com.yourcompany.parentaldns" below with
  your actual applicationId / package name, and keep it consistent with
  AndroidManifest_additions.xml and the .java files.
"""

from jnius import autoclass, cast

PACKAGE = "com.yourcompany.parentaldns"

PythonActivity = autoclass("org.kivy.android.PythonActivity")
Intent = autoclass("android.content.Intent")
ComponentName = autoclass("android.content.ComponentName")
Context = autoclass("android.content.Context")
VpnService = autoclass("android.net.VpnService")
DevicePolicyManager = autoclass("android.app.admin.DevicePolicyManager")

REQUEST_CODE_VPN_PERMISSION = 7001
REQUEST_CODE_PROFILE_PROVISIONING = 7002

_activity = PythonActivity.mActivity


def _dpm():
    service = _activity.getSystemService(Context.DEVICE_POLICY_SERVICE)
    return cast("android.app.admin.DevicePolicyManager", service)


def _admin_component():
    return ComponentName(_activity.getPackageName(), f"{PACKAGE}.AdminReceiver")


# ---------------------------------------------------------------------------
# VPN permission + service control
# ---------------------------------------------------------------------------

def is_vpn_permission_granted() -> bool:
    """VpnService.prepare() returns null if permission is already granted."""
    prepare_intent = VpnService.prepare(_activity)
    return prepare_intent is None


def request_vpn_permission() -> bool:
    """
    Returns True if permission was already granted. If not, launches the
    system VPN-permission dialog and returns False - the app should
    re-check (e.g. on resume / on the status screen) since this call
    does not block for the result.
    """
    prepare_intent = VpnService.prepare(_activity)
    if prepare_intent is None:
        return True
    _activity.startActivityForResult(prepare_intent, REQUEST_CODE_VPN_PERMISSION)
    return False


def start_vpn_service():
    service_intent = Intent(_activity, autoclass(f"{PACKAGE}.DnsFilterVpnService"))
    service_intent.setAction(f"{PACKAGE}.action.START")
    _activity.startService(service_intent)


def stop_vpn_service():
    service_intent = Intent(_activity, autoclass(f"{PACKAGE}.DnsFilterVpnService"))
    service_intent.setAction(f"{PACKAGE}.action.STOP")
    _activity.startService(service_intent)


# ---------------------------------------------------------------------------
# Managed profile provisioning (this is what blocks the "other VPN" bypass)
# ---------------------------------------------------------------------------

def start_profile_provisioning():
    """
    Launches Android's own managed-profile setup flow. We cannot skip or
    customize these system screens - that's intentional on Android's part,
    so a regular app can't silently lock down a device. When the user
    finishes, Android creates the managed profile, copies this app into
    it, and relaunches it there - AdminReceiver.onProfileProvisioningComplete()
    fires at that point and applies the actual lockdown.
    """
    action = "android.app.action.PROVISION_MANAGED_PROFILE"
    intent = Intent(action)
    intent.putExtra(
        "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME",
        _admin_component(),
    )
    _activity.startActivityForResult(intent, REQUEST_CODE_PROFILE_PROVISIONING)


def is_profile_owner() -> bool:
    dpm = _dpm()
    if dpm is None:
        return False
    return bool(dpm.isProfileOwnerApp(_activity.getPackageName()))

# Parental DNS Filter - Beta Build Package

## What this does
Filters DNS so adult/explicit sites don't resolve on the device, and uses
Android's managed-profile (Profile Owner) mechanism so a kid can't bypass
it by switching on a different VPN app.

## Honest summary of what's complete vs. what your dev still has to do

**Fully written, drop in as-is:**
- `main.py` / `android_bridge.py` - the whole onboarding UI and all Python-side logic.
- `android_src/com/yourcompany/parentaldns/*.java` - the VPN service, admin receiver, and lockdown logic. Complete and functional.
- `android_src/res/xml/device_admin_receiver.xml` - required Android resource.
- `buildozer.spec` - configured for pyjnius + custom Java source.

**Needs ~30-60 min of mechanical wiring (not redesign):**
- Merge `AndroidManifest_additions.xml` into the manifest buildozer/p4a generates. Buildozer copies Java *source* automatically (`android.add_src`) but does **not** auto-merge manifest entries for custom services/receivers - this is a one-time manual step, or move to an Android Studio project if iterating further.
- Replace `com.yourcompany.parentaldns` everywhere with your real package name (5 files: 3 `.java`, `android_bridge.py`, `buildozer.spec`, manifest snippet).
- Decide on `android:foregroundServiceType` for your target API (Play policy around foreground-service types for VPN/parental-control apps shifts periodically - check current Play Console requirements before submitting).

## Architecture

```
User installs app -> "I Agree" (T&Cs)
        |
        v
Request VPN permission (1 system dialog)
        |
        v
Start DnsFilterVpnService -> intercepts DNS, relays to
                              CleanBrowsing Family Filter
                              (185.228.168.168) which blocks
                              adult content at the resolver
        |
        v
Launch ACTION_PROVISION_MANAGED_PROFILE
 (Android's own setup screens - a few taps, not a factory reset)
        |
        v
App relaunches inside the new managed profile
        |
        v
AdminReceiver.onProfileProvisioningComplete() fires
        |
        v
ProfileLockdown.applyRestrictions():
  - DISALLOW_CONFIG_VPN  -> kid can't add/enable a different VPN
  - Private DNS locked   -> kid can't switch to a DoH provider to bypass
  - Uninstall blocked
```

## Why it's structured this way (don't let anyone "simplify" this away)

- **VpnService and DeviceAdminReceiver must be real Android components**,
  declared in the manifest, instantiated by the OS via reflection. Python
  cannot register classes as these components at runtime - this is an
  Android platform restriction, not a limitation of this codebase. That's
  why the filtering/lockdown logic is in Java while the UI/orchestration
  is in Python via pyjnius.
- **Only DNS-server IPs are routed into the VPN tunnel** (not all
  traffic), which is what keeps this from slowing the device down -
  see `collectDnsServerIpsToIntercept()` in `DnsFilterVpnService.java`.
- **DISALLOW_CONFIG_VPN requires Profile or Device Owner.** There is no
  way to block "install a different VPN app" from a normal installed
  app - Google deliberately closed that path. The managed-profile flow
  is the realistic way to get this without a factory reset.

## Known limitations (beta scope - test these explicitly)

- IPv4 + UDP DNS only. IPv6 and DNS-over-TCP queries aren't filtered.
- DNS-over-HTTPS/TLS bypasses port-53 filtering entirely; the Private DNS
  lockdown in `ProfileLockdown.java` is meant to close this, but **test
  on your actual target OEMs/Android versions** - Private DNS policy
  enforcement has had inconsistent behavior across manufacturers.
- If the managed-profile step is skipped or fails, filtering still works
  but a different VPN app can fully bypass it - the status screen flags
  this explicitly so it's not silently broken.
- The Java VPN service does its upstream DNS round-trip synchronously per
  query on one thread. Fine for a beta; note in the code where a thread
  pool should go before scaling up.
- `onActivityResult` isn't hooked precisely (pyjnius/python-for-android
  limitation) - the app re-checks status on resume instead. Functionally
  fine, just not instantaneous. A custom `MainActivity.java extends
  PythonActivity` overriding `onActivityResult` and broadcasting back to
  Python is the cleaner v2 fix if exact timing matters.

## TODO - start here

- [ ] **Verify folder structure** - `.java` files must be nested at
      `android_src/com/yourcompany/parentaldns/*.java` (matching their
      `package` declaration) and the XML resource at
      `android_src/res/xml/device_admin_receiver.xml`. If anything got
      flattened during transfer, restore the nesting before building.
- [ ] **Rename the package** - replace every occurrence of
      `com.yourcompany.parentaldns` with our real applicationId, across:
      `android_bridge.py`, `buildozer.spec`, all 3 `.java` files, and
      `AndroidManifest_additions.xml`. Keep it identical in all of them.
- [ ] **Run a first buildozer build** (`buildozer android debug`) to let
      it generate the Android project skeleton.
- [ ] **Merge `AndroidManifest_additions.xml`** into the generated
      `AndroidManifest.xml` (under `.buildozer/android/platform/build-*/
      dists/<app>/src/main/AndroidManifest.xml`). Buildozer does NOT do
      this automatically.
- [ ] **Decide on `android:foregroundServiceType`** for our target API -
      check current Play Console policy for VPN/parental-control
      foreground services before finalizing.
- [ ] **Rebuild and install on a test device.** Walk through: agree
      screen -> VPN permission dialog -> managed-profile provisioning ->
      confirm status screen shows both VPN + profile-owner as active.
- [ ] **Test the actual filter**: visit a known adult site, confirm it
      fails to resolve (should error rather than load).
- [ ] **Test the bypass case pre-fix**: skip the profile-provisioning
      step, enable a different VPN app, confirm filtering does in fact
      stop (so we know the dependency is real) - then redo with
      provisioning completed and confirm the other VPN can no longer
      even be enabled.
- [ ] **Test Private DNS lockdown** specifically on our actual target
      devices/OEMs (Samsung, Pixel, Xiaomi, etc.) - this has had
      inconsistent enforcement across manufacturers historically.
- [ ] **(Optional, v2)** Add a custom `MainActivity.java extends
      PythonActivity` overriding `onActivityResult` for instant status
      updates instead of the on-resume polling fallback currently used.

## Files
```
parental_dns_filter/
├── main.py                          Kivy UI (Python)
├── android_bridge.py                pyjnius calls into Android APIs (Python)
├── buildozer.spec
└── android_src/
    ├── AndroidManifest_additions.xml   merge into generated manifest
    ├── com/yourcompany/parentaldns/
    │   ├── DnsFilterVpnService.java
    │   ├── AdminReceiver.java
    │   └── ProfileLockdown.java
    └── res/xml/device_admin_receiver.xml
```
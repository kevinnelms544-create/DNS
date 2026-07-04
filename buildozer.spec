[app]
title = Parental DNS Filter
package.name = parentaldns
package.domain = com.yourcompany

source.dir = .
source.include_exts = py,png,jpg,kv,atlas,xml

version = 0.1.0

requirements = python3,kivy,pyjnius

orientation = portrait
fullscreen = 0

# Minimum/target API - VpnService.Builder.setMetered() etc need API 22+;
# DISALLOW_CONFIG_VPN on profile owner historically had version-specific
# quirks, so test on a couple of API levels (29, 31, 34) before shipping.
android.minapi = 26
android.api = 34
android.ndk = 25b

android.permissions = INTERNET,ACCESS_NETWORK_STATE,BIND_VPN_SERVICE

# Copies our custom Java source (the VpnService, AdminReceiver,
# ProfileLockdown) into the generated Android project's src tree.
# This does NOT merge manifest entries - see AndroidManifest_additions.xml
# for what still needs manual wiring.
android.add_src = android_src/com

# Copies res/xml/device_admin_receiver.xml into the generated project.
android.add_resources = android_src/res

android.archs = arm64-v8a, armeabi-v7a

[buildozer]
log_level = 2
warn_on_root = 1

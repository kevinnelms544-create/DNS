from kivy.app import App
from kivy.uix.screenmanager import ScreenManager, Screen
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.label import Label
from kivy.uix.button import Button
from kivy.clock import Clock

import android_bridge as bridge


class WelcomeScreen(Screen):
    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        layout = BoxLayout(orientation="vertical", padding=24, spacing=16)
        layout.add_widget(Label(
            text=(
                "Parental DNS Filter\n\n"
                "This app blocks adult/explicit content by filtering DNS "
                "requests on this device. To set this up, you'll briefly "
                "see Android's own device-setup screens - this is required "
                "by Android, not an extra step we added.\n\n"
                "By continuing you agree to the Terms & Conditions and "
                "Privacy Policy."
            ),
            halign="center",
            valign="middle",
        ))
        agree_btn = Button(text="I Agree - Continue", size_hint=(1, 0.2))
        agree_btn.bind(on_release=self.on_agree)
        layout.add_widget(agree_btn)
        self.add_widget(layout)

    def on_agree(self, *_):
        self.manager.current = "setup"


class SetupScreen(Screen):
    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self.layout = BoxLayout(orientation="vertical", padding=24, spacing=16)
        self.status_label = Label(text="Tap below to set up protection.")
        self.layout.add_widget(self.status_label)

        setup_btn = Button(text="Set Up Protection", size_hint=(1, 0.2))
        setup_btn.bind(on_release=self.on_setup)
        self.layout.add_widget(setup_btn)

        self.add_widget(self.layout)

    def on_setup(self, *_):
        self.status_label.text = "Starting setup..."
        # Step 1: request VPN permission (single system dialog).
        granted = bridge.request_vpn_permission()
        if granted:
            bridge.start_vpn_service()

        # Step 2: kick off managed-profile provisioning. This is what
        # actually prevents the "turn on a different VPN to bypass it"
        # case. The system handles the rest of this flow; our app gets
        # relaunched automatically inside the new profile when it's done.
        bridge.start_profile_provisioning()

        self.status_label.text = (
            "Follow the on-screen steps to finish setup. "
            "The app will reopen automatically when done."
        )
        self.manager.current = "status"


class StatusScreen(Screen):
    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self.layout = BoxLayout(orientation="vertical", padding=24, spacing=16)
        self.status_label = Label(text="Checking status...")
        self.layout.add_widget(self.status_label)

        recheck_btn = Button(text="Re-check Status", size_hint=(1, 0.2))
        recheck_btn.bind(on_release=lambda *_: self.refresh_status())
        self.layout.add_widget(recheck_btn)

        self.add_widget(self.layout)

    def on_enter(self):
        self.refresh_status()

    def refresh_status(self):
        vpn_active = bridge.is_vpn_permission_granted()
        profile_owner = bridge.is_profile_owner()

        lines = []
        lines.append(f"DNS filter VPN permission: {'granted' if vpn_active else 'NOT granted'}")
        lines.append(f"Profile lockdown active: {'yes' if profile_owner else 'no'}")

        if vpn_active and profile_owner:
            lines.append("\nProtection fully active.")
            # Make sure the service is actually running too, not just permitted.
            bridge.start_vpn_service()
        elif vpn_active and not profile_owner:
            lines.append(
                "\nFiltering is active, but a different VPN app could "
                "still bypass it. Finish profile setup for full protection."
            )
        else:
            lines.append("\nProtection is not active yet.")

        self.status_label.text = "\n".join(lines)


class ParentalDnsApp(App):
    def build(self):
        sm = ScreenManager()
        sm.add_widget(WelcomeScreen(name="welcome"))
        sm.add_widget(SetupScreen(name="setup"))
        sm.add_widget(StatusScreen(name="status"))
        sm.current = "welcome"
        return sm

    def on_resume(self):
        # Re-check state whenever the app comes back to the foreground -
        # this is our stand-in for onActivityResult (see README). After
        # the system provisioning flow finishes, Android relaunches us,
        # which triggers this.
        sm = self.root
        if sm and sm.current == "status":
            Clock.schedule_once(lambda *_: sm.get_screen("status").refresh_status(), 0.5)
        return True


if __name__ == "__main__":
    ParentalDnsApp().run()

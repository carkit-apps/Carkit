# Carkit in detail

How to install it, in short: the [README](../README.md#get-started).

## Every page

Every function has its own page and its own switch. In a new install most of them are off. These are on, and you can
switch them off: pressing unlock twice on the key stops a charge, Android Auto and your home Wi-Fi take turns (once you
have entered the Wi-Fi's name), and a stuck Wi-Fi connection is repaired. The car's ADB is left as it is until you choose
otherwise on the page ADB access.

| Page | What it is for |
|---|---|
| **Charging** | Stops AC charging at the level you set, with a full charge every so many days. Stop and start by hand, by the key, or when a door opens. A daily record of the battery's capacity. |
| **Android Auto** | Lets Android Auto and your home Wi-Fi take turns with the one Wi-Fi radio. *Connect my phone* (on from the start): while you drive, the car calls your phone by Bluetooth until it is connected, and only yours: the phone set for the active driver in Custom Profiles, or without driver profiles the one that is connected (with none connected, the one connected last). If the car connected another phone than the active driver's, the right one takes over once, but not during a call. Android Auto is started again if it stops. *Use Android Auto* switches all of this off; Carkit does not start Android Auto on an iPhone. *Stop Android Auto* keeps it off until you start it again or the car has been off. *No restrictions while driving* (for the passenger, with a warning of its own): Android Auto is told that the car is parked. *Bluetooth off when you have left the car* (on from the start): a car charging at home doesn't take your phone's sound. |
| **Loudspeaker** | The car's outside speaker for your voice, for the car's music, or both. It stops above the speed you set (as it comes: when the car moves). The pedestrian warning sound is off meanwhile: whether and where you may do that depends on your country. |
| **Lights** | Ambient light from sunset to sunrise, or with the headlamps. The screen's night look by sunrise and sunset. |
| **Comfort** | Rapid cooling when you drive off. While Rapid Cooling runs: fresh air as long as the cabin is hotter than outside, then recirculation. Seat massage, but not at every trip. |
| **Trip meter** | The car's *Current Trip* starts at 0 each time you drive off after the car has been off, or at a tap. The Tripmeter is never touched. |
| **Car appearance** | Another colour or pattern for the 3D car of the 360° view. Or a sleigh. |
| **Home Wi-Fi** | Keeps Wi-Fi on while the car charges at home, repairs a stuck connection, can keep the car awake. |
| **Home Assistant** | Sends the car's state to your own MQTT broker, on your home Wi-Fi. Home Assistant can also set the climate and start Rapid Cooling; locking, unlocking and closing the windows are off until you switch them on, and work only in P. *Also away from home* (off until you switch it on) sends the same values over the internet to a webhook of your Home Assistant: [how to set it up](home-assistant.md). |
| **ADB access** | ADB has no password on this car. If you want, Carkit keeps it closed and opens it only when a computer that you paired asks (*When Carstick asks*), with the script `tools\adb-open.ps1`. [Carstick](https://github.com/carkit-apps/Carstick), an app store for the car on a Windows computer, does the same by itself; you don't need it. |

**With Custom Profiles** (an app by somebody else): Carkit follows the driver chosen there, and waits wherever Custom
Profiles already does the same thing. The two never work on one thing at the same time.

## Will it work in my car?

Only in an EX5, if at all. Carkit uses the vehicle service that the EX5's head unit runs on `localhost:40004`, and
property numbers that are not documented. They may differ between versions of the car's software and between regions, even
where the version has the same name, so **some or all of it may not work, or do something else, in yours**.
*No restrictions while driving* checks the car's Android Auto app byte for byte and does nothing when it is another
version. Some functions need root through the car's own ADB, which your car may not give: Car appearance, "No restrictions
while driving", "Connect my phone", the car's own sound outside, and following Custom Profiles. Carkit asks the car; if it
says no, these are greyed out with an ⓘ that says why, and everything else works.

Do not install it in another model.

## Permissions

Carstick gives them, or *Give them now* in Carkit. By hand (the EX5 runs its apps as Android user 10):

```
adb shell pm grant --user 10 dev.ex5.carkit android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant --user 10 dev.ex5.carkit android.permission.ACCESS_FINE_LOCATION
adb shell pm grant --user 10 dev.ex5.carkit android.permission.ACCESS_BACKGROUND_LOCATION
adb shell pm grant --user 10 dev.ex5.carkit android.permission.DUMP
adb shell pm grant --user 10 dev.ex5.carkit android.permission.PACKAGE_USAGE_STATS
```

| Permission | For |
|---|---|
| WRITE_SECURE_SETTINGS | ADB access: opening and closing ADB. Nothing else is written with it. |
| Location, also in the background | The name of the Wi-Fi (Android hides it otherwise), and the place for sunrise and sunset. |
| DUMP, PACKAGE_USAGE_STATS | Seeing whether the car's Camping mode runs, before Carkit keeps the car awake. |
| Microphone (asked on its page) | Loudspeaker, only while you talk or play the car's sound outside. |

## Build

Windows, PowerShell, a JDK 17 or later, and the Android SDK (platform 34). Copy `local.example.json` to `local.json` and
fill in the folders. The signing key is Android's public test key, `testkey.pk8` and `testkey.x509.pem` from
[AOSP](https://android.googlesource.com/platform/build/+/refs/heads/main/target/product/security/).

```powershell
.\build.ps1            # desk tests, then dist\carkit-<version>.apk
```

The scripts `tests\emulator*.ps1` run the app on a throwaway Android 11 emulator against a pretend car
(`tests\fake_vhal.py`). They are never for a real car. Some need older APKs, or files of the car, that are not here.

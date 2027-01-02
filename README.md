<p align="center">
  <img src="docs/icon.png" width="104" height="104" alt="Carkit icon">
</p>

<h1 align="center">Carkit</h1>

<p align="center">
  <strong>Small fixes and extras for the Geely EX5 that the car does not have.</strong><br>
  One app on the car's screen. You switch on only what you like.
</p>

<p align="center"><a href="#get-started"><strong>Get started</strong></a></p>

<p align="center">Apps for the EX5: <a href="https://github.com/carkit-apps/Carstick">Carstick</a> · <strong>Carkit</strong> · <a href="https://github.com/carkit-apps/AutoCam">AutoCam</a> · <a href="https://github.com/carkit-apps/AutoTether">AutoTether</a></p>

<p align="center">
  <img src="docs/charging.png" width="80%" alt="The page Charging: battery at 72 %, charging, and the charge limit">
</p>

> **Experimental, and not tested in your car.** Carkit talks to the car and changes how some things behave. It may not work in yours, and you use it at your own risk: read [No warranty, no liability](#no-warranty-no-liability) first.

## Get started

> **Before you start:** your car has to accept apps from a computer. That setting is called *wireless ADB*, and you open it in the car yourself. How to do that is not part of this project: owners' groups for the EX5 are the place to ask.

1. **On a Windows computer**, download [Carstick.exe](https://github.com/carkit-apps/Carstick/releases/latest) and start it. If Windows says that it doesn't know the app, click *More info*, then *Run anyway*.
2. **Connect:** put the car and the computer on the same Wi-Fi, then click **Connect to the car**. If the car asks "Allow USB debugging?", tick *Always allow* and tap *Allow*.
3. **Install:** click **Install** next to Carkit.
4. **In the car**, open Carkit once and accept its text. Then look through its pages and switch on what you like.

No Windows computer, or something doesn't work? See [Help](#help).

## What it can do

- 🔋 **Charging:** stops at the level you set, with a full charge every so many days.
- 📱 **Android Auto:** connects your phone again by itself while you drive, and turns the car's Bluetooth off when you have left.
- ❄️ **Comfort:** Rapid Cooling and seat massage by themselves when you drive off.
- 💡 **Lights:** ambient light and the screen's night look follow the sun.
- 📢 **Loudspeaker:** your voice or your music outside the car. Follow the rules of your country.
- 🧭 **Trip meter:** *Current Trip* starts at 0 each time you drive off.
- 🎨 **Car appearance:** another colour for the 3D car of the 360° view. Or a sleigh.
- 🏠 **Home Assistant:** the car's values in your smart home, also [away from home](#home-assistant-away-from-home).

Most of it is off until you switch it on. [Every page in detail](docs/details.md#every-page)

**What leaves the car:** nothing, except what you set up yourself (Home Assistant), and a few map pictures from
OpenStreetMap when you look at your home location on the map. No account, no statistics, no update check.

## More for your EX5

Free apps that go well together. Take one, or all of them.

| | | |
|---|---|---|
| <a href="https://github.com/carkit-apps/Carstick"><img src="https://raw.githubusercontent.com/carkit-apps/Carstick/main/branding/png/logo-128.png" width="56" alt=""></a> | **[Carstick](https://github.com/carkit-apps/Carstick)** | The app store for your EX5, on a Windows computer. **Start here:** it installs all the others with one click. |
| <a href="https://github.com/carkit-apps/AutoCam"><img src="https://raw.githubusercontent.com/carkit-apps/Carstick/main/apps/icons/public/autocam.png" width="56" alt=""></a> | **[AutoCam](https://github.com/carkit-apps/AutoCam)** | A dashcam with the four cameras your car already has. It records by itself when you drive. |
| <a href="https://github.com/carkit-apps/AutoTether"><img src="https://raw.githubusercontent.com/carkit-apps/AutoTether/main/docs/icon.png" width="56" alt=""></a> | **[AutoTether](https://github.com/carkit-apps/AutoTether)** | Your phone's internet on the car's screen, while Android Auto runs. |

## Help

**Something is greyed out.** Tap the ⓘ next to it. Some functions need root access, which not every car gives. Everything else works without it.

**"Permissions missing" on the Overview.** Tap **Give them now** while the car's wireless ADB is open. Carstick normally does this for you.

**No Windows computer?** Download the APK file from the [release page](https://github.com/carkit-apps/Carkit/releases/latest) and install it any way that works in your car. Then open Carkit and tap **Give them now**, while wireless ADB is still open.

**Update:** click *Update* in Carstick, or install the new APK over the old one. Your settings stay.

**Remove:** switch off *No restrictions while driving* and put the original car look back, then uninstall Carkit as any app. A restart of the head unit undoes both as well.

**More:** [every page, permissions, will it work in my car, building it yourself](docs/details.md).

## Home Assistant away from home

At home, Carkit sends the car's values to your own MQTT broker. It can also send them to your Home Assistant when the car is somewhere else. Off until you switch it on, and the car can't be controlled this way. [How to set it up, with the automation to copy](docs/home-assistant.md)

## Known limits

- No car, region or software version is promised to work.
- The stop at the charge limit works on AC. At a fast charger the car decides.
- Playing the car's music outside is new. It needs root through the car's own ADB, and a head unit whose sound processor
  gives back what it plays in the same place. Navigation voices are heard inside only, and during a phone call it is
  silent outside.
- The head unit switches itself off some minutes after the car. Carkit then does nothing until it wakes.
- The APK is signed with the public test key that this head unit expects of its apps. Anyone can sign with that key, so
  take the APK from a place you trust, or build it yourself.

## No warranty, no liability

This is the text that Carkit asks you to accept at its first start:

> Carkit is a free hobby project for research and testing. The maker of your car has not made it, checked it or approved it.
>
> It was **not tested in your car**. Cars and their software differ, also between versions and regions: yours may react differently.
>
> It changes how the car behaves. It can fail at any moment, drain the battery, cause damage or affect your warranty. Do not set it up while driving, never rely on it for safety, and follow the law where you drive.
>
> **You use it entirely at your own risk.** It is provided "as is", with all its faults and without any warranty. You stay responsible for the car, for your driving and for the safety of everyone in and around the car.
>
> To the fullest extent the law allows, the authors are not liable for any injury, death, damage, loss, cost or fine, direct or indirect, whatever the cause, including negligence, even if they were told it could happen. If others make a claim because of how you used Carkit, you answer for it, not the authors.

## Licence

[GPL-3.0](LICENSE). The libraries inside are under the Apache License 2.0: [licenses/THIRD-PARTY.md](licenses/THIRD-PARTY.md).

Geely, EX5, Flyme, Android Auto, Home Assistant and Custom Profiles are names of their owners, used here only to say what
Carkit works with.

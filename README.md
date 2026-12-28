# Carkit

**An app for the head unit of the Geely EX5: small fixes and extras that the car does not have.**

> **Experimental, and not tested in your car.** Carkit talks to the car and changes how some things
> behave. No version of the car's software is supported, and it may not work in yours. The maker of the car has nothing to
> do with it.
> You use it at your own risk: read [No warranty, no liability](#no-warranty-no-liability) first. Carkit shows the same text
> at its first start and does nothing before you accept it.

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

## What it does

Every function has its own page and its own switch. In a new install most of them are off. These are on, and you can
switch them off: pressing unlock twice on the key stops a charge, Android Auto and your home Wi-Fi take turns (once you
have entered the Wi-Fi's name), and a stuck Wi-Fi connection is repaired. The car's ADB is left as it is until you choose
otherwise on the page ADB access.

| Page | What it is for |
|---|---|
| **Charging** | Stops AC charging at the level you set, with a full charge every so many days. Stop and start by hand, by the key, or when a door opens. A daily record of the battery's capacity. |
| **Android Auto** | Lets Android Auto and your home Wi-Fi take turns with the one Wi-Fi radio. *Connect my phone* (on from the start): while you drive, the car calls your phone by Bluetooth until it is connected, and only yours: the phone set for the active driver in Custom Profiles, or without driver profiles the one connected last. If the car connected another phone first, yours takes over once, but not during a call. Android Auto is started again if it stops. *Use Android Auto* switches all of this off; Carkit does not start Android Auto on an iPhone. *Stop Android Auto* keeps it off until you start it again or the car has been off. *No restrictions while driving* (for the passenger, with a warning of its own): Android Auto is told that the car is parked. *Bluetooth off when you have left the car* (on from the start): a car charging at home doesn't take your phone's sound. |
| **Loudspeaker** | The car's outside speaker for your voice, for the car's music, or both. It stops above the speed you set (as it comes: when the car moves). The pedestrian warning sound is off meanwhile: whether and where you may do that depends on your country. |
| **Lights** | Ambient light from sunset to sunrise, or with the headlamps. The screen's night look by sunrise and sunset. |
| **Comfort** | Rapid cooling when you drive off. While Rapid Cooling runs: fresh air as long as the cabin is hotter than outside, then recirculation. Seat massage, but not at every trip. |
| **Trip meter** | The car's *Current Trip* starts at 0 each time you drive off after the car has been off, or at a tap. The Tripmeter is never touched. |
| **Car appearance** | Another colour or pattern for the 3D car of the 360° view. Or a sleigh. |
| **Home Wi-Fi** | Keeps Wi-Fi on while the car charges at home, repairs a stuck connection, can keep the car awake. |
| **Home Assistant** | Sends the car's state to your own MQTT broker, on your home Wi-Fi. Home Assistant can also set the climate and start Rapid Cooling; locking, unlocking and closing the windows are off until you switch them on, and work only in P. *Also away from home* (off until you switch it on) sends the same values over the internet to a webhook of your Home Assistant: [how to set it up](#home-assistant-away-from-home). |
| **ADB access** | ADB has no password on this car. If you want, Carkit keeps it closed and opens it only when a computer that you paired asks (*When Carstick asks*), with the script `tools\adb-open.ps1`. [Carstick](https://github.com/carkit-apps/Carstick), an app store for the car on a Windows computer, does the same by itself; you don't need it. |

**With Custom Profiles** (an app by somebody else): Carkit follows the driver chosen there, and waits wherever Custom
Profiles already does the same thing. The two never work on one thing at the same time.

**What leaves the car:** nothing, except what you set up yourself (Home Assistant), and a few map pictures from
OpenStreetMap when you look at your home location on the map. No account, no statistics, no update check.

## Will it work in my car?

Only in an EX5, if at all. Carkit uses the vehicle service that the EX5's head unit runs on `localhost:40004`, and
property numbers that are not documented. They may differ between versions of the car's software and between regions, even
where the version has the same name, so **some or all of it may not work, or do something else, in yours**.
*No restrictions while driving* checks the car's Android Auto app byte for byte and does nothing when it is another
version. Some functions need root through the car's own ADB, which your car may not give: Car appearance, "No restrictions
while driving", "Connect my phone", the car's own sound outside, and following Custom Profiles. Carkit asks the car; if it
says no, these are greyed out with an ⓘ that says why, and everything else works.

Do not install it in another model.

## Install

ADB has to be open once. How to open it in your car is outside this project.

1. Take the APK from the Releases, or [build it](#build).
2. `adb install -r carkit.apk`
3. Open Carkit and read and accept the text. The Overview then says which permissions are missing. **Give them now** lets
   Carkit take them through the car's own ADB, while that is open.

By hand (the EX5 runs its apps as Android user 10):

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

**Remove it:** switch off *No restrictions while driving* and put the original car look back, then uninstall Carkit as any
app. A restart of the head unit undoes both as well.

## Home Assistant away from home

At home Carkit talks to your MQTT broker. With *Also away from home* on, it sends the same values to a webhook of your Home
Assistant whenever the car has internet but is not on your home Wi-Fi: through your phone, a hotspot, a VPN. The automation
below passes them on to the same MQTT topics, so the entities you already have go on working. Connect once at home first: that
is what creates them.

- **Sent:** the values switched on under *What Carkit shares*, as they are at that moment. A change of the gear, the cable or the
  charging goes at once (at most one message in 5 seconds), anything else at most once a minute, and a sign of life every 10
  minutes. Nothing is kept to be sent later.
- **Never sent:** the car's position, its speed, the VIN, trips, the driver's name.
- **One way:** nothing in the answer is looked at, so the car can't be controlled this way.
- **HTTPS only**, with a certificate that Android trusts, such as one of Let's Encrypt. `http://` is refused and a redirect is not
  followed.
- **Your own automations:** the entities are now available away from home too. If one of yours takes the car's values as a sign that
  the car is at home, such as one that switches on a charging plug, add a condition for that.

Your Home Assistant has to be reachable from the internet with such a certificate. Then:

1. Make a long random id, e.g. with `openssl rand -hex 32`. Whoever knows it can send values to this automation: keep it secret,
   like a password, and never use one that you found somewhere.
2. In Home Assistant: Settings, Automations & scenes, Create automation, then *Edit in YAML* in the menu. Paste this, with your own
   id. If you changed the topic prefix in Carkit, change `carkit/ex5` here too, in all five places.

```yaml
alias: Carkit away from home
description: Passes what Carkit sends to this webhook on to the MQTT topics it uses at home.
mode: restart
triggers:
  - trigger: webhook
    webhook_id: "PUT-YOUR-OWN-LONG-RANDOM-ID-HERE"
    allowed_methods:
      - POST
    local_only: false
conditions:
  - condition: template
    value_template: >-
      {% set p = trigger.json if trigger.json is defined else none %}
      {% set s = p['states'] if p is mapping and p['states'] is mapping else none %}
      {{ s is not none and p['v'] == 1 and s | length <= 64
         and s.keys() | reject('match', '^[a-z_]{1,40}$') | list | length == 0
         and s.values() | reject('string') | list | length == 0
         and s.values() | select('string') | map('length') | select('gt', 64) | list | length == 0 }}
actions:
  - repeat:
      for_each: "{{ trigger.json['states'].keys() | list }}"
      sequence:
        - if: "{{ trigger.json['states'][repeat.item] == 'None' }}"
          then:
            - action: mqtt.publish
              data:
                topic: "carkit/ex5/state/{{ repeat.item }}"
                payload: "None"
                qos: 1
                retain: true
          else:
            - action: mqtt.publish
              data:
                topic: "carkit/ex5/state/{{ repeat.item }}"
                payload: "{{ trigger.json['states'][repeat.item] }}"
                qos: 1
                retain: true
  # Not retained: a retained "online" would end the wait below at once, and would stay after a restart of Home Assistant.
  - action: mqtt.publish
    data:
      topic: carkit/ex5/status
      payload: online
      qos: 1
  - delay: 2
  # The car is home and connected by itself, or nothing came for 25 minutes. (A new message starts all of this again.)
  - wait_for_trigger:
      - trigger: mqtt
        topic: carkit/ex5/status
        payload: online
    timeout:
      minutes: 25
  - if: "{{ wait.trigger is none }}"
    then:
      - action: mqtt.publish
        data:
          topic: carkit/ex5/status
          payload: offline
          qos: 1
          retain: true
```

3. In Carkit, on the page Home Assistant, switch on *Also away from home* and enter the address:
   `https://home.example.com/api/webhook/` and then your id. Save.
4. Away from home, or with the car on another Wi-Fi, look in Home Assistant whether the values arrive. Home Assistant gives the same
   answer for a wrong id, so "Last sent" in Carkit alone doesn't prove it.

After 25 minutes without a message the entities become unavailable, as they do when the car leaves the home Wi-Fi without this. After a
restart of Home Assistant they are unavailable until the next message, at most about 10 minutes. The id is part of the
address, so it can be in the log of a proxy in front of Home Assistant. To replace it, change it in the automation and in Carkit.

## Known limits

- No car, region or software version is promised to work.
- The stop at the charge limit works on AC. At a fast charger the car decides.
- Playing the car's music outside is new. It needs root through the car's own ADB, and a head unit whose sound processor
  gives back what it plays in the same place. Navigation voices are heard inside only, and during a phone call it is
  silent outside.
- The head unit switches itself off some minutes after the car. Carkit then does nothing until it wakes.
- The APK is signed with the public test key that this head unit expects of its apps. Anyone can sign with that key, so
  take the APK from a place you trust, or build it yourself.

## Build

Windows, PowerShell, a JDK 17 or later, and the Android SDK (platform 34). Copy `local.example.json` to `local.json` and
fill in the folders. The signing key is Android's public test key, `testkey.pk8` and `testkey.x509.pem` from
[AOSP](https://android.googlesource.com/platform/build/+/refs/heads/main/target/product/security/).

```powershell
.\build.ps1            # desk tests, then dist\carkit-<version>.apk
```

The scripts `tests\emulator*.ps1` run the app on a throwaway Android 11 emulator against a pretend car
(`tests\fake_vhal.py`). They are never for a real car. Some need older APKs, or files of the car, that are not here.

## Licence

[GPL-3.0](LICENSE). The libraries inside are under the Apache License 2.0: [licenses/THIRD-PARTY.md](licenses/THIRD-PARTY.md).

Geely, EX5, Flyme, Android Auto, Home Assistant and Custom Profiles are names of their owners, used here only to say what
Carkit works with.

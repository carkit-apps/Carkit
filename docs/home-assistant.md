# Home Assistant away from home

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

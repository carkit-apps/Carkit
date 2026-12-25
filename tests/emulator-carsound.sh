#!/bin/bash
# The car's sound on the outside speaker (0.11.0), on a running Android 11 emulator with a root su (google_apis),
# against fake_vhal.py and fake_cluster.py, which this starts. Git Bash; about 4 minutes. Nothing real is contacted.
#   tests/emulator-carsound.sh <carkit.apk> <emulator console port> <adb server port> [screenshot folder]
# The tone app (tests/tone: a 1000 Hz tone, or nothing when copying is forbidden) is built here with the SDK's own tools.
export ANDROID_ADB_SERVER_PORT=$3 MSYS_NO_PATHCONV=1
HERE="$(cd "$(dirname "$0")" && pwd -W)"; SDK="$LOCALAPPDATA/Android/Sdk"; A="$SDK/platform-tools/adb.exe"; SHOTS=$4
a() { "$A" -s emulator-$2 "$@"; }; eval "a() { \"\$A\" -s emulator-$2 \"\$@\"; }"
PY=$(py -3 -c 'import sys;print(sys.executable)' | tr -d '\r')
P=dev.ex5.carkit; R=$P/.core.DebugReceiver; ok=0; bad=0
# (a condition that is not met gives no word at all: then the details are the second)
check() { if [ $# = 3 ] && [ "$2" = 1 ]; then ok=$((ok+1)); echo "PASS  $1"; else bad=$((bad+1)); echo "FAIL  $1   [${!#}]"; fi; }
raw() { a shell am broadcast -n $R -a $P.debug.STATUS | tr -d '\r' | grep -o 'data="{.*}"' | sed 's,^data=",,;s,"$,,'; }
get() { raw | "$PY" -X utf8 -c "import sys,json;o=json.loads(sys.stdin.read())['speaker'];print('|'.join(str(o.get(k)) for k in '$1'.split()))" | tr -d '\r'; }
set_() { a shell am broadcast -n $R -a $P.debug.SET "$@" >/dev/null; }
until_() { for i in $(seq "$3"); do [[ "$(get "$1")" =~ $2 ]] && { echo 1; return; }; sleep 0.7; done; echo 0; }
tracks() { a shell dumpsys media.audio_flinger | tr -d '\r' | grep -E "^ +[A-Z]? +[0-9]+ +yes " ; }
gain() { u=$(a shell pidof "$1" | tr -d '\r'); tracks | awk -v p="$u" '$0 ~ (" "p" ") { for (i=1;i<=NF;i++) if ($i==p) { print $(i+11); exit } }'; }
last() { curl -s http://127.0.0.1:22223/last -o "$TEMP/carsound.pcm"; "$PY" -c "
import array,os
b=open(os.environ['TEMP']+'/carsound.pcm','rb').read(); a=array.array('h',b[:len(b)//4*4])[::2]
print(max(map(abs,a)) if a else 0, round(sum(1 for i in range(1,len(a)) if a[i-1]<0<=a[i])*48000/max(1,len(a))))" | tr -d '\r'; }
avas() { curl -s http://127.0.0.1:22223/state | "$PY" -c "import sys,json;o=json.load(sys.stdin);print(o['avas'],o['guard'])" | tr -d '\r'; }
page() { a shell am start -n $P/.MainActivity --es section speaker >/dev/null; sleep 2; }
shot() { [ -n "$SHOTS" ] && { a shell screencap -p /data/local/tmp/s.png; a pull /data/local/tmp/s.png "$SHOTS/$1.png" >/dev/null; }; }
tap() { a shell "uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1; cat /data/local/tmp/u.xml" | "$PY" -X utf8 -c "
import sys,re
m=re.search(r'text=\"(?i:'+re.escape(sys.argv[1])+r')\"[^>]*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',sys.stdin.read())
print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else print('')" "$1" | tr -d '\r'; }
press() { p=$(tap "$1"); [ -n "$p" ] && a shell input tap $p; [ -n "$p" ]; }
play() { page; press "$1"; sleep 2; press "Start now"; }      # Android's question, answered with yes
stop() { set_ --ez speakerTalk false; until_ state '^off' 20 >/dev/null; }

W="$TEMP/carsound-tone"; mkdir -p "$W/o"; J="$SDK/platforms/android-34/android.jar"; BT="$SDK/build-tools/35.0.0"
JH=$("$PY" -c "import json;print(json.load(open(r'$HERE/../local.json')).get('java',''))" 2>/dev/null | tr -d '\r'); export JAVA_HOME="${JH:-$JAVA_HOME}"
SG=$("$PY" -c "import json;print(json.load(open(r'$HERE/../local.json')).get('signingDir',''))" 2>/dev/null | tr -d '\r'); SG="${SG:-$HERE/../signing}"
"$JAVA_HOME/bin/javac" -nowarn --release 11 -cp "$J" -d "$W/o" "$HERE/tone/Main.java" 2>/dev/null
"$BT/d8.bat" --min-api 29 --lib "$J" --output "$W" "$W"/o/t/tone/*.class
for f in yes no; do
  sed "s/<application /<application android:allowAudioPlaybackCapture=\"$([ $f = yes ] && echo true || echo false)\" /" "$HERE/tone/AndroidManifest.xml" > "$W/AndroidManifest.xml"
  "$BT/aapt2.exe" link -o "$W/$f.apk" --manifest "$W/AndroidManifest.xml" -I "$J" && (cd "$W" && "$JAVA_HOME/bin/jar" uf $f.apk classes.dex && "$BT/zipalign.exe" -f 4 $f.apk $f-a.apk && "$BT/apksigner.bat" sign --key "$SG/testkey.pk8" --cert "$SG/testkey.x509.pem" $f-a.apk)
done
"$PY" -I -X utf8 "$HERE/fake_vhal.py" --port 40014 --control 40015 >/dev/null 2>&1 & V=$!
"$PY" -I -X utf8 "$HERE/fake_cluster.py" --port 22222 --control 22223 >/dev/null 2>&1 & C=$!
trap 'kill $V $C 2>/dev/null' EXIT
sleep 2; a reverse tcp:40004 tcp:40014 >/dev/null; a reverse tcp:2222 tcp:22222 >/dev/null
a shell "pm uninstall $P; pm uninstall t.tone" >/dev/null 2>&1; a install -r -g "$1" >/dev/null; a install -r "$W/yes-a.apk" >/dev/null
a shell am broadcast --include-stopped-packages -n $R -a $P.debug.SET --ez acceptForTest true >/dev/null
a shell am broadcast --include-stopped-packages -n $R -a $P.debug.SET --es speakerTestHost 127.0.0.1:2222 --es adbMode always >/dev/null
a shell am broadcast -a $P.look.TEST -p $P --es adb 10.0.2.2:$(($2+1)) >/dev/null
curl -s -X POST "http://127.0.0.1:22223/mode?ppm=150" >/dev/null
page; r=$(until_ 'carKnown' True 60); s=$(get 'what stopKmh musicVolume insideVolume inStep asks')
check "as it comes: the microphone, stops when the car moves, in step, Android asks" $([ "$s" = "mic|0|60|100|True|True" ] && echo $r) "$s"
a shell am broadcast -a $P.look.TEST -p $P --es adb 10.0.2.2:$(($2+1)) >/dev/null

# ---- the car's sound, in step
a shell am start -n t.tone/.Main --ef vol 0.5 >/dev/null; sleep 2; full=$(gain t.tone)
set_ --es speakerWhat car; play "Play outside"
r=$(until_ 'state carInStep' 'live.True' 30); sleep 3; read top hz <<< "$(last)"
check "the car's sound: live and in step; the app itself silent inside, Carkit's copy heard" $([ "$(gain t.tone)" = "-inf" ] && [ "$(gain $P)" = "$((full + 6))" ] && echo $r) "$(get 'state lastError insideWhy carLine') app $(gain t.tone) copy $(gain $P)"
check "outside: a clean 1000 Hz at 60 % (squared: 36 %), whatever the app's own volume" $([ "$hz" -ge 999 ] && [ "$hz" -le 1001 ] && [ "$top" -gt 5600 ] && [ "$top" -lt 5900 ] && echo 1) "$top $hz"
check "AVAS paused, the guard runs" $([ "$(avas)" = "inactive True" ] && echo 1) "$(avas)"
shot car-live
a shell input keyevent KEYCODE_HOME; sleep 3
check "the page left: it goes on" $([[ "$(get 'state carInStep')" = "live|True" ]] && echo 1) "$(get 'state lastStop')"
set_ --ei speakerInsideVolume 50 --ez speakerInStep false; sleep 2
check "not in step: the app itself inside, at 25 % (-12 dB) of its own volume" $([ "$(gain t.tone)" = "$((full - 12))" ] && echo 1) "app $(gain t.tone), full $full"
set_ --ez speakerInStep true; r=$(until_ carInStep True 20); sleep 1
a shell am force-stop t.tone; sleep 1; a shell am start -n t.tone/.Main --ef vol 0.5 >/dev/null; sleep 2
check "another player starts: silent inside too, the copy goes on" $([ "$(gain t.tone)" = "-inf" ] && echo $r) "$(gain t.tone) $(get carLine)"
sleep 12; s=$(get carLine); d=$(echo "$s" | grep -o 'in step ([-+0-9.]*' | grep -o '[-+0-9.]*$'); check "inside and outside within 25 ms (an echo is heard from about 30), nothing dropped" $("$PY" -c "print(int(abs(float('$d' or 99))<=25 and 'dropped 0' in '''$s'''))" | tr -d '\r') "$s"
stop; sleep 1
check "stopped: the app has its own volume back, AVAS too, no helper left" $([ "$(gain t.tone)" = "$full" ] && [ "$(avas)" = "active False" ] && [ -z "$(a shell pidof carkit-inside | tr -d '\r')" ] && echo 1) "$(gain t.tone) of $full, $(avas), $(a shell pidof carkit-inside)"

# ---- an app that forbids copying
a install -r "$W/no-a.apk" >/dev/null; a shell am start -n t.tone/.Main --ef vol 0.5 >/dev/null; sleep 2
set_ --ei speakerInsideVolume 100; play "Play outside"; r=$(until_ 'state carForbidden' 'live.True' 30); sleep 1
check "an app that forbids copying: said so, and not silenced inside" $([ "$(gain t.tone)" = "$full" ] && echo $r) "$(gain t.tone) $(get 'state carForbidden carLine')"
page; shot car-forbidden; stop; a install -r "$W/yes-a.apk" >/dev/null; a shell am start -n t.tone/.Main --ef vol 0.5 >/dev/null

# ---- Carkit killed
play "Play outside"; r=$(until_ 'carInStep' True 30); a shell am force-stop $P; sleep 7
check "Carkit killed: the app has its volume back, AVAS too" $([ "$(gain t.tone)" = "$full" ] && [ "$(avas)" = "active False" ] && echo $r) "$(gain t.tone) $(avas)"
page; r=$(until_ 'carKnown' True 60)

# ---- the speed
set_ --ei speakerStopKmh 20; curl -s -X POST "http://127.0.0.1:40015/set?speed=4" >/dev/null; sleep 2      # 14 km/h
play "Play outside"; r=$(until_ state '^live' 30)
check "set to 20 km/h: it starts and plays at 14 km/h" "$r" "$(get 'state refused speedKmh')"
curl -s -X POST "http://127.0.0.1:40015/set?speed=6" >/dev/null; r=$(until_ state '^off' 20)                  # 22 km/h
check "at 22 km/h it stops, AVAS back" $([[ "$(get lastStop)" = "faster than 20 km/h"* ]] && [ "$(avas)" = "active False" ] && echo $r) "$(get 'state lastStop') $(avas)"
page; press "Play outside"; sleep 2; check "at 22 km/h it does not start" $([ "$(get 'state refused')" = "off|Only up to 20 km/h" ] && echo 1) "$(get 'state refused')"
shot car-too-fast
curl -s -X POST "http://127.0.0.1:40015/set?speed=0" >/dev/null; set_ --ei speakerStopKmh 0; sleep 1

# ---- without Android's question
page; a shell am start -n $P/.MainActivity --es section speaker --ez open true >/dev/null; sleep 2; shot car-settings
for i in 1 2 3; do p=$(tap "Start without Android's question"); [ -n "$p" ] && break; a shell input swipe 1500 1300 1500 700 400; sleep 1; done
[ -n "$p" ] && a shell input tap $p; r=$(until_ asks False 20); check "\"Start without Android's question\" switches Android's own setting" "$r" "$(get 'asks askText')"
page; a shell am force-stop t.tone; a shell am start -n t.tone/.Main --ef vol 0.5 >/dev/null; sleep 1; set_ --es speakerWhat both; page
press "Play and talk"; r=$(until_ 'state carInStep carMic' 'live.True.True' 30); sleep 2; read top hz <<< "$(last)"
check "both: starts without the question, the music outside, the microphone on, in step" $([ "$top" -gt 4000 ] && echo $r) "$top $hz $(get 'state lastError carLine')"
shot car-both
a shell input keyevent KEYCODE_HOME; r=$(until_ 'state carMic' 'live.False' 8); check "both, the page left: the microphone off, the music goes on" "$r" "$(get 'state carMic')"
page; r=$(until_ 'state carMic' 'live.True' 8); check "both, the page open again: the microphone on" "$r" "$(get 'state carMic')"
stop
set_ --es speakerWhat mic; page; press "Talk"; r=$(until_ state '^live' 20); sleep 2; check "the microphone alone: as before, the app's volume untouched, no helper" $([ "$(gain t.tone)" = "$full" ] && [ -z "$(a shell pidof carkit-inside | tr -d '\r')" ] && echo $r) "$(get 'state lastError') $(gain t.tone)"
a shell input keyevent KEYCODE_HOME; r=$(until_ state '^off' 12); check "the microphone alone: ends when the page is left" "$r" "$(get 'state lastStop')"
c=$(a shell logcat -d -b crash | grep -c $P); check "no crash" $([ "$c" = 0 ] && echo 1) "$c"
a shell "content read --uri content://$P.logs/carkit.log" > "$TEMP/carsound.log"; a shell am force-stop t.tone
echo "$ok passed, $bad failed; Carkit's log: $TEMP/carsound.log"; [ $bad = 0 ]

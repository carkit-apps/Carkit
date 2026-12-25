#!/bin/bash
# The car's sound on the outside speaker (0.11.0), on a running Android 11 emulator with a root su (google_apis),
# against fake_vhal.py and fake_cluster.py, which this starts. Git Bash; about 4 minutes. Nothing real is contacted.
#   tests/emulator-carsound.sh <carkit.apk> <emulator console port> <adb server port> [screenshot folder]
# The tone app (tests/tone, the app that plays inside) and Cap (pretends to be the head unit's sound device: 1000 Hz at the
# level in level.txt) are built here with the SDK's own tools. The emulator has no such device: this does not test it.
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
shot() { [ -n "$SHOTS" ] && { a exec-out screencap -p > "$SHOTS/$1.png"; }; }
tap() { a shell "uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1; cat /data/local/tmp/u.xml" | "$PY" -X utf8 -c "
import sys,re
m=re.search(r'text=\"(?i:'+re.escape(sys.argv[1])+r')\"[^>]*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',sys.stdin.read())
print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else print('')" "$1" | tr -d '\r'; }
press() { p=$(tap "$1"); [ -n "$p" ] && a shell input tap $p; [ -n "$p" ]; }
play() { page; press "$1"; }
level() { a shell "echo $1 > /data/local/tmp/level.txt"; }
stop() { set_ --ez speakerTalk false; until_ state '^off' 20 >/dev/null; }

W="$TEMP/carsound-tone"; mkdir -p "$W/o"; J="$SDK/platforms/android-34/android.jar"; BT="$SDK/build-tools/35.0.0"
JH=$("$PY" -c "import json;print(json.load(open(r'$HERE/../local.json')).get('java',''))" 2>/dev/null | tr -d '\r'); export JAVA_HOME="${JH:-$JAVA_HOME}"
SG=$("$PY" -c "import json;print(json.load(open(r'$HERE/../local.json')).get('signingDir',''))" 2>/dev/null | tr -d '\r'); SG="${SG:-$HERE/../signing}"
"$JAVA_HOME/bin/javac" -nowarn --release 11 -cp "$J" -d "$W/o" "$HERE/tone/Main.java" 2>/dev/null
"$BT/d8.bat" --min-api 29 --lib "$J" --output "$W" "$W"/o/t/tone/*.class
sed "s/<application /<application android:allowAudioPlaybackCapture=\"true\" /" "$HERE/tone/AndroidManifest.xml" > "$W/AndroidManifest.xml"
"$BT/aapt2.exe" link -o "$W/yes.apk" --manifest "$W/AndroidManifest.xml" -I "$J" && (cd "$W" && "$JAVA_HOME/bin/jar" uf yes.apk classes.dex && "$BT/zipalign.exe" -f 4 yes.apk yes-a.apk && "$BT/apksigner.bat" sign --key "$SG/testkey.pk8" --cert "$SG/testkey.x509.pem" yes-a.apk)
mkdir -p "$W/c"; "$JAVA_HOME/bin/javac" -nowarn --release 11 -cp "$J" -d "$W/c" "$HERE/tone/Cap.java"; "$BT/d8.bat" --min-api 29 --lib "$J" --output "$W/cap.jar" "$W/c/Cap.class"
a push "$W/cap.jar" /data/local/tmp/cap.jar >/dev/null; a shell "echo 'export CLASSPATH=/data/local/tmp/cap.jar; exec app_process /system/bin Cap' > /data/local/tmp/sound.sh"; level -60
"$PY" -I -X utf8 "$HERE/fake_vhal.py" --port 40014 --control 40015 >/dev/null 2>&1 & V=$!
"$PY" -I -X utf8 "$HERE/fake_cluster.py" --port 22222 --control 22223 >/dev/null 2>&1 & C=$!
trap 'kill $V $C 2>/dev/null' EXIT
sleep 2; a reverse tcp:40004 tcp:40014 >/dev/null; a reverse tcp:2222 tcp:22222 >/dev/null
a shell "pm uninstall $P; pm uninstall t.tone" >/dev/null 2>&1; a install -r -g "$1" >/dev/null; a install -r "$W/yes-a.apk" >/dev/null
a shell am broadcast --include-stopped-packages -n $R -a $P.debug.SET --ez acceptForTest true >/dev/null
a shell am broadcast --include-stopped-packages -n $R -a $P.debug.SET --es speakerTestHost 127.0.0.1:2222 --es speakerTestSound /data/local/tmp/sound.sh --es adbMode always >/dev/null
a shell am broadcast -a $P.look.TEST -p $P --es adb 10.0.2.2:$(($2+1)) >/dev/null
curl -s -X POST "http://127.0.0.1:22223/mode?ppm=150" >/dev/null
page; r=$(until_ 'carKnown' True 60); s=$(get 'what stopKmh musicVolume insideVolume')
check "as it comes: the microphone, stops when the car moves" $([ "$s" = "mic|0|60|100" ] && echo $r) "$s"
a shell am broadcast -a $P.look.TEST -p $P --es adb 10.0.2.2:$(($2+1)) >/dev/null

# ---- the car's sound, 47 dB quieter than it is played (a low volume inside)
a shell am start -n t.tone/.Main --ef vol 0.5 >/dev/null; sleep 2; full=$(gain t.tone)
set_ --es speakerWhat car; play "Play outside"
r=$(until_ 'state carLine' 'live.car sound -[0-9]+ dBFS, out -[0-9]+ dBFS, [0-9]+ ms' 30); sleep 3; read top hz <<< "$(last)"
check "the car's sound: live without any question; the app inside untouched" $([ "$(gain t.tone)" = "$full" ] && [ -n "$(a shell pidof carkit-inside | tr -d '\r')" ] && echo $r) "$(get 'state lastError insideWhy carLine') app $(gain t.tone) of $full"
check "outside: a clean 1000 Hz at one loudness (-13 dBFS), at 60 % (squared: 36 %)" $([ "$hz" -ge 999 ] && [ "$hz" -le 1001 ] && [ "$top" -gt 3500 ] && [ "$top" -lt 3950 ] && echo 1) "$top $hz $(get carLine)"
check "AVAS paused, the guard runs" $([ "$(avas)" = "inactive True" ] && echo 1) "$(avas)"
shot car-live
level -20; sleep 3; read top hz <<< "$(last)"; check "the volume inside up by 40 dB: outside the same" $([ "$top" -gt 3500 ] && [ "$top" -lt 3950 ] && echo 1) "$top"
level -90; sleep 19; read top hz <<< "$(last)"; check "down to -90 dB: outside the same again" $([ "$hz" -ge 999 ] && [ "$hz" -le 1001 ] && [ "$top" -gt 3500 ] && [ "$top" -lt 3950 ] && echo 1) "$top $hz"
a shell settings put system android.car.VOLUME_GROUP/0 8; level -30; sleep 3; a shell "settings put system android.car.VOLUME_GROUP/0 3; echo -80 > /data/local/tmp/level.txt"; sleep 3; read top hz <<< "$(last)"
check "the car's volume setting turned down by 50 dB: outside the same within 2 s" $([ "$top" -gt 3400 ] && [ "$top" -lt 4000 ] && echo 1) "$top $hz"
a shell input keyevent KEYCODE_HOME; sleep 3
check "the page left: it goes on" $([ "$(get state)" = "live" ] && echo 1) "$(get 'state lastStop')"
set_ --ei speakerInsideVolume 50; sleep 2
check "inside at 50 %: the app at 25 % (-12 dB) of its own volume" $([ "$(gain t.tone)" = "$((full - 12))" ] && echo 1) "app $(gain t.tone), full $full"
a shell am force-stop t.tone; sleep 1; a shell am start -n t.tone/.Main --ef vol 0.5 >/dev/null; sleep 2
check "another player starts: turned down as well" $([ "$(gain t.tone)" = "$((full - 12))" ] && echo 1) "$(gain t.tone)"
set_ --ei speakerInsideVolume 0; sleep 2; check "inside at 0: almost silent (-40 dB), not quite" $([ "$(gain t.tone)" = "$((full - 40))" ] && echo 1) "$(gain t.tone)"
sleep 6; s=$(get carLine); check "nothing dropped" $([[ "$s" == *"dropped 0"* ]] && echo 1) "$s"
level -200; r=$(until_ 'carForbidden' True 12); page; shot car-zero; check "the app plays but nothing arrives (the car's volume at zero): said so" "$r" "$(get 'carForbidden carLine')"
level -60; r=$(until_ 'carForbidden' False 10); check "and gone when it comes back" "$r" "$(get carForbidden)"
stop; sleep 1
check "stopped: the app has its own volume back, AVAS too, no helper left, nothing reads the sound" $([ "$(gain t.tone)" = "$full" ] && [ "$(avas)" = "active False" ] && [ -z "$(a shell 'pidof carkit-inside; ps -A -o ARGS | grep "[ ]Cap$"' | tr -d '\r')" ] && echo 1) "$(gain t.tone) of $full, $(avas), $(a shell 'pidof carkit-inside; ps -A -o ARGS | grep "[ ]Cap$"')"

# ---- a head unit without that device
set_ --es speakerTestSound "''"; play "Play outside"; r=$(until_ state '^off' 40); s=$(get lastError)
check "no such device: it stops and says so, AVAS back" $([[ "$s" == *"does not give its sound here"* ]] && [ "$(avas)" = "active False" ] && echo $r) "$s"
page; shot car-none; set_ --es speakerTestSound /data/local/tmp/sound.sh; set_ --ei speakerInsideVolume 50

# ---- Carkit killed
play "Play outside"; r=$(until_ 'carLinked state' 'True.live' 30); sleep 2; a shell am force-stop $P; sleep 7
check "Carkit killed: the app has its volume back, AVAS too, no helper left" $([ "$(gain t.tone)" = "$full" ] && [ "$(avas)" = "active False" ] && [ -z "$(a shell pidof carkit-inside | tr -d '\r')" ] && echo $r) "$(gain t.tone) $(avas)"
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

# ---- both
page; a shell am start -n $P/.MainActivity --es section speaker --ez open true >/dev/null; sleep 2; shot car-settings
set_ --es speakerWhat both; page
press "Play and talk"; r=$(until_ 'state carLinked carMic' 'live.True.True' 30); sleep 3; read top hz <<< "$(last)"
check "both: the music outside, the microphone on" $([ "$top" -gt 3400 ] && echo $r) "$top $hz $(get 'state lastError carLine')"
shot car-both
a shell input keyevent KEYCODE_HOME; r=$(until_ 'state carMic' 'live.False' 8); check "both, the page left: the microphone off, the music goes on" "$r" "$(get 'state carMic')"
page; r=$(until_ 'state carMic' 'live.True' 8); check "both, the page open again: the microphone on" "$r" "$(get 'state carMic')"
stop
set_ --es speakerWhat mic; page; press "Talk"; r=$(until_ state '^live' 20); sleep 2; check "the microphone alone: as before, the app's volume untouched, no helper" $([ "$(gain t.tone)" = "$full" ] && [ -z "$(a shell pidof carkit-inside | tr -d '\r')" ] && echo $r) "$(get 'state lastError') $(gain t.tone)"
a shell input keyevent KEYCODE_HOME; r=$(until_ state '^off' 12); check "the microphone alone: ends when the page is left" "$r" "$(get 'state lastStop')"
c=$(a shell logcat -d -b crash | grep -c $P); check "no crash" $([ "$c" = 0 ] && echo 1) "$c"
a shell "content read --uri content://$P.logs/carkit.log" > "$TEMP/carsound.log"; a shell am force-stop t.tone
echo "$ok passed, $bad failed; Carkit's log: $TEMP/carsound.log"; [ $bad = 0 ]

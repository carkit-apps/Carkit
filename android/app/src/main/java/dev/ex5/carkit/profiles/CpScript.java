package dev.ex5.carkit.profiles;

/**
 * 0.10.0: the small script that keeps Carkit told about Custom Profiles. An app can't read another app's settings, so
 * it runs as root: started once per start of the head unit through its own adbd (lent for that moment, as for the
 * Android Auto patch), it then waits for changes (inotifyd: no polling, no work in between) and copies only the lines
 * named in CpState (0.11.4: with the phone set for each driver), never the rest (activation, the car's number), into Carkit's own folder.
 *
 * It only reads there. It ends when Carkit's folder is gone, when a newer copy of it starts, or with the head unit.
 * A file "ping" that Carkit writes is answered with a fresh copy: so Carkit sees that it still runs, without ADB.
 */
final class CpScript {
    private CpScript() {}

    /** Change it with every change of the text: a running copy of another version is replaced. */
    static final String VERSION = "3";
    static final String STATE = "state.txt", PING = "ping";

    /** The pattern of the lines copied. */
    static String pattern() {
        StringBuilder b = new StringBuilder(" name=\"(");
        for (String s : CpState.SHARED) b.append(s).append('|');
        b.append("profile_(name|enabled)_[0-2]|(p[0-2]_)?(");
        for (int i = 0; i < CpState.PER_PROFILE.length; i++) b.append(i == 0 ? "" : "|").append(CpState.PER_PROFILE[i]);
        return b.append("))\"").toString();
    }

    /** dataDir: Custom Profiles' data folder; out: Carkit's folder for it; uid: Carkit's. */
    static String text(String dataDir, String out, int uid) {
        return "#!/system/bin/sh\n"
                + "# Carkit: tells Carkit how Custom Profiles is set (read only). Version " + VERSION + "\n"
                + "P='" + dataDir + "/shared_prefs'\n"
                + "F=\"$P/GeelyCustomPrefs.xml\"\n"
                + "O='" + out + "'\n"
                + "copy() {\n"
                + "  [ -d \"$O\" ] || exit 0\n"
                + "  # (while a file is being written, the one before is beside it as .bak)\n"
                + "  # only a complete file counts: the one chosen can go at that very moment\n"
                + "  n=0; while :; do\n"
                + "    s=\"$F\"; [ -f \"$F.bak\" ] && s=\"$F.bak\"\n"
                + "    t=$(cat \"$s\" 2>/dev/null)\n"
                + "    case \"$t\" in *'</map>'*|*'<map />'*) break;; esac\n"
                + "    n=$((n+1)); [ $n -lt 10 ] && { sleep 0.1; continue; }\n"
                + "    [ -e \"$F\" ] && return; [ -e \"$F.bak\" ] && return; t=''; break\n"
                + "  done\n"
                + "  { echo \"carkit " + VERSION + " $B $(cat \"$O/" + PING + "\" 2>/dev/null)\"; printf '%s\\n' \"$t\" | grep -E '" + pattern() + "'; echo end; } > \"$O/.new\" || exit 0\n"
                + "  chown " + uid + ":" + uid + " \"$O/.new\"; chmod 600 \"$O/.new\"; mv -f \"$O/.new\" \"$O/" + STATE + "\"\n"
                + "}\n"
                + "B=$(cat /proc/sys/kernel/random/boot_id)\n"
                + "if [ \"$1\" != run ]; then\n"
                + "  old=$(cat \"$O/pid\" 2>/dev/null)\n"
                + "  if [ -n \"$old\" ] && tr '\\0' ' ' < /proc/$old/cmdline 2>/dev/null | grep -q carkit-cp; then kill -9 -$old 2>/dev/null; kill -9 $old 2>/dev/null; fi\n"
                + "  # init ends everything in adbd's group when adbd is switched off again: out of it\n"
                + "  setsid sh \"$0\" run < /dev/null > /dev/null 2>&1 &\n"
                + "  i=0; while [ $i -lt 30 ]; do sleep 0.1; i=$((i+1)); [ \"$(cat \"$O/pid\" 2>/dev/null)\" != \"$old\" ] && [ -f \"$O/pid\" ] && break; done\n"
                + "  sleep 0.2; echo \"carkit-cp: started $(cat \"$O/pid\" 2>/dev/null)\"; exit 0\n"
                + "fi\n"
                + "for c in /acct/cgroup.procs /acct/tasks /sys/fs/cgroup/cgroup.procs; do [ -e $c ] && echo $$ > $c 2>/dev/null; done\n"
                + "echo $$ > \"$O/pid\"; chown " + uid + ":" + uid + " \"$O/pid\"\n"
                + "[ -f \"$O/" + PING + "\" ] || { : > \"$O/" + PING + "\"; chown " + uid + ":" + uid + " \"$O/" + PING + "\"; }\n"
                + "copy\n"
                // (inotifyd drops the mask's first letter: "w" alone watches nothing and is refused, hence twice)
                + "while [ -d \"$P\" ] && [ -d \"$O\" ]; do\n"
                + "  inotifyd - \"$P\":wwymdD \"$O/" + PING + "\":ww 2>/dev/null | while read -r e d f; do\n"
                + "    # one of the two apps is gone: end all of this (its own process group), inotifyd would wait for ever\n"
                + "    [ -d \"$P\" ] && [ -d \"$O\" ] || kill -9 -$$\n"
                + "    case \"$f\" in GeelyCustomPrefs.xml|GeelyCustomPrefs.xml.bak|'') sleep 0.1; copy;; esac\n"
                + "  done\n"
                + "  sleep 2\n"
                + "done\n";
    }
}

package dev.ex5.carkit.look;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The script run as root on the head unit (Carstick's CarLookCar.Script, with the copy and the restart added so that
 * Carkit needs one shell command for each): new files go to /data/local/tmp/avmlook/ and are bind-mounted, in
 * init's mount namespace, over the parking view's own files in /vendor, which is never written. Mounts are checked
 * in init's own table (/proc/1/mounts). Every answer is one line; the last is "look-done".
 *
 *   status              "is-mounted <target>" for each look mount
 *   unmount             takes every look mount away (each as often as it was stacked): "unmounted <t> (n)",
 *                       "still-mounted <t>"
 *   copy <folder>       (after an unmount) the files of the folder into CarDir, then "md5 <sum> <name>" for each
 *   mount               (after an unmount) bind-mounts each file in CarDir over its target: "mounted <t>",
 *                       "mount-failed <t>", "no-target <t>"
 *   clean               (after an unmount) deletes CarDir
 *   restart <service> [binder]
 *                       0.8.4: "stop-at <uptime>", stop, waits until it is stopped (5 s at most), "start-at <uptime>",
 *                       start, then "service running" (within 10 s) or "service <state>", "running-at <uptime>";
 *                       with a binder name, waits for "service check <binder>" (30 s at most, read only):
 *                       "binder found <uptime>" or "binder not-found <uptime>"; "no-service" when there is no such
 *                       service (the emulator). Uptimes are /proc/uptime's seconds.
 *   verify              0.8.4: "md5 <sum> <name>" for each look file in CarDir (nothing is unmounted or changed)
 */
public final class LookScript {
    private LookScript() { }

    public static final String CAR_DIR = "/data/local/tmp/avmlook";
    public static final String IMAGE_DIR = "/vendor/geely_aps/avm_resource/image";
    public static final String MODEL_SUBDIR = "/carmodel3d/junlian/E245_J1_LHD/animation3d/models/Geely/main";
    public static final String SERVICE = "geely_aps";
    /** 0.8.4: the binder service the parking view's service offers once it is up (checked read only after a restart). */
    public static final String BINDER = "AVMBinderService";

    public static String modelDir(String imageDir) { return imageDir + MODEL_SUBDIR; }

    /** Where each original is on the car (carmodel.* in carmodel2d, the rest in the model's folder). */
    public static String originalPath(String imageDir, String name) {
        return name.startsWith("carmodel.") ? imageDir + "/carmodel2d/" + name : modelDir(imageDir) + "/" + name;
    }

    /** Every file a look may replace and the car's file it goes over. */
    public static Map<String, String> targets(String imageDir) {
        Map<String, String> t = new LinkedHashMap<>();
        for (String n : LookFiles.TARGETS) t.put(n, originalPath(imageDir, n));
        return t;
    }

    public static String text(String imageDir) {
        StringBuilder t = new StringBuilder();
        for (Map.Entry<String, String> e : targets(imageDir).entrySet()) {
            if (t.length() > 0) t.append(' ');
            t.append(e.getKey()).append(':').append(e.getValue());
        }
        StringBuilder sb = new StringBuilder();
        sb.append("#!/system/bin/sh\n");
        sb.append("# Written by Carkit (Car appearance). Bind mounts over the files of the parking view; /vendor itself is not written.\n");
        sb.append("D=").append(CAR_DIR).append('\n');
        sb.append("T=\"").append(t).append("\"\n");
        sb.append("mounted() { grep -F -q \" $1 \" /proc/1/mounts; }\n");
        sb.append("up() { cut -d \" \" -f 1 /proc/uptime; }\n");
        sb.append("case \"$1\" in\n");
        sb.append("status) for e in $T; do t=${e#*:}; mounted $t && echo \"is-mounted $t\"; done; echo look-done; exit 0;;\n");
        sb.append("verify) for e in $T; do n=${e%%:*}; [ -f $D/$n ] && md5sum $D/$n | { read s x; echo \"md5 $s $n\"; }; done; echo look-done; exit 0;;\n");
        sb.append("restart) S=$2; B=$3; s=$(getprop init.svc.$S); [ -n \"$S\" ] && [ -n \"$s\" ] || { echo no-service; echo look-done; exit 0; }\n");
        sb.append("  echo \"stop-at $(up)\"; stop $S; n=0; while [ \"$(getprop init.svc.$S)\" != stopped ] && [ $n -lt 50 ]; do sleep 0.1; n=$((n+1)); done\n");
        sb.append("  echo \"start-at $(up)\"; start $S; n=0; while [ $n -lt 100 ]; do s=$(getprop init.svc.$S); [ \"$s\" = running ] && break; sleep 0.1; n=$((n+1)); done\n");
        sb.append("  echo \"service ${s:-none}\"; echo \"running-at $(up)\"\n");
        sb.append("  if [ -n \"$B\" ]; then b=not-found; n=0; while [ $n -lt 60 ]; do service check $B 2>/dev/null | grep -q \": found\" && { b=found; break; }; sleep 0.5; n=$((n+1)); done; echo \"binder $b $(up)\"; fi\n");
        sb.append("  echo look-done; exit 0;;\n");
        sb.append("esac\n");
        sb.append("for e in $T; do t=${e#*:}; n=0; while mounted $t && [ $n -lt 10 ]; do umount $t || break; n=$((n+1)); done; "
                + "[ $n -gt 0 ] && echo \"unmounted $t ($n)\"; mounted $t && echo \"still-mounted $t\"; done\n");
        sb.append("case \"$1\" in\n");
        sb.append("copy) S=$2; [ -d \"$S\" ] || { echo \"no-folder $S\"; echo look-done; exit 0; }\n");
        sb.append("  mkdir -p $D && chmod 755 $D\n");
        sb.append("  for e in $T; do n=${e%%:*}; rm -f $D/$n; [ -f \"$S/$n\" ] || continue; cat \"$S/$n\" > $D/$n && chmod 644 $D/$n; "
                + "md5sum $D/$n | { read s x; echo \"md5 $s $n\"; }; done;;\n");
        sb.append("mount)\n");
        sb.append("  for e in $T; do f=$D/${e%%:*}; t=${e#*:}; [ -f $f ] || continue; [ -f $t ] || { echo \"no-target $t\"; continue; }\n");
        sb.append("    chmod 644 $f; if mount -o bind $f $t && mounted $t; then echo \"mounted $t\"; else echo \"mount-failed $t\"; fi\n");
        sb.append("  done;;\n");
        sb.append("clean) rm -rf $D; echo cleaned;;\n");
        sb.append("esac\n");
        sb.append("echo look-done\n");
        return sb.toString();
    }

    // ------------------------------------------------------------------ reading the answers

    public static boolean done(String out) { return lines(out).contains("look-done"); }

    public static List<String> lines(String out) {
        List<String> l = new ArrayList<>();
        if (out == null) return l;
        for (String s : out.split("\n")) { s = s.trim(); if (!s.isEmpty()) l.add(s); }
        return l;
    }

    /** The targets the answer starts lines for with the word (is-mounted, mounted, still-mounted, ...). */
    public static List<String> with(String out, String word) {
        List<String> l = new ArrayList<>();
        for (String s : lines(out)) if (s.startsWith(word + " ")) l.add(s.substring(word.length() + 1).replaceAll(" \\(\\d+\\)$", ""));
        return l;
    }

    /** The copy's "md5 <sum> <name>" lines, by name. */
    public static Map<String, String> sums(String out) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String s : lines(out)) {
            String[] p = s.split("\\s+");
            if (p.length == 3 && p[0].equals("md5")) m.put(p[2], p[1].toLowerCase(java.util.Locale.ROOT));
        }
        return m;
    }

    /**
     * 0.8.4: the restart's times and the binder's answer: the first word after the key on its line ("stop-at",
     * "start-at", "running-at": /proc/uptime seconds; "binder": "found" or "not-found"); "" when not said.
     */
    public static String word(String out, String key) {
        for (String s : lines(out)) {
            if (s.startsWith(key + " ")) {
                String[] p = s.substring(key.length() + 1).trim().split("\\s+");
                return p.length > 0 ? p[0] : "";
            }
        }
        return "";
    }

    /** 0.8.4: the binder line's time ("binder found 123.45" -> "123.45"); "" when not said. */
    public static String binderAt(String out) {
        for (String s : lines(out)) {
            String[] p = s.split("\\s+");
            if (p.length == 3 && p[0].equals("binder")) return p[2];
        }
        return "";
    }

    /**
     * 0.8.4: the verify's answer matches what was copied there after the last full apply: every saved file with the
     * same MD5, and no other look file. False when nothing was saved, or the answer is not complete.
     */
    public static boolean verified(String out, Map<String, String> saved) {
        if (saved == null || saved.isEmpty() || !done(out)) return false;
        return sums(out).equals(saved);
    }

    /** The restart's state: "running", another init state, "none", or "no-service"; "" when not said. */
    public static String service(String out) {
        for (String s : lines(out)) {
            if (s.equals("no-service")) return "no-service";
            if (s.startsWith("service ")) return s.substring(8).trim();
        }
        return "";
    }
}

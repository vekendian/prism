package org.vekendian.prism.root

/**
 * The shell scripts Prism uses to inspect a rooted device.
 *
 * They live here, away from Android APIs, so they can be executed and checked
 * off-device against any POSIX shell. Each script prints `KEY:value` lines
 * that [parse] turns into a map.
 */
object RootScripts {

    /** Root manager, SELinux state and Android version, in one round trip. */
    fun inspect(): String = """
        echo "UID:${'$'}(id -u)"
        echo "SUPATH:${'$'}(command -v su 2>/dev/null)"
        echo "SE:${'$'}(getenforce 2>/dev/null)"
        echo "REL:${'$'}(getprop ro.build.version.release 2>/dev/null)"
        echo "MAGISK_BIN:${'$'}(command -v magisk 2>/dev/null)"
        echo "MAGISK_VER:${'$'}(magisk -v 2>/dev/null | head -n 1)"
        echo "MAGISK_DIR:${'$'}([ -d /data/adb/magisk ] && echo 1 || echo 0)"
        echo "KSU_BIN:${'$'}(command -v ksud 2>/dev/null)"
        echo "KSU_DIR:${'$'}([ -d /data/adb/ksu ] && echo 1 || echo 0)"
        echo "KSU_VER:${'$'}(cat /data/adb/ksu/version 2>/dev/null | head -n 1)"
        echo "KSU_V:${'$'}(ksud -V 2>/dev/null | head -n 1)"
        echo "AP_BIN:${'$'}(command -v apd 2>/dev/null)"
        echo "AP_DIR:${'$'}([ -d /data/adb/ap ] && echo 1 || echo 0)"
        echo "AP_VER:${'$'}(cat /data/adb/ap/version 2>/dev/null | head -n 1)"
        echo "AP_V:${'$'}(apd -V 2>/dev/null | head -n 1)"
        echo "SS_DIR:${'$'}([ -d /system/app/SuperSU ] || [ -d /system/xbin/daemonsu ] && echo 1 || echo 0)"
    """.trimIndent()

    /**
     * Every place the game's data directory actually is, with its uid and
     * content_cache.
     *
     * Slots come from a glob over /data/user rather than a fixed 0..10 range:
     * dual-app and work-profile installs land on ids like 10, 999 or 11+, and
     * a range miss looks exactly like "installed but no data dir". `dumpsys`
     * supplies the authoritative path, and the `LS`/`LSF` lines let the UI
     * explain what it found when `content_cache` is not where we expect.
     *
     * Emits `INSTALL:<slot>:<uid>:<indexPresent>:<contentPath>`.
     */
    fun gameScan(packageName: String): String = """
        pkg='$packageName'
        echo "USERS:${'$'}(pm list users 2>/dev/null | tr '\n' ' ')"
        echo "PKG:${'$'}(pm list packages ${'$'}pkg 2>/dev/null | tr '\n' ' ')"
        echo "PATHS:${'$'}(pm path ${'$'}pkg 2>/dev/null | tr '\n' ' ')"
        echo "ID:${'$'}(id 2>/dev/null | head -c 120)"
        echo "CTX:${'$'}(cat /proc/self/attr/current 2>/dev/null)"
        dd=${'$'}(dumpsys package ${'$'}pkg 2>/dev/null | grep -m 1 'dataDir=' | tr -d ' ' | cut -d= -f2)
        echo "DATADIR:${'$'}dd"
        pmd=${'$'}(pm dump ${'$'}pkg 2>/dev/null | grep -m 1 -i 'dataDir=' | tr -d ' ' | cut -d= -f2)
        echo "PMDIR:${'$'}pmd"
        ex() {
          if [ -d "${'$'}1" ]; then echo 1; return; fi
          if ls -d "${'$'}1" >/dev/null 2>&1; then echo 1; return; fi
          if ( cd "${'$'}1" 2>/dev/null ); then echo 1; return; fi
          echo 0
        }
        fx() {
          if [ -f "${'$'}1" ]; then echo 1; return; fi
          if cat "${'$'}1" >/dev/null 2>&1; then echo 1; return; fi
          echo 0
        }
        emit() {
          es=${'$'}1
          ed=${'$'}2
          euid=${'$'}(stat -c %u "${'$'}ed" 2>/dev/null)
          cc=""
          if [ "${'$'}(ex "${'$'}ed/files/content_cache")" = 1 ]; then
            cc="${'$'}ed/files/content_cache"
          elif [ "${'$'}(ex "${'$'}ed/content_cache")" = 1 ]; then
            cc="${'$'}ed/content_cache"
          fi
          idx=0
          if [ -n "${'$'}cc" ] && [ "${'$'}(fx "${'$'}cc/packages/.packages")" = 1 ]; then idx=1; fi
          echo "INSTALL:${'$'}es:${'$'}euid:${'$'}idx:${'$'}cc"
          echo "LS:${'$'}es:${'$'}(ls "${'$'}ed" 2>/dev/null | head -c 240 | tr '\n' ',')"
          echo "LSF:${'$'}es:${'$'}(ls "${'$'}ed/files" 2>/dev/null | head -c 240 | tr '\n' ',')"
        }
        cands="/data/user/0/${'$'}pkg /data/data/${'$'}pkg /data/user/10/${'$'}pkg /data/user/999/${'$'}pkg"
        for g in /data/user/*/${'$'}pkg; do cands="${'$'}cands ${'$'}g"; done
        found=0
        seen=""
        for d in ${'$'}cands; do
          case " ${'$'}seen " in *" ${'$'}d "*) continue;; esac
          seen="${'$'}seen ${'$'}d"
          if [ "${'$'}(ex "${'$'}d")" = 1 ]; then
            s=${'$'}(echo "${'$'}d" | cut -d/ -f4)
            case "${'$'}d" in /data/data/*) s=0;; esac
            emit "${'$'}s" "${'$'}d"
            found=1
          fi
        done
        if [ "${'$'}found" = 0 ]; then
          for d in "${'$'}dd" "${'$'}pmd" "${'$'}(find /data/user /data/user_de -maxdepth 2 -name ${'$'}pkg 2>/dev/null | head -n 1)" /data/user_de/0/${'$'}pkg; do
            [ -n "${'$'}d" ] || continue
            if [ "${'$'}(ex "${'$'}d")" = 1 ]; then
              s=${'$'}(echo "${'$'}d" | cut -d/ -f4)
              case "${'$'}d" in /data/data/*) s=0;; esac
              emit "${'$'}s" "${'$'}d"
              found=1
            fi
          done
        fi
        echo "LSDATA:${'$'}(ls /data/data 2>&1 | head -c 200 | tr '\n' ',')"
        echo "LSUSER:${'$'}(ls /data/user 2>&1 | head -c 120 | tr '\n' ',')"
        echo "PROBE0:${'$'}( [ -d /data/data/${'$'}pkg ] && echo yes || echo no )"
        echo "PROBE1:${'$'}( ls -d /data/data/${'$'}pkg 2>&1 | head -n 1 )"
        echo "PROBE2:${'$'}( cd /data/data/${'$'}pkg 2>/dev/null && echo ok || echo fail )"
        if [ "${'$'}found" = 0 ]; then echo "NODIR:1"; fi
    """.trimIndent()

    /** Parses `KEY:value` output into a map, keeping the first colon. */
    fun parse(output: String): Map<String, String> {
        val values = HashMap<String, String>()
        for (line in output.lines()) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            values[line.substring(0, idx)] = line.substring(idx + 1).trim()
        }
        return values
    }
}

#!/usr/bin/env bash
# Emulator screenshot walk for the dev build.
#
# Installs the APK, launches the app, taps each bottom-bar tab by its label
# (bottom-most matching node in the UI dump, so a shelf or search field with
# the same word never wins over the tab), and saves one PNG per tab plus a
# font_scale 1.3 pass over Home, Explore and Video.
#
# On Explore it also taps the Radio card (top-most "Radio" node above the
# bottom bar, so the still-present Radio tab never wins over the card),
# asserts the pushed page's Back control appeared, shoots the page, then
# taps Back and asserts Explore returned; normal and font130. The card shot is
# mandatory once the Video tab exists (Phase 1A tab swap: Radio then lives
# only on Explore, so a missing card is a regression); while the Radio tab
# is still present and no card is found the shot is skipped, so this walk
# can land on main before the Radio card itself does and starts proving
# the pushed page as soon as the card branch updates from main.
#
# On Video it taps the first card of the default shelf and shoots the
# watch page, asserting "Up next", "Listen only" and Back appeared,
# then Back returns to the feed; normal and font130. This leg asserts
# watch-page UI only (Bani option A, 2026-12-26): live YouTube resolve
# is bot-blocked from CI runner IPs (LOGIN_REQUIRED), so a live first
# frame here would stay red whether the app is good or broken.
# First-frame/decode proof is the local-fixture PR gate
# (.github/workflows/watch-fixture-proof.yml); live resolve and
# continuous playback are Bani's phone proof.
#
# The tab set is Home, Explore, Video, Library, Search (Phase 1A tab
# swap); Radio has no tab and is reached only from the Explore card, so
# it is never tapped as a tab here (the bottom-most "Radio" node would
# be the card). A missing required tab, or a blank-looking
# PNG, fails the run after every shot has been attempted, so the uploaded
# artifact still shows how far the walk got.
#
# Usage: tools/ui-screenshots.sh <apk> [output-dir]
set -uo pipefail

APK="${1:?usage: ui-screenshots.sh <apk> [output-dir]}"
OUT="${2:-ui-screenshots}"
PKG="com.dev.bitchord"
ACT="com.music.bitchord.MainActivity"

mkdir -p "$OUT"
failures=()

adb wait-for-device
for _ in $(seq 1 60); do
    [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break
    sleep 2
done

adb install -r "$APK" || { echo "install failed: $APK"; exit 1; }

# Seed first-run state before the first launch. A fresh install opens on
# the welcome pages (party name, then YouTube sign-in), whose continuously
# animating mesh also defeats uiautomator dumps, so the tab bar is
# unreachable by tapping through reliably. The dev build is debuggable,
# so run-as can write its prefs: onboarding_complete skips the welcome,
# video_tab_enabled turns the (off-by-default) Video tab on with the
# one-time guide already done, so no guide prompt covers Home and the
# Video shots can run,
# reduce_animation freezes the mesh so dumps can reach idle and shots are
# deterministic. Keys are AppSettings' (bitchord_settings); if they are
# renamed this seeding stops working and the walk fails loudly with the
# welcome page in 00-launch.png, which is the signal to update them here.
seed_prefs() {
    local xml='<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map><boolean name="onboarding_complete" value="true" /><boolean name="reduce_animation" value="true" /><boolean name="video_tab_enabled" value="true" /><string name="video_guide_state">DONE</string></map>'
    printf '%s' "$xml" >"$OUT/.bitchord_settings.xml"
    adb push "$OUT/.bitchord_settings.xml" /data/local/tmp/bitchord_settings.xml >/dev/null 2>&1 || return 1
    adb shell run-as "$PKG" mkdir -p shared_prefs >/dev/null 2>&1 || return 1
    adb shell run-as "$PKG" cp /data/local/tmp/bitchord_settings.xml \
        shared_prefs/bitchord_settings.xml >/dev/null 2>&1 || return 1
    adb shell run-as "$PKG" cat shared_prefs/bitchord_settings.xml 2>/dev/null |
        grep -q 'onboarding_complete" value="true"'
}
if seed_prefs; then
    echo "seeded first-run prefs (onboarding complete, reduce animation)"
else
    echo "warning: could not seed first-run prefs; will try dismissing sheets"
fi
rm -f "$OUT/.bitchord_settings.xml"

# Hold the picture at 240p for the walk. Auto opens at 1080p, and this
# emulator renders with swiftshader: software-decoding and compositing
# a 1080p TextureView killed the emulator itself on the watch page
# (PR #9, twice: screencap hung, emulator-5554 gone, 0-byte PNG) while
# every non-video shot was fine. 240p is still the real picture path —
# same surface, same decode — at a size the software renderer survives.
# Key is MusicVideoEngine's (music_video prefs, "quality").
seed_video_quality() {
    local xml='<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map><int name="quality" value="240" /></map>'
    printf '%s' "$xml" >"$OUT/.music_video.xml"
    adb push "$OUT/.music_video.xml" /data/local/tmp/music_video.xml >/dev/null 2>&1 || return 1
    adb shell run-as "$PKG" mkdir -p shared_prefs >/dev/null 2>&1 || return 1
    adb shell run-as "$PKG" cp /data/local/tmp/music_video.xml \
        shared_prefs/music_video.xml >/dev/null 2>&1 || return 1
    adb shell run-as "$PKG" cat shared_prefs/music_video.xml 2>/dev/null |
        grep -q 'quality" value="240"'
}
if seed_video_quality; then
    echo "seeded held video quality 240p for the walk"
else
    echo "warning: could not seed held video quality; watch shot may kill the emulator"
fi
rm -f "$OUT/.music_video.xml"

# Pre-grant so no permission dialog sits over the first screen.
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb shell pm grant "$PKG" android.permission.READ_MEDIA_AUDIO || true
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
    adb shell settings put global "$scale" 0 || true
done

launch() {
    adb shell am force-stop "$PKG" >/dev/null
    adb shell am start -n "$PKG/$ACT" >/dev/null
    sleep 8
}

dump() {
    # Bounded: uiautomator waits for UI idle, which a playing video
    # surface may never give it (PR #9: the dump after the watch tap
    # never returned). A hung dump must fail this shot, not the job.
    local try
    for try in 1 2 3; do
        if timeout 25 adb shell uiautomator dump /sdcard/window_dump.xml >/dev/null 2>&1 &&
            timeout 15 adb exec-out cat /sdcard/window_dump.xml >"$OUT/.dump.xml" 2>/dev/null &&
            grep -q '<hierarchy' "$OUT/.dump.xml"; then
            return 0
        fi
        sleep 2
    done
    return 1
}

# Prints "x y" for a node whose text or content-desc is $1. Default is the
# bottom-most match (bottom-bar tabs); mode "top" is the top-most match
# whose centre sits above the bottom 15% of the screen, so a card in the
# page body wins over a same-labelled bottom-bar tab.
tap_point_in() {
    python3 - "$1" "$2" "${3:-bottom}" <<'PY'
import re
import sys
import xml.etree.ElementTree as ET

path, label, mode = sys.argv[1], sys.argv[2], sys.argv[3]
try:
    root = ET.parse(path)
except ET.ParseError:
    sys.exit(1)
nodes = []
height = 0
for node in root.iter("node"):
    match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if not match:
        continue
    x1, y1, x2, y2 = map(int, match.groups())
    height = max(height, y2)
    if label in (node.get("text"), node.get("content-desc")):
        nodes.append(((x1 + x2) // 2, y1, (y1 + y2) // 2))
if mode == "top":
    nodes = [n for n in nodes if height and n[2] < height * 0.85]
    best = min(nodes, key=lambda n: n[1], default=None)
else:
    best = max(nodes, key=lambda n: n[1], default=None)
if best is None:
    sys.exit(1)
print(best[0], best[2])
PY
}


tap_point() {
    tap_point_in "$OUT/.dump.xml" "$1" "${2:-bottom}"
}

tap_label() {
    local point
    dump || return 1
    point="$(tap_point "$1" "${2:-bottom}")" || return 1
    # shellcheck disable=SC2086
    adb shell input tap $point
    sleep 4
    return 0
}

# From Explore: tap the Radio card and shoot the pushed Radio page as $1.
# Mandatory once the Video tab exists; skipped (logged, not failed) while
# the Radio tab is still present and no card is on Explore yet.
#
# A tap alone is not proof the page opened: a no-op tap would shoot Explore
# again and pass the PNG-size gate. The pushed page is the only Explore
# state carrying a Back control (the top bar offers onBack only there), so
# assert Back appears after the card tap, then tap it and assert Explore
# (card present, Back gone) is back. Either assertion failing fails the
# run; the shot is still taken so the artifact shows what was on screen.
radio_page_shot() {
    dump || { failures+=("$1: UI dump failed on Explore"); return; }
    if tap_point "Radio" top >/dev/null; then
        if tap_point "Back" top >/dev/null; then
            failures+=("$1: Back control already on Explore before card tap")
        fi
        tap_label "Radio" top || { failures+=("$1: Radio card tap failed"); return; }
        sleep 4
        shot "$1"
        dump || { failures+=("$1: UI dump failed after Radio card tap"); return; }
        if ! tap_point "Back" top >/dev/null; then
            failures+=("$1: Radio card tap did not open pushed Radio page (no Back control)")
            return
        fi
        tap_label "Back" top || { failures+=("$1: Back tap failed on pushed Radio page"); return; }
        dump || { failures+=("$1: UI dump failed after Back tap"); return; }
        if tap_point "Back" top >/dev/null || ! tap_point "Radio" top >/dev/null; then
            failures+=("$1: Back did not return to Explore")
        fi
    elif tap_point "Video" >/dev/null; then
        failures+=("$1: Video tab present but no Radio card on Explore")
    else
        echo "skip: $1 (no Radio card on Explore yet, Radio tab still present)"
    fi
}

# Prints "x y" for the first card under the shelf titled $1: the card
# row sits below the shelf header, so tap a card-width in from the
# gutter and a thumbnail's worth below the title. The watch-page
# assertions after the tap are the proof it landed on a card.
shelf_card_point() {
    python3 - "$OUT/.dump.xml" "$1" <<'PYEOF'
import re
import sys
import xml.etree.ElementTree as ET

path, label = sys.argv[1], sys.argv[2]
try:
    root = ET.parse(path)
except ET.ParseError:
    sys.exit(1)
width = height = 0
title = None
for node in root.iter("node"):
    match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if not match:
        continue
    x1, y1, x2, y2 = map(int, match.groups())
    width, height = max(width, x2), max(height, y2)
    if label in (node.get("text"), node.get("content-desc")):
        title = (x1, y1, x2, y2)
if title is None or not width:
    sys.exit(1)
# Card thumbnail centre: ~15% across, below the header by roughly a
# header-to-thumbnail gap plus half a 16:9 card at this width.
print(int(width * 0.15), int(title[3] + height * 0.055))
PYEOF
}

# Live-resolve outcome in the streamed log, recorded as evidence but
# never the gate (option A above): a rendered first frame, YouTube's
# runner-IP bot block, or neither within the poll window. The UI
# assertions in watch_page_shot are what pass or fail this leg.
live_outcome() {
    if grep -Eq 'video: first frame at cap [0-9]+p on surface [1-9][0-9]*x[1-9][0-9]* at priority 2([^0-9]|$)' "$1" 2>/dev/null; then
        echo "first frame rendered"
    elif grep -Eq 'LOGIN_REQUIRED|Sign in to confirm|SignInConfirmNotBotException' "$1" 2>/dev/null; then
        echo "LOGIN_REQUIRED bot-block (expected on CI runner IP; live proof is phone)"
    else
        echo "no live outcome within poll window (UI gate only)"
    fi
}

# Synthetic check of the classifier itself, run every walk: the bot
# block must classify as itself (not as a frame, not as silence), a
# matching first-frame event must win, and a surface claim alone is
# neither.
live_outcome_selftest() {
    local dir="$OUT/.live-outcome-selftest"
    mkdir -p "$dir"
    printf '%s\n' 'video: surface claimed at priority 2, 1080x608, loaded abc' >"$dir/surface-only.txt"
    printf '%s\n' 'video: first frame at cap 240p on surface 1080x608 at priority 2' >"$dir/first-frame.txt"
    printf '%s\n' "LOGIN_REQUIRED Sign in to confirm that you're not a bot" >"$dir/bot-block.txt"
    [ "$(live_outcome "$dir/surface-only.txt")" = "no live outcome within poll window (UI gate only)" ] ||
        failures+=("live outcome selftest: surface-claim-only log misclassified")
    [ "$(live_outcome "$dir/first-frame.txt")" = "first frame rendered" ] ||
        failures+=("live outcome selftest: first-frame log misclassified")
    case "$(live_outcome "$dir/bot-block.txt")" in
        LOGIN_REQUIRED*) ;;
        *) failures+=("live outcome selftest: bot-block log misclassified") ;;
    esac
    rm -rf "$dir"
}

# Back destination classifier (Lucy, PR #62): absence of "Listen
# only" is not proof Back returned to the feed — Home, Settings or a
# blank/error page also lack it. Only a positive Video-feed marker
# (the default shelf title) passes; watch labels mean still on the
# watch page, other known page labels mean a wrong destination, and
# no known label (or an unreadable dump) is blank/unreadable.
classify_back_destination() {
    local dump_file="$1" label
    if tap_point_in "$dump_file" "Listen only" top >/dev/null ||
        tap_point_in "$dump_file" "Up next" top >/dev/null; then
        echo "still-watch"
    elif tap_point_in "$dump_file" "Manipuri songs" top >/dev/null; then
        echo "feed"
    else
        for label in Home Explore Library Search Settings Radio; do
            if tap_point_in "$dump_file" "$label" >/dev/null; then
                echo "wrong-page"
                return
            fi
        done
        echo "blank-or-unreadable"
    fi
}

# Mock-dump cases for the classifier, run every walk: feed passes,
# still-watch / wrong page / blank must not. A classifier that
# passed a wrong or blank destination would silently reopen Lucy's
# false-pass.
back_destination_selftest() {
    local dir="$OUT/.back-destination-selftest"
    mkdir -p "$dir"
    mock_dump() {
        local file="$1"; shift
        {
            printf '%s\n' '<?xml version="1.0" encoding="UTF-8"?><hierarchy>'
            local y=100 label
            for label in "$@"; do
                printf '<node text="%s" content-desc="" bounds="[40,%s][600,%s]" />\n' "$label" "$y" "$((y + 60))"
                y=$((y + 100))
            done
            printf '%s\n' '<node text="Video" content-desc="" bounds="[400,2200][600,2300]" /></hierarchy>'
        } >"$file"
    }
    mock_dump "$dir/feed.xml" "Manipuri songs" "Hindi songs"
    mock_dump "$dir/still-watch.xml" "Listen only" "Up next"
    mock_dump "$dir/wrong-page.xml" "Home" "Library"
    mock_dump "$dir/blank.xml"
    printf '%s\n' 'not xml' >"$dir/unreadable.xml"
    local case_name expected
    for case_name in feed still-watch wrong-page blank unreadable; do
        case "$case_name" in
            blank|unreadable) expected="blank-or-unreadable" ;;
            *) expected="$case_name" ;;
        esac
        [ "$(classify_back_destination "$dir/$case_name.xml")" = "$expected" ] ||
            failures+=("back destination selftest: $case_name misclassified")
    done
    rm -rf "$dir"
}

# After the watch leg, stop playback and relaunch so the remaining
# legs (Library/Search, font130) start from a clean process instead
# of cascading from a retrying player or a wedged surface (the #61
# cascade: Library 0-byte PNG, Search/font130 lost; PR #62 run
# 51972690142: watch UI + Back-to-feed passed, then the emulator died
# on the Library leg anyway, while the previous run's recovery
# relaunch let every later leg survive). A gone emulator cannot
# recover; that failure is already recorded.
recover_after_watch_failure() {
    if [ "$(timeout 5 adb get-state 2>/dev/null)" != "device" ]; then
        echo "watch recovery: emulator gone, cannot relaunch"
        return
    fi
    timeout 10 adb shell cmd media_session dispatch stop >/dev/null 2>&1 || true
    timeout 10 adb shell input keyevent 86 >/dev/null 2>&1 || true
    launch
    dismiss_first_run
    echo "watch recovery: playback stopped, app relaunched"
}

# From the Video feed: tap the first default-shelf card and shoot the
# watch page as $1, asserting its Up next list and Listen only control
# appeared (a no-op tap would shoot the feed again), then Back and
# assert the feed returned.
#
# Evidence first (PR #9): the emulator died on this page three times,
# including at held 240p, and a logcat dumped after the tap only ever
# said "waiting for device" — the evidence died with the emulator.
# So logcat is STREAMED to $1-logcat.txt from before the tap: whatever
# the engine logs (held quality read, cap asked, stream size opened,
# decoder size, first frame on which surface) is already on the
# runner's disk if the emulator goes. The walk polls that file for
# the first-frame line instead of sleeping blind, then pauses via the
# media session BEFORE any dump or screencap: uiautomator waits for
# UI idle a playing video surface may never give, and sustained
# software decode on swiftshader is what this emulator cannot do.
# A still frame plus the streamed first-frame line is the milestone
# proof; continuous playback is the phone test's to prove.
watch_page_shot() {
    # The default shelf is channel-seeded over the network, so it can
    # land after the tab tap's fixed sleep: poll the dump for the
    # shelf title (bounded) instead of failing on the first frame.
    # Title is the app's current string (video_shelf_new_manipuri);
    # "New" was dropped with the channel-seeded shelves, and this
    # walk kept looking for the old title, failing every run.
    local point="" try
    for try in $(seq 1 10); do
        dump || { failures+=("$1: UI dump failed on Video feed"); recover_after_watch_failure; return; }
        if point="$(shelf_card_point "Manipuri songs")"; then
            break
        fi
        point=""
        sleep 3
    done
    if [ -z "$point" ]; then
        failures+=("$1: default shelf not found on Video feed")
        shot "$1"
        recover_after_watch_failure
        return
    fi
    adb logcat -c >/dev/null 2>&1 || true
    {
        echo "watch: app pid before tap: $(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')"
        echo "watch: seeded prefs: $(adb shell run-as "$PKG" cat shared_prefs/music_video.xml 2>/dev/null | tr -d '\r')"
    } >"$OUT/$1-logcat.txt"
    timeout 180 adb logcat -v time >>"$OUT/$1-logcat.txt" 2>&1 &
    local logcat_pid=$!
    # shellcheck disable=SC2086
    timeout 15 adb shell input tap $point
    # UI gate (option A): poll the dump for the watch page's own
    # controls. Pause first so a playing/retrying surface does not
    # starve uiautomator idle; the page and its controls stand
    # whether or not live resolve is bot-blocked.
    sleep 3
    timeout 10 adb shell cmd media_session dispatch pause >/dev/null 2>&1 || true
    timeout 10 adb shell input keyevent 127 >/dev/null 2>&1 || true
    # Cold entry can take a while to populate Up next (PR #62 first
    # run: UI missing at ~35s, watch page fully present in the shot
    # taken right after; font130 re-entry was present in ~7s), so
    # poll generously and log which labels are missing each try.
    # If Up next + Back stand but Listen only has scrolled under the
    # player, one downward swipe reveals the title block.
    local ui_ok="" waited=0 swiped=""
    for try in $(seq 1 16); do
        if dump; then
            local missing=""
            tap_point "Up next" top >/dev/null || missing="$missing Up-next"
            tap_point "Listen only" top >/dev/null || missing="$missing Listen-only"
            tap_point "Back" top >/dev/null || missing="$missing Back"
            if [ -z "$missing" ]; then
                ui_ok=1
                break
            fi
            echo "watch: UI try $try missing:$missing"
            if [ "$missing" = " Listen-only" ] && [ -z "$swiped" ]; then
                swiped=1
                local size w h
                size="$(timeout 5 adb shell wm size 2>/dev/null | tr -d '\r' | grep -oE '[0-9]+x[0-9]+' | tail -1)"
                w="${size%x*}"; h="${size#*x}"
                if [ -n "$w" ] && [ -n "$h" ]; then
                    timeout 10 adb shell input swipe $((w / 2)) $((h * 55 / 100)) $((w / 2)) $((h * 85 / 100)) 300 >/dev/null 2>&1 || true
                    sleep 2
                fi
            fi
        else
            echo "watch: UI try $try dump failed"
        fi
        if [ "$(timeout 5 adb get-state 2>/dev/null)" != "device" ]; then
            break
        fi
        sleep 2
        waited=$((waited + 2))
    done
    # Short bounded wait so the streamed log usually carries the live
    # outcome (frame or bot block) as evidence; never the gate.
    local outcome
    outcome="$(live_outcome "$OUT/$1-logcat.txt")"
    while [ "$outcome" = "no live outcome within poll window (UI gate only)" ] && [ "$waited" -lt 14 ]; do
        sleep 2
        waited=$((waited + 2))
        outcome="$(live_outcome "$OUT/$1-logcat.txt")"
    done
    echo "watch: UI gate $([ -n "$ui_ok" ] && echo present || echo MISSING); live outcome: $outcome"
    grep -E "video: (held quality|asking|opening stream|decoder size|first frame|surface claimed|no picture)" \
        "$OUT/$1-logcat.txt" || echo "watch: no engine evidence lines in streamed logcat"
    shot "$1" || failures+=("$1: screencap failed or timed out on watch page")
    if [ -z "$ui_ok" ]; then
        failures+=("$1: card tap did not open watch page (no Up next / Listen only / Back; live outcome: $outcome)")
        kill "$logcat_pid" >/dev/null 2>&1 || true
        recover_after_watch_failure
        return
    fi
    {
        echo "watch: app pid after tap: $(timeout 10 adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')"
        timeout 15 adb shell dumpsys media_session 2>/dev/null | grep -A3 -i "state=" | head -20
    } >>"$OUT/$1-logcat.txt" 2>&1
    kill "$logcat_pid" >/dev/null 2>&1 || true
    echo "logcat: $1-logcat.txt ($(stat -c%s "$OUT/$1-logcat.txt" 2>/dev/null || echo 0) bytes, streamed)"
    tap_label "Back" top || { failures+=("$1: Back tap failed on watch page"); recover_after_watch_failure; return; }
    # Stop whatever the tap started so later legs are not decoding
    # or retrying resolve behind their shots.
    timeout 10 adb shell cmd media_session dispatch stop >/dev/null 2>&1 || true
    timeout 10 adb shell input keyevent 86 >/dev/null 2>&1 || true
    # Bounded positive-marker wait: pass only when the classifier
    # sees the Video feed itself, never on mere absence of watch
    # labels (Lucy false-pass). Transition frames classify as
    # still-watch/wrong/blank and simply retry within the bound.
    local destination="blank-or-unreadable" back_try
    for back_try in $(seq 1 10); do
        if dump; then
            destination="$(classify_back_destination "$OUT/.dump.xml")"
            echo "watch: Back destination try $back_try: $destination"
            [ "$destination" = "feed" ] && break
        else
            destination="blank-or-unreadable"
            echo "watch: Back destination try $back_try: dump failed"
        fi
        sleep 2
    done
    if [ "$destination" != "feed" ]; then
        failures+=("$1: Back did not return to Video feed (destination: $destination)")
    fi
    recover_after_watch_failure
}

shot() {
    # Bounded: a screencap that hangs (live video surface, software
    # renderer) must fail this shot, not eat the job's timeout.
    if timeout 30 adb exec-out screencap -p >"$OUT/$1.png"; then
        echo "shot: $1.png"
    else
        echo "shot failed: $1.png"
        return 1
    fi
}

# Clear any first-run sheet standing between launch and the tab bar.
# Seeded prefs should make this a no-op; the welcome-page path below is
# the fallback if seeding ever stops working.
dismiss_first_run() {
    local round label
    for round in 1 2 3 4; do
        dump || return 0
        if tap_point "Home" >/dev/null; then
            return 0
        fi
        if tap_point "Your name" >/dev/null; then
            # Welcome name page: Next stays disabled until a name is in.
            tap_label "Your name" || return 0
            adb shell input text "Friday"
            sleep 2
            tap_label "Next" || return 0
            continue
        fi
        for label in "Skip sign in" "Continue" "Get started" "Skip" "Not now" "Allow" "Done"; do
            if tap_label "$label"; then
                break
            fi
        done
    done
}

live_outcome_selftest
back_destination_selftest

launch
dismiss_first_run
shot "00-launch"

found=()
for tab in Home Explore Video Library Search; do
    if tap_label "$tab"; then
        shot "tab-${tab,,}"
        found+=("$tab")
        # Pushed Radio page proof, straight off the Explore card shot;
        # the next tab tap clears the pushed page again.
        if [ "$tab" = "Explore" ]; then
            radio_page_shot "radio-page"
        fi
        if [ "$tab" = "Video" ]; then
            watch_page_shot "watch-page"
        fi
    else
        echo "tab not found: $tab"
    fi
done

for required in Home Explore Video Library Search; do
    case " ${found[*]} " in
        *" $required "*) ;;
        *) failures+=("required tab missing: $required") ;;
    esac
done

# Large-font pass: the font130 leg of the screenshot gate.
adb shell settings put system font_scale 1.3
launch
dismiss_first_run
if tap_label "Home"; then shot "home-font130"; else failures+=("font130: Home not found"); fi
if tap_label "Explore"; then
    shot "explore-font130"
    radio_page_shot "radio-page-font130"
else
    failures+=("font130: Explore not found")
fi
if tap_label "Video"; then
    shot "video-font130"
    watch_page_shot "watch-page-font130"
else
    failures+=("font130: Video not found")
fi
adb shell settings put system font_scale 1.0

rm -f "$OUT/.dump.xml"
for png in "$OUT"/*.png; do
    size="$(stat -c%s "$png")"
    echo "$png: $size bytes"
    [ "$size" -gt 10240 ] || failures+=("suspiciously small screenshot: $png ($size bytes)")
done

if [ "${#failures[@]}" -gt 0 ]; then
    printf 'FAIL: %s\n' "${failures[@]}"
    exit 1
fi
echo "OK: ${#found[@]} tabs (${found[*]}), screenshots in $OUT"

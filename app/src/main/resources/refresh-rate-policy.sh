#!/system/bin/sh
# Simple refresh-rate lock, same recipe verified on-device by the
# standalone tool: write min/peak/user_refresh_rate, then switch the
# physical display mode via SurfaceFlinger 1035 last.
PATH=/system/bin
export PATH
set -f
user=$1
shift
case "$user" in ''|*[!0-9]*) echo 'invalid user' >&2; exit 1 ;; esac
[ "$(id -u)" = 0 ] || { echo 'not root' >&2; exit 42; }

[ "$(am get-current-user)" = "$user" ] || exit 2
valid() { printf '%s\n' "$1" | grep -Eq '^(null|default|-?[0-9]{1,5}(\.[0-9]{1,8})?)$'; }
get_key() {
    value=$(settings --user "$user" get "$1" "$2") && valid "$value" || return 1
    printf '%s\n' "$value"
}
verify_key() {
    actual=$(get_key "$1" "$2") && [ "$actual" = "$3" ]
}
put_key() {
    if [ "$3" = null ]; then settings --user "$user" delete "$1" "$2" >/dev/null
    else settings --user "$user" put "$1" "$2" "$3" >/dev/null; fi
}

# Print "activeId activeRes activeHz" then one "id res hz" per mode.
modes() {
    dumpsys SurfaceFlinger | awk '
    {
        is_active = ($0 ~ /activeMode=/)
        n = split($0, segs, "[{]")
        for (i = 1; i <= n; i++) {
            seg = segs[i]
            if (seg !~ /^id=[0-9]+,/ || seg !~ /resolution=[0-9]+x[0-9]+/ ||
                seg !~ /(vsyncRate|refreshRate)=[0-9.]+ Hz/) continue
            id = seg; sub(/^id=/,"",id); sub(/,.*/,"",id)
            res = seg; sub(/^.*resolution=/,"",res); sub(/[^0-9x].*/,"",res)
            hz = seg; sub(/^.*(vsyncRate|refreshRate)=/,"",hz); sub(/ Hz.*/,"",hz)
            key = id ":" res ":" hz
            if (is_active && !active_done) { print "A", id, res, hz; active_done = 1 }
            if (!(key in seen)) { seen[key] = 1; print "M", id, res, hz }
        }
    }'
}

# Pair each ID with its physical size and advertised rate, including after reboot.
active() { printf '%s\n' "$table" | awk '$1=="A" {print $2 "@" $3 "@" $4; exit}'; }
listed() {
    printf '%s\n' "$table" | awk -v mode="$1" '$1=="M" && $2 "@" $3 "@" $4==mode {found=1} END {exit !found}'
}
field() {
    valid "$4" && verify_key "$1" "$2" "$3" || return 1
    [ "$3" = "$4" ] && return 0
    put_key "$1" "$2" "$4" && verify_key "$1" "$2" "$4"
}
switch_to() {
    table=$(modes)
    now=$(active)
    # Settings can already have caused the requested mode transition.
    { [ "$now" = "$1" ] || [ "$now" = "$2" ]; } && listed "$2" || return 1
    mode_id=${2%%@*}
    case "$mode_id" in ''|*[!0-9]*) return 1 ;; esac
    service call SurfaceFlinger 1035 i32 "$mode_id" >/dev/null || return 1
    for pause in .15 .3 .6; do
        sleep "$pause"
        table=$(modes)
        [ "$(active)" = "$2" ] && return 0
    done
    return 1
}
read_policy() {
    a=$(get_key system min_refresh_rate) &&
    b=$(get_key system peak_refresh_rate) &&
    c=$(get_key secure min_refresh_rate) &&
    d=$(get_key secure peak_refresh_rate) &&
    e=$(get_key system user_refresh_rate) || return 1
    table=$(modes)
    f=$(active)
    [ -n "$f" ] && listed "$f"
}
op=$1
shift
read_policy || exit 3
case "$op" in
read)
    printf 'policy|%s|%s|%s|%s|%s\n' "$a" "$b" "$c" "$d" "$e"
    printf '%s\n' "$table" | awk '$1=="M" {print "mode|" $2 "|" $3 "|" $4}
        $1=="A" {active="active|" $2 "|" $3 "|" $4} END {print active}'
    ;;
apply|restore)
    [ "$#" = 12 ] && [ "$a|$b|$c|$d|$e|$f" = "$1|$2|$3|$4|$5|$6" ] || exit 5
    shift 6
    for v in "$1" "$2" "$3" "$4" "$5"; do valid "$v" || exit 5; done
    listed "$6" && [ "$(echo "$f" | cut -d@ -f2)" = "$(echo "$6" | cut -d@ -f2)" ] || exit 5
    # Kotlin has synchronously journaled the old and intended vectors before this call.
    # Compensate in reverse order on an apply failure, only for attempted, still-owned keys.
    rollback() {
        [ "$op" = apply ] || exit 6
        [ "$step" -lt 5 ] || field system user_refresh_rate "$5" "$e"
        [ "$step" -lt 4 ] || field secure peak_refresh_rate "$4" "$d"
        [ "$step" -lt 3 ] || field secure min_refresh_rate "$3" "$c"
        [ "$step" -lt 2 ] || field system peak_refresh_rate "$2" "$b"
        field system min_refresh_rate "$1" "$a"
        if [ "$step" = 6 ] && [ "$6" != "$f" ]; then
            table=$(modes)
            [ "$(active)" != "$6" ] || switch_to "$6" "$f"
        fi
        exit 6
    }
    step=1; field system min_refresh_rate "$a" "$1" || rollback "$@"
    step=2; field system peak_refresh_rate "$b" "$2" || rollback "$@"
    step=3; field secure min_refresh_rate "$c" "$3" || rollback "$@"
    step=4; field secure peak_refresh_rate "$d" "$4" || rollback "$@"
    step=5; field system user_refresh_rate "$e" "$5" || rollback "$@"
    step=6
    if [ "$op" = apply ] || [ "$6" != "$f" ]; then switch_to "$f" "$6" || rollback "$@"; fi
    verify_key system min_refresh_rate "$1" && verify_key system peak_refresh_rate "$2" &&
        verify_key secure min_refresh_rate "$3" && verify_key secure peak_refresh_rate "$4" &&
        verify_key system user_refresh_rate "$5" || rollback "$@"
    echo verified
    ;;
*) exit 1 ;;
esac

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
[ "$(id -u)" = 0 ] || { echo 'not root' >&2; exit 1; }

get_key() { settings --user "$user" get "$1" "$2"; }
verify_key() {
    actual=$(get_key "$1" "$2") || exit 1
    [ "$actual" = "$3" ] || exit 1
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

switch_to() {
    # $1 = target hz (integer or decimal); match current resolution.
    table=$(modes)
    active_res=$(printf '%s\n' "$table" | awk '$1=="A" {print $3; exit}')
    mode_id=$(printf '%s\n' "$table" | awk -v res="$active_res" -v hz="$1" \
        '$1=="M" && $3==res && ($4+0-hz<0.5) && (hz-$4<0.5) {print $2; exit}')
    case "$mode_id" in ''|*[!0-9]*) echo "no mode for $1 Hz at $active_res" >&2; return 1 ;; esac
    service call SurfaceFlinger 1035 i32 "$mode_id" >/dev/null || return 1
    echo "$mode_id"
}

operation=$1
shift
case "$operation" in
read)
    printf 'system:min_refresh_rate|%s\n' "$(get_key system min_refresh_rate)"
    printf 'system:peak_refresh_rate|%s\n' "$(get_key system peak_refresh_rate)"
    printf 'secure:min_refresh_rate|%s\n' "$(get_key secure min_refresh_rate)"
    printf 'secure:peak_refresh_rate|%s\n' "$(get_key secure peak_refresh_rate)"
    printf 'system:user_refresh_rate|%s\n' "$(get_key system user_refresh_rate)"
    modes | awk '$1=="A" {print "active|" $2 "|" $3 "|" $4; exit}'
    ;;
apply)
    hz=$1
    case "$hz" in ''|*[!0-9.]*) echo 'invalid hz' >&2; exit 1 ;; esac
    put_key system min_refresh_rate "$hz"
    put_key system peak_refresh_rate "$hz"
    put_key secure min_refresh_rate "$hz"
    put_key secure peak_refresh_rate "$hz"
    put_key system user_refresh_rate "$hz"
    switch_to "$hz" || exit 1
    verify_key system min_refresh_rate "$hz"
    verify_key system peak_refresh_rate "$hz"
    verify_key secure min_refresh_rate "$hz"
    verify_key secure peak_refresh_rate "$hz"
    verify_key system user_refresh_rate "$hz"
    echo applied
    ;;
restore)
    # $1..$5 original values (or null), $6 original mode id or -1
    put_key system min_refresh_rate "$1"
    put_key system peak_refresh_rate "$2"
    put_key secure min_refresh_rate "$3"
    put_key secure peak_refresh_rate "$4"
    put_key system user_refresh_rate "$5"
    case "$6" in ''|-1) ;;
        *[!0-9]*) ;;
        *) service call SurfaceFlinger 1035 i32 "$6" >/dev/null ;;
    esac
    verify_key system min_refresh_rate "$1"
    verify_key system peak_refresh_rate "$2"
    verify_key secure min_refresh_rate "$3"
    verify_key secure peak_refresh_rate "$4"
    verify_key system user_refresh_rate "$5"
    echo restored
    ;;
*) echo 'invalid operation' >&2; exit 1 ;;
esac

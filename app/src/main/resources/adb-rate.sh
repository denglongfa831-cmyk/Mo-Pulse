#!/system/bin/sh
# Shell policy only. No private Binder transactions, secure settings or polling writes.
PATH=/system/bin
export PATH
set -f
uid=$(id -u); { [ "$uid" = 2000 ] || [ "$uid" = 0 ]; } && [ "$(am get-current-user)" = 0 ] || exit 2
valid() { printf '%s\n' "$1" | grep -Eq '^(null|[0-9]{1,4}(\.[0-9]{1,6})?)$'; }
get() { settings --user 0 get system "$1"; }
put() {
    if [ "$2" = null ]; then settings --user 0 delete system "$1" >/dev/null || return 1
    else settings --user 0 put system "$1" "$2" || return 1; fi
    [ "$(get "$1")" = "$2" ]
}
low=$(get min_refresh_rate) && high=$(get peak_refresh_rate) && valid "$low" && valid "$high" || exit 3
# Check the shell grant without test writes. OEMs can still reject individual keys.
[ "$uid" = 0 ] || dumpsys -t 2 package com.android.shell | grep -Eq 'android.permission.WRITE_(SECURE_)?SETTINGS: granted=true' || exit 4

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
switch_physical() {
    table=$(modes)
    active_res=$(printf '%s\n' "$table" | awk '$1=="A" {print $3; exit}')
    mode_id=$(printf '%s\n' "$table" | awk -v res="$active_res" -v hz="$1" \
        '$1=="M" && $3==res && ($4+0-hz<0.5) && (hz-$4<0.5) {print $2; exit}')
    case "$mode_id" in ''|*[!0-9]*) return 1 ;; esac
    service call SurfaceFlinger 1035 i32 "$mode_id" >/dev/null
}
case "$1" in
read)
    printf 'policy|%s|%s\n' "$low" "$high"
    dumpsys -t 3 SurfaceFlinger | awk '
    /activeMode=/ {
        x=$0; sub(/^.*activeMode=[^{]*[{]/,"",x); sub(/[}].*$/,"",x)
        if (x !~ /id=[0-9]+,/ || x !~ /resolution=[0-9]+x[0-9]+/) next
        r=x; sub(/^.*resolution=/,"",r); sub(/[^0-9x].*/,"",r)
        id=x; sub(/^.*id=/,"",id); sub(/[^0-9].*/,"",id)
        if (x ~ /vsyncRate=[0-9.]+ Hz/) sub(/^.*vsyncRate=/,"",x)
        else if (x ~ /refreshRate=[0-9.]+ Hz/) sub(/^.*refreshRate=/,"",x)
        else next
        sub(/ Hz.*/,"",x); print "active|" id "|" r "|" x
    }'
    ;;
write)
    [ "$low" = "$2" ] && [ "$high" = "$3" ] && valid "$4" && valid "$5" || exit 5
    if [ "$high" != "$5" ]; then put peak_refresh_rate "$5" || exit 6; fi
    if [ "$low" != "$4" ] && ! put min_refresh_rate "$4"; then
        if [ "$(get peak_refresh_rate)" = "$5" ]; then put peak_refresh_rate "$high"; fi
        exit 7
    fi
    [ "$(get min_refresh_rate)" = "$4" ] && [ "$(get peak_refresh_rate)" = "$5" ] || exit 8
    if [ "$uid" = 0 ] && [ "$5" != null ]; then
        # Root-uid Shizuku: full verified recipe, physical mode switch last.
        settings --user 0 put secure min_refresh_rate "$4" >/dev/null
        settings --user 0 put secure peak_refresh_rate "$5" >/dev/null
        settings --user 0 put system user_refresh_rate "$5" >/dev/null
        switch_physical "$5" || exit 9
    fi
    echo verified
    ;;
*) exit 1 ;;
esac

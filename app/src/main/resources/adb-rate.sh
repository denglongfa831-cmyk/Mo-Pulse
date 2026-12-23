#!/system/bin/sh
# Shell policy only. No private Binder transactions, secure settings or polling writes.
PATH=/system/bin
export PATH
set -f
[ "$(id -u)" = 2000 ] || exit 42
[ "$(am get-current-user)" = 0 ] || exit 2
valid() { printf '%s\n' "$1" | grep -Eq '^(null|default|-?[0-9]{1,5}(\.[0-9]{1,8})?)$'; }
get() { settings --user 0 get system "$1"; }
put() {
    if [ "$2" = null ]; then settings --user 0 delete system "$1" >/dev/null || return 1
    else settings --user 0 put system "$1" "$2" || return 1; fi
    [ "$(get "$1")" = "$2" ]
}
low=$(get min_refresh_rate) && high=$(get peak_refresh_rate) && valid "$low" && valid "$high" || exit 3
# Check the shell grant without test writes. OEMs can still reject individual keys.
dumpsys -t 2 package com.android.shell | grep -Eq 'android.permission.WRITE_(SECURE_)?SETTINGS: granted=true' || exit 4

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
    rollback() {
        if [ "$attempted_low" = yes ] && [ "$(get min_refresh_rate)" = "$4" ]; then put min_refresh_rate "$low"; fi
        if [ "$high" != "$5" ] && [ "$(get peak_refresh_rate)" = "$5" ]; then put peak_refresh_rate "$high"; fi
        exit 6
    }
    if [ "$high" != "$5" ]; then put peak_refresh_rate "$5" || rollback "$@"; fi
    if [ "$low" != "$4" ]; then
        [ "$(get min_refresh_rate)" = "$low" ] || rollback "$@"
        attempted_low=yes
        put min_refresh_rate "$4" || rollback "$@"
    fi
    [ "$(get min_refresh_rate)" = "$4" ] && [ "$(get peak_refresh_rate)" = "$5" ] || rollback "$@"
    echo verified
    ;;
*) exit 1 ;;
esac

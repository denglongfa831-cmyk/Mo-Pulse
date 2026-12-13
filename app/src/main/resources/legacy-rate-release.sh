#!/system/bin/sh
# DisplayManager preferred mode and user refresh-rate range, scoped to the built-in display.
PATH=/system/bin
export PATH
set -f
run() { timeout -k 1 2 "$@"; }
fail() { printf '%s\n' "$*"; exit 1; }
[ "$(id -u)" = 0 ] && [ "$(run am get-current-user)" = 0 ] || fail '需要设备所有者的 Root 会话'

read_mode() {
    raw=$(run cmd display get-user-preferred-display-mode 0) || return 1
    raw=${raw#User preferred display mode: }
    case "$raw" in
        null) printf 'none' ;;
        *) printf '%s' "$raw" | awk 'NF == 3 && $1 ~ /^-?[0-9]+$/ && $2 ~ /^-?[0-9]+$/ && $3 ~ /^-?[0-9]+(\.[0-9]+)?$/ {print $1 "," $2 "," $3}' ;;
    esac
}
snapshot() {
    mode=$(read_mode) && [ -n "$mode" ] || return 1
    low=$(run settings --user 0 get system min_refresh_rate) || return 1
    high=$(run settings --user 0 get system peak_refresh_rate) || return 1
    printf '%s|%s|%s\n' "$mode" "$low" "$high"
}
setting() {
    if [ "$2" = null ]; then run settings --user 0 delete system "$1" >/dev/null
    else run settings --user 0 put system "$1" "$2"; fi
}
write_mode() {
    if [ "$1" = none ]; then run cmd display clear-user-preferred-display-mode 0
    else
        IFS=, read -r width height hz <<MODE
$1
MODE
        run cmd display set-user-preferred-display-mode "$width" "$height" "$hz" 0
    fi
}
case "$1" in
    read) snapshot || fail '无法完整读取 DisplayManager 首选模式和系统范围' ;;
    restore)
        current=$(snapshot) || fail '无法读取修改前的系统策略'
        [ "$current" = "$2" ] || fail '系统刷新率策略已变化，已保留外部更改'
        IFS='|' read -r old_mode old_low old_high <<CURRENT
$current
CURRENT
        if [ "$old_mode" != "$3" ]; then write_mode "$3" || fail '无法恢复原首选模式'; fi
        if [ "$old_high" != "$5" ]; then setting peak_refresh_rate "$5" || fail '系统拒绝写入刷新率上限'; fi
        if [ "$old_low" != "$4" ]; then setting min_refresh_rate "$4" || fail '系统拒绝写入刷新率下限'; fi
        snapshot || fail '刷新率策略写入后无法回读'
        ;;
    *) fail '无效刷新率操作' ;;
esac

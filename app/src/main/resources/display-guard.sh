#!/system/bin/sh
# MONEX Pulse display transaction. Both the controller and detached worker use this file.
PATH=/system/bin
export PATH
umask 077
set -f

op=$1
token=$2
uid=$(id -u)
case "${MP_ADB:-0}:$uid" in
    1:2000) base=/data/local/tmp/mopulse-display-shell ;;
    1:0) base=/data/system/monex-pulse-display ;;
    0:0) base=/data/system/monex-pulse-display ;;
    *) echo '特权 UID 不可用'; exit 1 ;;
esac
dir="$base/current"

fail() { printf '%s\n' "$*"; exit 1; }
run() { timeout -k 1 3 "$@"; }
mutate() { timeout -k 1 6 "$@"; }
valid_size() { printf '%s\n' "$1" | grep -Eq '^[0-9]{3,5}x[0-9]{3,5}$'; }
valid_dpi() { printf '%s\n' "$1" | grep -Eq '^[0-9]{2,4}$'; }
valid_rate() { printf '%s\n' "$1" | grep -Eq '^(null|[0-9]{1,4}(\.[0-9]{1,6})?)$'; }
size_output() { run wm size -d 0; }
dpi_output() { run wm density -d 0; }
physical_size() { printf '%s\n' "$1" | sed -n 's/^Physical size: *//p'; }
physical_dpi() { printf '%s\n' "$1" | sed -n 's/^Physical density: *//p'; }
size_override() { printf '%s\n' "$1" | sed -n 's/^Override size: *//p'; }
dpi_override() { printf '%s\n' "$1" | sed -n 's/^Override density: *//p'; }
rate() { run settings --user 0 get system "$1"; }
owner_active() { [ "$(run am get-current-user)" = 0 ]; }

secure_dir() {
    [ -d "$1" ] && [ ! -L "$1" ] && [ "$(stat -c '%u:%a' "$1")" = "$uid:700" ]
}
open_base() {
    mkdir "$base" 2>/dev/null || :
    secure_dir "$base" || fail '无法建立私有安全事务目录'
}
publish() {
    printf '%s|%s|%s\n' "$1" "${2:-0}" "$3" > "$dir/.state" &&
        mv -f "$dir/.state" "$dir/state"
}
read_clock() {
    read -r uptime rest < /proc/uptime || return 1
    seconds=${uptime%.*}
    fraction=${uptime#*.}
    case "$seconds:$fraction" in *[!0123456789:]*) return 1 ;; esac
    [ -n "$seconds" ] && [ "${#fraction}" = 2 ]
}
boot_id() {
    # btime is also a boot marker on devices that hide the kernel boot UUID.
    marker=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null || awk '$1=="btime"{print $2}' /proc/stat 2>/dev/null)
    if [ -z "$marker" ] && [ "$uid" = 2000 ]; then
        marker=$(run settings get global boot_count) || return 1
        case "$marker" in ''|*[!0-9]*) return 1 ;; esac
    fi
    printf '%s\n' "$marker"
}
process_identity() {
    sed 's/^.*) //' "/proc/$1/stat" 2>/dev/null | awk '{if ($1 != "Z") print $4, $20}'
}
worker_live() {
    read -r pid start boot < "$dir/worker-id" 2>/dev/null || return 1
    [ -n "$start" ] && [ -n "$boot" ] && [ "$(boot_id)" = "$boot" ] &&
        [ "$(process_identity "$pid")" = "$pid $start" ]
}
write_worker_identity() {
    set -- $(process_identity "$$")
    boot=$(boot_id)
    [ "$1" = "$$" ] && [ -n "$2" ] && [ -n "$boot" ] && [ -r "/proc/$$/cgroup" ] &&
        ! grep -Eq '(^|/)uid_[1-9][0-9]{4,}(/|$)' "/proc/$$/cgroup" &&
        printf '%s %s %s\n' "$$" "$2" "$boot" > "$dir/.worker-id" &&
        mv -f "$dir/.worker-id" "$dir/worker-id"
}
capture() {
    size_text=$(size_output) && dpi_text=$(dpi_output) || return 1
    if [ "$uid" = 2000 ]; then
        # Reject ambiguous snapshots instead of interpreting unknown OEM formats as reset.
        [ "$(printf '%s\n' "$size_text" | grep -c '^Physical size:')" = 1 ] &&
        [ "$(printf '%s\n' "$dpi_text" | grep -c '^Physical density:')" = 1 ] || return 1
        printf '%s\n' "$size_text" | grep -Evq '^(Physical|Override) size: *[0-9]{3,5}x[0-9]{3,5}$' && return 1
        printf '%s\n' "$dpi_text" | grep -Evq '^(Physical|Override) density: *[0-9]{2,4}$' && return 1
        [ "$(printf '%s\n' "$size_text" | wc -l)" -le 2 ] &&
        [ "$(printf '%s\n' "$dpi_text" | wc -l)" -le 2 ] || return 1
    fi
    base_size=$(physical_size "$size_text")
    base_dpi=$(physical_dpi "$dpi_text")
    old_size=$(size_override "$size_text")
    old_dpi=$(dpi_override "$dpi_text")
    valid_size "$base_size" && valid_dpi "$base_dpi" || return 1
    [ -z "$old_size" ] || valid_size "$old_size" || return 1
    [ -z "$old_dpi" ] || valid_dpi "$old_dpi" || return 1
    old_size=${old_size:-reset}
    old_dpi=${old_dpi:-reset}
    old_min=na
    old_peak=na
    if [ "$want_min" != "-" ]; then
        old_min=$(rate min_refresh_rate) && old_peak=$(rate peak_refresh_rate) &&
            valid_rate "$old_min" && valid_rate "$old_peak" || return 1
    fi
    printf '%s\n' "$base_size" "$base_dpi" "$old_size" "$old_dpi" "$old_min" "$old_peak" > "$dir/.before" &&
        mv -f "$dir/.before" "$dir/before"
}
load_before() {
    {
        read -r base_size && read -r base_dpi &&
        read -r old_size && read -r old_dpi &&
        read -r old_min && read -r old_peak
    } < "$dir/before"
}
load_spec() {
    { read -r want_size && read -r want_dpi && read -r want_min && read -r want_peak; } < "$dir/spec"
}
write_size() {
    mutate wm size "$1" -d 0 > "$dir/command" 2>&1 || return 1
    value=$(size_output) || return 1
    case "$1" in
        reset) [ -z "$(size_override "$value")" ] && [ "$(physical_size "$value")" = "$base_size" ] ;;
        *) [ "$(size_override "$value")" = "$1" ] || {
            [ -z "$(size_override "$value")" ] && [ "$(physical_size "$value")" = "$1" ];
        } ;;
    esac
}
write_dpi() {
    owner_active || return 1
    mutate wm density "$1" -d 0 > "$dir/command" 2>&1 || return 1
    value=$(dpi_output) || return 1
    case "$1" in
        reset) [ -z "$(dpi_override "$value")" ] && [ "$(physical_dpi "$value")" = "$base_dpi" ] ;;
        *) [ "$(dpi_override "$value")" = "$1" ] || {
            [ -z "$(dpi_override "$value")" ] && [ "$(physical_dpi "$value")" = "$1" ];
        } ;;
    esac
}
same_rate() {
    [ "$1" = "$2" ] || {
        valid_rate "$1" && valid_rate "$2" && [ "$1" != null ] && [ "$2" != null ] &&
            awk -v a="$1" -v b="$2" 'BEGIN {exit !(a == b)}'
    }
}
write_rate() {
    if [ "$2" = null ]; then
        run settings --user 0 delete system "$1" > "$dir/command" 2>&1 || return 1
    else
        run settings --user 0 put system "$1" "$2" > "$dir/command" 2>&1 || return 1
    fi
    value=$(rate "$1") && same_rate "$value" "$2"
}
write_rates() {
    # Widen the range before setting the requested pair. Every step has readback.
    write_rate min_refresh_rate 0 && write_rate peak_refresh_rate "$2" && write_rate min_refresh_rate "$1"
}
apply_all() {
    if [ "$want_size" != "-" ]; then write_size "$want_size" || { fault='系统拒绝分辨率或回读不一致'; return 1; }; fi
    if [ "$want_dpi" != "-" ]; then write_dpi "$want_dpi" || { fault='系统拒绝 DPI 或回读不一致'; return 1; }; fi

}
rollback_once() {
    issue=''
    if [ "$want_size" != "-" ]; then write_size "$old_size" || issue="$issue 分辨率"; fi
    if [ "$want_dpi" != "-" ]; then write_dpi "$old_dpi" || issue="$issue DPI"; fi
    if [ "$want_min" != "-" ]; then write_rates "$old_min" "$old_peak" || issue="$issue 刷新率策略"; fi
    [ -z "$issue" ]
}
restore() {
    publish restoring 0 "$1"
    retries=0
    until rollback_once; do
        retries=$((retries + 1))
        if [ "$retries" -ge 3 ]; then
            publish failed 0 "未能验证恢复：$issue。事务已保留，可在权限恢复后重试"
            return
        fi
        sleep 1
    done
    publish restored 0 "$1"
}
launch() {
    # ADB must survive loss of adbd's shell and its controlling descriptors.
    if [ "$uid" = 2000 ]; then
        (trap '' HUP; exec setsid /system/bin/sh "$dir/worker.sh" "$1" "$token") </dev/null >> "$dir/log" 2>&1 &
        printf '%s\n' "$!" > "$dir/launch-pid"
        return
    fi
    setsid /system/bin/sh "$dir/worker.sh" "$1" "$token" </dev/null >> "$dir/log" 2>&1 &
    printf '%s\n' "$!" > "$dir/launch-pid"
}
worker() {
    if ! write_worker_identity; then
        if [ "$op" = recover-worker ]; then publish failed 0 '独立恢复进程未能建立'
        else publish aborted 0 '系统未能建立独立进程，已阻止显示修改'; fi
        exit 1
    fi
    if [ "$uid" = 2000 ] && ! worker_live; then
        publish failed 0 '无法独立核对 Shell 看门狗身份'
        exit 1
    fi
    load_spec || { publish aborted 0 '无法读取修改参数'; exit 1; }
    if [ "$op" = recover-worker ]; then
        load_before || { publish failed 0 '无法读取原始事务快照'; exit 1; }
        restore '已恢复上一次未完成的修改'
        exit
    fi
    if ! owner_active || ! capture; then
        publish aborted 0 '无法读取完整快照，或当前不是设备所有者'
        exit 1
    fi
    read_clock || { publish aborted 0 '无法读取系统单调时钟'; exit 1; }
    limit=$((seconds + 20))
    publish ready
    while [ ! -f "$dir/apply" ]; do
        if ! read_clock || [ "$seconds" -ge "$limit" ] || [ -f "$dir/revert" ]; then
            publish aborted 0 '未执行系统修改'
            exit
        fi
        sleep .2
    done
    # A crash as early as this marker requires recovery from the already committed snapshot.
    if ! publish applying || ! mutate sync; then
        publish aborted 0 '事务快照无法同步到存储，未执行系统修改'
        exit
    fi
    if [ -f "$dir/revert" ]; then publish aborted 0 '未执行系统修改'; exit; fi
    if [ "$uid" = 2000 ] && ! worker_live; then
        publish aborted 0 'Shell 看门狗已失效，已阻止写入'
        exit 1
    fi
    if ! apply_all; then restore "$fault，已尝试恢复原参数"; exit; fi
    read_clock || { restore '无法启动安全倒计时'; exit; }
    end_seconds=$((seconds + 15))
    end_fraction=$fraction
    deadline="$end_seconds${end_fraction}0"
    publish pending "$deadline" || { restore '无法展示确认状态'; exit; }
    while :; do
        read_clock || { restore '无法继续验证倒计时'; break; }
        if [ "$seconds" -gt "$end_seconds" ] || { [ "$seconds" = "$end_seconds" ] && [ "$fraction" -ge "$end_fraction" ]; }; then
            restore '15 秒内未确认，已恢复原参数'; break
        fi
        if [ -f "$dir/revert" ]; then restore '已按请求恢复原参数'; break; fi
        if [ -f "$dir/keep" ]; then
            if touch "$dir/committed" && mutate sync; then
                publish committed 0 '已保留修改'
            else
                rm -f "$dir/committed"
                restore '无法保存确认，已恢复原参数'
            fi
            break
        fi
        sleep .2
    done
}

case "$op" in
    inspect)
        command -v setsid >/dev/null && command -v timeout >/dev/null && [ -r /proc/uptime ] ||
            fail '系统缺少独立看门狗所需的工具'
        owner_active || fail '仅在当前设备所有者会话中支持写入'
        open_base
        size_text=$(size_output) && dpi_text=$(dpi_output) &&
            valid_size "$(physical_size "$size_text")" && valid_dpi "$(physical_dpi "$dpi_text")" ||
            fail '无法读取 WindowManager 核心参数'
        printf 'ready\n'
        exit ;;
esac

case "$token" in ''|*[!0123456789abcdef]*) fail '事务标识无效' ;; esac
[ "${#token}" = 32 ] || fail '事务标识长度无效'
open_base

if [ "$op" = prepare ]; then
    command -v setsid >/dev/null || fail '独立会话功能不可用'
    requested_size=$3 requested_dpi=$4 requested_min=$5 requested_peak=$6
    case "$requested_size" in -|reset) ;; *) valid_size "$requested_size" || fail '分辨率参数无效' ;; esac
    case "$requested_dpi" in -|reset) ;; *) valid_dpi "$requested_dpi" || fail 'DPI 参数无效' ;; esac
    [ "$requested_min" = "-" ] && [ "$requested_peak" = "-" ] || fail '刷新率不属于显示安全事务'
    mkdir "$dir" 2>/dev/null || fail '存在未清理的安全事务'
    if ! printf '%s\n' "$token" > "$dir/token" ||
        ! printf '%s\n' "$requested_size" "$requested_dpi" "$requested_min" "$requested_peak" > "$dir/spec" ||
        ! printf '%s\n' "$7" > "$dir/worker.sh" || ! publish starting; then
        rm -rf "$dir"
        fail '无法持久化安全事务'
    fi
    launch worker
    exit
fi

if [ ! -e "$dir" ]; then
    [ "$op" = status ] && { echo 'missing|0|'; exit; }
    fail '事务不存在'
fi
secure_dir "$dir" && [ "$(cat "$dir/token" 2>/dev/null)" = "$token" ] || fail '存在其他安全事务'
case "$op" in worker|recover-worker) worker; exit ;; esac
IFS='|' read -r state deadline message < "$dir/state" || fail '无法读取事务状态'
case "$op" in
    status)
        if [ "$state" = starting ] || [ "$state" = ready ] || [ "$state" = applying ] ||
            [ "$state" = pending ] || [ "$state" = restoring ]; then
            if worker_live; then live=1; else live=0; fi
        else live=0; fi
        printf '%s|%s|%s|%s\n' "$state" "$deadline" "$live" "$message"
        if [ -f "$dir/before" ]; then cat "$dir/before"; fi ;;
    apply)
        [ "$state" = ready ] && worker_live || fail '独立看门狗尚未就绪'
        touch "$dir/apply" ;;
    keep)
        [ "$state" = pending ] && worker_live || fail '确认已过期'
        touch "$dir/keep" ;;
    revert)
        case "$state" in starting|ready|applying|pending) touch "$dir/revert" ;; esac ;;
    recover)
        if worker_live; then fail '独立看门狗仍在运行'; fi
        if [ -f "$dir/committed" ]; then publish committed 0 '已保留修改'; exit; fi
        case "$state" in
            starting|ready) publish aborted 0 '恢复检查完成，未发现已写入的更改' ;;
            applying|pending|restoring|failed)
                rm -f "$dir/worker-id"
                publish restoring || fail '恢复状态无法保存'
                launch recover-worker ;;
        esac ;;
    clear)
        case "$state" in
            committed|restored|aborted) rm -rf "$dir" ;;
            *) fail '必须先完成安全回退' ;;
        esac ;;
    *) fail '未知事务操作' ;;
esac

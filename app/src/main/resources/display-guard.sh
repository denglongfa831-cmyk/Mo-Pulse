#!/system/bin/sh
# MONEX Pulse display transaction. Both the controller and detached worker use this file.
PATH=/system/bin
export PATH
umask 077
set -f

op=$1
token=$2
uid=$(id -u)
[ "$uid" = "${MP_UID:-$uid}" ] || { echo '显示执行身份已改变'; exit 42; }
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
# A malformed override must never be interpreted as an absent override.
read_field() {
    case "$1" in
        size) raw=$(size_output) || return 1; pattern='[0-9]{3,5}x[0-9]{3,5}' ;;
        density) raw=$(dpi_output) || return 1; pattern='[0-9]{2,4}' ;;
    esac
    [ "$(printf '%s\n' "$raw" | grep -c "^Physical $1:")" = 1 ] &&
        [ "$(printf '%s\n' "$raw" | grep -c "^Override $1:")" -le 1 ] || return 1
    printf '%s\n' "$raw" | grep -Evq "^(Physical|Override) $1: *$pattern$" && return 1
    physical=$(printf '%s\n' "$raw" | sed -n "s/^Physical $1: *//p")
    current=$(printf '%s\n' "$raw" | sed -n "s/^Override $1: *//p")
    current=${current:-reset}
}
capture() {
    read_field size || return 1
    base_size=$physical old_size=$current
    read_field density || return 1
    base_dpi=$physical old_dpi=$current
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
# Only touch a field if the original snapshot (apply) or our target (undo)
# is still present. Old workers have no per-field intent markers.
change_field() {
    kind=$1 original=$2 target=$3 base_value=$4
    [ "$target" != "-" ] || return 0
    if [ "$5" = undo ] && [ -f "$dir/owner" ] && [ ! -f "$dir/$kind.intent" ]; then return 0; fi
    owner_active && read_field "$kind" || return 1
    [ "$physical" = "$base_value" ] || return 1
    if [ "$5" = apply ]; then
        [ "$current" = "$original" ] || return 1
        [ "$target" != "$current" ] || return 0
        touch "$dir/$kind.intent" && mutate sync || return 1
        desired=$target
    else
        [ "$current" != "$original" ] || return 0
        if [ "$current" != "$target" ] && ! { [ "$target" = "$physical" ] && [ "$current" = reset ]; }; then
            external=1
            return 0
        fi
        desired=$original
    fi
    mutate wm "$kind" "$desired" -d 0 > "$dir/command" 2>&1 || return 1
    read_field "$kind" && [ "$physical" = "$base_value" ] || return 1
    [ "$current" = "$desired" ] || { [ "$current" = reset ] && [ "$physical" = "$desired" ]; }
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
still_applied() {
    [ "$2" != "-" ] || return 0
    read_field "$1" && [ "$physical" = "$3" ] || return 1
    [ "$current" = "$2" ] || { [ "$current" = reset ] && [ "$physical" = "$2" ]; }
}
apply_all() {
    change_field size "$old_size" "$want_size" "$base_size" apply || { fault='系统拒绝分辨率或回读不一致'; return 1; }
    change_field density "$old_dpi" "$want_dpi" "$base_dpi" apply || { fault='系统拒绝 DPI 或回读不一致'; return 1; }
}
rollback_once() {
    issue=''
    change_field size "$old_size" "$want_size" "$base_size" undo || issue="$issue 分辨率"
    change_field density "$old_dpi" "$want_dpi" "$base_dpi" undo || issue="$issue DPI"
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
    if [ "$external" = 1 ]; then publish restored 0 '已回退本次修改，保留外部更改'
    else publish restored 0 "$1"; fi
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
    load_spec || { publish failed 0 '无法读取修改参数'; exit 1; }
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
            if ! owner_active || ! still_applied size "$want_size" "$base_size" ||
                ! still_applied density "$want_dpi" "$base_dpi"; then
                restore '无法确认目标值，已尝试回退'
            elif touch "$dir/committed" && mutate sync; then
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
        if [ -e "$base" ] || [ -L "$base" ]; then
            secure_dir "$base" || fail '安全事务目录状态异常'
        else
            [ -w "${base%/*}" ] || fail '安全事务目录不可写'
        fi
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
    if ! printf '%s\n' "${MP_OWNER:-$uid}" > "$dir/owner" ||
        ! printf '%s\n' "$token" > "$dir/token" ||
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
if [ -f "$dir/owner" ]; then
    [ "$(cat "$dir/owner")" = "${MP_OWNER:-$uid}" ] || fail '请恢复原授权身份'
fi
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
                # Reuse the legacy snapshot, but run conditional recovery even for
                # transactions prepared by versions that wrote back unconditionally.
                if [ ! -f "$dir/owner" ] && [ -n "$3" ]; then
                    printf '%s\n' "$3" > "$dir/.worker" && mv -f "$dir/.worker" "$dir/worker.sh" ||
                        fail '无法更新旧版恢复进程'
                fi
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

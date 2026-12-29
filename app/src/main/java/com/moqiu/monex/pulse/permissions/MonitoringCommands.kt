package com.moqiu.monex.pulse.permissions

import com.topjohnwu.superuser.Shell

private val packagePattern = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")
internal const val MAX_TRACE_BYTES = 393216

internal enum class MonitorRead(val id: Int) {
    Foreground(1), Layers(2), Present(3), Identity(4), Focus(5), Trace(6), UiFrames(7), Battery(8), Pids(9),
    PresentBatch(10), TimeStatsStart(11), TimeStats(12), TimeStatsStop(13), VisibleWindows(14), TimeStatsStatus(15), Hardware(16);

    fun arguments(value: String): List<String>? {
        val layers = if (this == PresentBatch) value.split('\n') else emptyList()
        if (this in listOf(Layers, Pids, UiFrames)) {
            if (value.length > 180 || !packagePattern.matches(value)) return null
        } else if (this == Present) {
            if (!validLayerArgument(value)) return null
        } else if (this == PresentBatch) {
            if (layers.size !in 1..4 || layers.any { !validLayerArgument(it) }) return null
        } else if (this == TimeStatsStop) {
            if (!value.matches(Regex("[1-9][0-9]{0,18}"))) return null
        } else if (this != Hardware && value.isNotEmpty()) return null

        val command = when (this) {
            Hardware -> hardwareArguments(value) ?: return null
            Identity -> listOf("/system/bin/id", "-u")
            Foreground -> filtered(
                "dumpsys -t 2 activity activities",
                """awk 'tolower($0) ~ /resumedactivity|mfocusedapp|display #[0-9]|permission denial|timed out/ && ++n<=40'""",
            )
            Focus -> filtered(
                "dumpsys -t 2 window displays",
                """awk 'tolower($0) ~ /mcurrentfocus|mfocusedapp|mtopfocuseddisplayid|display: mdisplayid|display #[0-9]|permission denial|timed out/ && ++n<=48'""",
            )
            VisibleWindows -> filtered(
                "dumpsys -t 2 window visible",
                """awk '
                    /Permission Denial|DUMP TIMEOUT|timed out/ { exit 1 }
                    /Window #[0-9]+ Window[{]/ { title=$0; passive=0; next }
                    /mDisplayId=/ && !/mDisplayId=0([ ,]|$)/ { title="" }
                    title!="" && tolower($0) ~ /(mode|windowingmode)=(freeform|pinned|smallwindow|5|2)([^a-z0-9]|$)/ {
                        if (++n<=24) print title, "freeform"; title=""
                    }
                    /NOT_FOCUSABLE|NOT_TOUCHABLE/ { passive=1 }
                    title!="" && !passive && /isOnScreen=true/ && title ~ /NotificationShade|NotificationPanel|ControlCenter|ControlPanelWindow|GameSidebar|GameToolbox|GameAssistantPanel|GameBoosterPanel/ {
                        if (++n<=24) print title, "onscreen=true"; title=""
                    }
                '""",
            )
            Layers -> filtered(
                "dumpsys -t 2 SurfaceFlinger --list",
                """awk -v p="$1" '(index($0,p) || tolower($0) ~ /permission denial|timed out/) && ++n<=80'""",
                value,
            )
            Present -> listOf("/system/bin/dumpsys", "-t", "2", "SurfaceFlinger", "--latency", value)
            PresentBatch -> listOf("/system/bin/sh", "-c", PRESENT_BATCH, "pulse") + layers
            TimeStatsStatus -> filtered(
                "dumpsys -t 2 SurfaceFlinger --timestats -dump",
                """awk '/^[[:space:]]*statsStart[[:space:]]*=[[:space:]]*[0-9]+$/ {print; found=1}
                    /Permission Denial|DUMP TIMEOUT|find service|SecurityException/ {exit 1}
                    END {if (NR && !found) exit 1}'""",
            )
            TimeStatsStart, TimeStats -> filtered(
                "dumpsys -t 2 SurfaceFlinger --timestats -dump" + if (this == TimeStatsStart) " -enable" else "",
                """awk '/^[[:space:]]*(statsStart|displayRefreshRate|renderRate|uid|layerName|packageName|gameMode|totalFrames)[[:space:]]*=|Permission Denial|DUMP TIMEOUT|find service/ {print}'""",
            )
            TimeStatsStop -> listOf("/system/bin/sh", "-c", """
                set -o pipefail
                epoch=$(dumpsys -t 2 SurfaceFlinger --timestats -dump |
                    awk '/^[[:space:]]*statsStart[[:space:]]*=/ {print ${'$'}NF}') || exit 1
                [ "${'$'}epoch" = "$1" ] || exit 1
                dumpsys -t 2 SurfaceFlinger --timestats -disable
            """.trimIndent(), "pulse", value)
            Trace -> listOf("/system/bin/sh", "-c", TRACE_COMMAND)
            UiFrames -> filtered(
                """dumpsys -t 2 gfxinfo "$1" framestats""",
                """awk '/Window:|---PROFILEDATA---|^Flags,/ {print; next} /^-?[0-9]+,/ && ++n<=512 {print}'""",
                value,
            )
            Battery -> listOf("/system/bin/sh", "-c", BATTERY_COMMAND)
            Pids -> listOf("/system/bin/pidof", value)
        }
        return listOf("/system/bin/timeout", "-k", "1", if (this == Trace) "9" else "3") + command
    }

    private fun filtered(command: String, filter: String, vararg values: String) =
        listOf("/system/bin/sh", "-c", "set -o pipefail; $command | $filter", "pulse") + values

    companion object {
        private fun validLayerArgument(value: String) =
            value.length in 1..400 && value.first() != '-' && value.none(Char::isISOControl)

        // A single Root job, with independent dumpsys status per name and no shell interpolation of names.
        private val PRESENT_BATCH = """
            for layer in "$@"; do
              /system/bin/dumpsys -t 1 SurfaceFlinger --latency "${'$'}layer"
              printf '\nPULSE_LAYER_END=%d\n' "$?"
            done
        """.trimIndent()

        // POSIX shell variables below are fixed. No path or command comes from the UI.
        private val BATTERY_COMMAND = """
            count=0
            for dir in /sys/class/power_supply/*; do
              [ -d "${'$'}dir" ] || continue
              kind=''
              if [ -e "${'$'}dir/type" ]; then
                IFS= read -r kind < "${'$'}dir/type" || true
              fi
              name="${'$'}{dir##*/}"
              case "${'$'}kind:${'$'}name" in
                Battery:*|BMS:*|*:bms|*:fg|*:fuel_gauge|*:oplus-gauge|*:oplus_gauge|*:battery) ;;
                *) continue ;;
              esac
              case "${'$'}name" in *[!a-zA-Z0-9_.-]*) continue ;; esac
              count=$((count + 1))
              [ "${'$'}count" -le 16 ] || break
              printf '%s|type|%s\n' "${'$'}name" "${'$'}kind"
              for key in present status current_now current_now_ua current_now_ma voltage_now voltage_now_uv voltage_now_mv temp power_now power_now_uw charge_counter; do
                node="${'$'}dir/${'$'}key"
                [ -e "${'$'}node" ] || continue
                raw=''
                if IFS= read -r raw < "${'$'}node"; then
                  printf '%s|%s|%s\n' "${'$'}name" "${'$'}key" "${'$'}raw"
                else
                  printf '%s|%s|<read-error>\n' "${'$'}name" "${'$'}key"
                fi
              done
            done
            [ "${'$'}count" -gt 0 ] || { echo 'No readable battery or gauge power_supply' >&2; exit 4; }
        """.trimIndent()

        private val TRACE_COMMAND = """
            set -o pipefail
            umask 077
            file=$(mktemp /data/local/tmp/monex-frame-XXXXXX) || exit 73
            trap 'rm -f "${'$'}file"' EXIT
            trap 'exit 143' HUP INT TERM
            printf '%s\n' 'buffers { size_kb: 512 fill_policy: RING_BUFFER }' \
              'data_sources { config { name: "android.surfaceflinger.frametimeline" } }' \
              'duration_ms: 1050' | perfetto --txt -c - -o - | head -c ${MAX_TRACE_BYTES + 1} > "${'$'}file"
            rc=$?
            [ "${'$'}rc" -eq 0 ] || exit "${'$'}rc"
            bytes=$(wc -c < "${'$'}file") || exit 74
            if [ "${'$'}bytes" -le 0 ] || [ "${'$'}bytes" -gt $MAX_TRACE_BYTES ]; then
              echo "FrameTimeline size out of range: ${'$'}bytes" >&2
              exit 75
            fi
            printf 'PULSE_TRACE_BYTES=%s\n' "${'$'}bytes"
            base64 -w 0 "${'$'}file" || exit ${'$'}?
            printf '\n'
        """.trimIndent()
    }
}

internal interface MonitorSession : AutoCloseable {
    val owner: ExecutionIdentity
    fun isAlive(): Boolean
    fun read(operation: MonitorRead, value: String = ""): CommandResult
}

internal class RootMonitorSession(private val process: Process, private val shell: Shell) : MonitorSession {
    override val owner = ExecutionIdentity.Su
    override fun isAlive(): Boolean = process.isAlive

    override fun read(operation: MonitorRead, value: String): CommandResult {
        val args = operation.arguments(value) ?: return CommandResult.failure("无效的只读监测参数")
        return try {
            val result = shell.newJob().add(args.joinToString(" ", transform = DisplayGuardTransport::quote))
                .to(arrayListOf(), arrayListOf()).exec()
            val limit = when (operation) {
                MonitorRead.Trace -> MAX_TRACE_BYTES * 2
                MonitorRead.UiFrames -> 180_000
                MonitorRead.PresentBatch, MonitorRead.TimeStatsStart, MonitorRead.TimeStats -> 85_000
                else -> 40_000
            }
            val body = result.out.joinToString("\n").take(limit + 1)
            val errors = result.err.joinToString("\n").take(600)
            val systemFailure = if (operation == MonitorRead.Trace || operation == MonitorRead.Battery) null else
                body.lineSequence().take(20).firstOrNull { line ->
                    line.startsWith("Permission Denial", true) || line.contains("DUMP TIMEOUT", true) ||
                        line.startsWith("Can't find service", true)
                }
            val failure = when {
                result.code in setOf(124, 137, 143) -> "Root 命令超时或中断"
                !result.isSuccess -> errors.ifBlank { body.take(240).ifBlank { "Root 命令退出码 ${result.code}" } }
                body.length > limit -> "Root 命令输出超出上限"
                systemFailure != null -> systemFailure.take(280)
                else -> null
            }
            CommandResult(result.code, body.take(limit), failure)
        } catch (e: Exception) {
            CommandResult.failure("Root 监测连接出错（${e.javaClass.simpleName}）")
        }
    }

    override fun close() {
        runCatching { shell.close() }
        process.destroyForcibly()
    }
}

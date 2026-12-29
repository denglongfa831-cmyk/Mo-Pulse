package com.moqiu.monex.pulse.permissions

// Only positional arguments from a closed grammar. Privileged paths are fixed.
internal fun hardwareArguments(value: String): List<String>? {
    val parts = value.split(':')
    if (parts.size != 3 || parts[0] !in setOf("0", "2000") ||
        !parts[1].matches(Regex("[cfglto]{0,6}")) ||
        !parts[2].matches(Regex("-|[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")) ||
        value.length > 200) return null
    if (parts[0] != "0" && parts[1].any { it in "lt" }) return null
    return listOf("/system/bin/sh", "-c", SCRIPT, "pulse") + parts
}

private val SCRIPT = """
u=${'$'}(id -u)
[ "${'$'}u" = "${'$'}1" ] || exit 42
echo uid=${'$'}u
one() {
  [ -r "${'$'}2" ] && IFS= read -r v < "${'$'}2" && printf '%s=%s\n' "${'$'}1" "${'$'}v"
}
case "${'$'}2" in *c*) grep '^cpu' /proc/stat ;; esac
case "${'$'}2" in *o*) one online /sys/devices/system/cpu/online ;; esac
case "${'$'}2" in *f*)
  for d in /sys/devices/system/cpu/cpu[0-9]*; do
    one "${'$'}{d##*/}" "${'$'}d/cpufreq/scaling_cur_freq"
  done ;;
esac
k=/sys/class/kgsl/kgsl-3d0
case "${'$'}2" in *g*)
  if [ -d "${'$'}k" ]; then
    one gpu "${'$'}k/gpuclk" || one gpu "${'$'}k/devfreq/cur_freq"
    one max "${'$'}k/max_gpuclk" || one max "${'$'}k/devfreq/max_freq"
    one model "${'$'}k/gpu_model"
  else
    for d in /sys/class/devfreq/*.gpu /sys/class/devfreq/*.mali /sys/class/devfreq/gpu; do
      one gpu "${'$'}d/cur_freq" || continue
      one max "${'$'}d/max_freq"
      break
    done
  fi ;;
esac
if [ "${'$'}u" = 0 ]; then
  case "${'$'}2" in *l*) one busy "${'$'}k/gpu_busy_percentage" ;; esac
  case "${'$'}2" in *t*)
    for z in /sys/class/thermal/thermal_zone[0-9]*; do
      IFS= read -r name < "${'$'}z/type" || continue
      case "${'$'}name" in
        cpu|cpu[0-9]|cpu-thermal|cpu[0-9]-[0-9]-usr|cpu[0-9]-usr|cpu[0-9]-therm) one tc "${'$'}z/temp" ;;
        gpu|gpu-thermal|gpu[0-9]-usr|gpu-usr|gpu-therm) one tg "${'$'}z/temp" ;;
      esac
    done ;;
  esac
fi
if [ "${'$'}3" != "-" ]; then
  dumpsys -t 1 meminfo "${'$'}3" | awk '/^[[:space:]]*TOTAL PSS:[[:space:]]+[0-9]+/ {s+=$3;n++} END {if(n>0)print "pss="s}'
fi
exit 0
"""

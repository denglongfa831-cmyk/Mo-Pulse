package com.moqiu.monex.pulse.permissions

import java.util.Locale

internal enum class GuardOperation {
    Inspect, Prepare, Status, Apply, Keep, Revert, Recover, Clear;
    val argument get() = name.lowercase(Locale.ROOT)
}

internal data class GuardCommand(
    val operation: GuardOperation,
    val token: String = "",
    val targets: List<String> = emptyList(),
    val owner: ExecutionIdentity? = null,
) {
    fun checkedArguments(): List<String>? {
        if (operation == GuardOperation.Inspect) {
            return if (token.isEmpty() && targets.isEmpty()) listOf(operation.argument, token) else null
        }
        if (!token.matches(Regex("[a-f0-9]{32}"))) return null
        if (operation != GuardOperation.Prepare) {
            return if (targets.isEmpty()) listOf(operation.argument, token) else null
        }
        if (targets.size != 4) return null
        val (size, dpi, low, high) = targets
        val dimensions = size.split('x')
        if (size != "-" && size != "reset" &&
            (dimensions.size != 2 || dimensions.any { (it.toIntOrNull() ?: 0) !in 200..16384 } ||
                !size.matches(Regex("[0-9]{3,5}x[0-9]{3,5}")))
        ) return null
        if (dpi != "-" && dpi != "reset" &&
            (!dpi.matches(Regex("[0-9]{2,4}")) || (dpi.toIntOrNull() ?: 0) !in 72..1000)
        ) return null
        if (low != "-" || high != "-" || (size == "-" && dpi == "-")) return null
        return listOf(operation.argument, token) + targets
    }
}

internal object DisplayGuardTransport {
    private val script by lazy {
        DisplayGuardTransport::class.java.getResourceAsStream("/display-guard.sh")
            ?.bufferedReader()?.use { it.readText() }
    }

    fun arguments(command: GuardCommand, adb: Boolean = false): List<String>? {
        val checked = command.checkedArguments() ?: return null
        val owner = command.owner ?: if (adb) ExecutionIdentity.Wireless else ExecutionIdentity.Su
        if (adb == (owner == ExecutionIdentity.Su)) return null
        val body = (if (adb) "MP_ADB=1; export MP_ADB\n" else "") +
            "MP_OWNER=${owner.name}; MP_UID=${owner.uid}\n" + (script ?: return null)
        val request = when (command.operation) {
            GuardOperation.Prepare, GuardOperation.Recover -> checked + body
            else -> checked
        }
        return listOf("/system/bin/timeout", "-k", "1", "8", "/system/bin/sh", "-c", body, "monex-display") + request
    }

    fun quote(argument: String) = "'${argument.replace("'", "'\"'\"'")}'"
}

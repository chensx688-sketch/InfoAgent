package com.infoagent.agent

import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

/**
 * A compatibility probe is not proof that its predecessor was rejected before processing.
 * Settle only a specific option we sent when the provider explicitly rejects that option.
 */
internal object ProviderCompatibilityRejection {
    private val acknowledgedCodes = setOf(
        "unsupported_parameter", "unknown_parameter", "unrecognized_parameter", "unexpected_parameter",
        "parameter_not_supported",
    )

    fun matches(detail: String, sentOptions: Set<String>): Boolean {
        val text = detail.trim()
        val error = if (text.startsWith("{")) {
            runCatching {
                val json = JSONTokener(text)
                val objectValue = json.nextValue() as? JSONObject ?: return false
                if (json.nextClean() != '\u0000') return false
                objectValue.opt("error")
            }.getOrNull() ?: return false
        } else text

        // Never join the error message with details, hints, echoed prompts, or another JSON field.
        val message = when (error) {
            is String -> error
            is JSONObject -> {
                val code = (error.opt("code") as? String)?.lowercase(Locale.ROOT)
                val param = (error.opt("param") as? String)?.lowercase(Locale.ROOT)
                if (code != null && param != null && code in acknowledgedCodes && param in sentOptions) return true
                error.opt("message") as? String ?: return false
            }
            else -> return false
        }
        val reason = message.trim().lowercase(Locale.ROOT).trimEnd('.', '。').trimEnd()
        return sentOptions.any { option ->
            val key = "['\"\u0060]?" + Regex.escape(option) + "['\"\u0060]?"
            val rejection = "(?:unsupported|unknown|unrecognized|unexpected)"
            val predicate = "(?:unsupported|not supported|not allowed|not permitted|unrecognized)"
            val scope = "(?: (?:with|for|by|on) this (?:model|endpoint))?"
            val statement = Regex(
                "(?:$rejection(?: parameter)?(?:\\s*:\\s*|\\s+)$key|" +
                    "(?:parameter )?$key(?: parameter)? (?:is )?$predicate$scope|" +
                    "this (?:model|endpoint) (?:does not|doesn't) support (?:the parameter )?$key|" +
                    "(?:不支持|未知参数)[：:\\s]*$key)"
            )
            statement.matches(reason) ||
                (option == "max_tokens" && Regex(
                    "(?:unsupported parameter:\\s*)?$key is not supported$scope[.。] " +
                        "use ['\"\u0060]?max_completion_tokens['\"\u0060]? instead"
                ).matches(reason))
        }
    }
}

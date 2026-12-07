package com.mango.messenger

/** Allowlisted crash metadata only: never include exception messages or local variables. */
internal object DiagnosticText {
    fun safe(value: String, limit: Int = 100): String = value.replace(Regex("[^\\p{L}\\p{N} ._:$()/-]"), "_").take(limit)
    fun crash(error: Throwable): String = buildString {
        var current: Throwable? = error
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        repeat(3) {
            val item = current ?: return@repeat
            if (!seen.add(item)) return@repeat
            appendLine("Тип: ${safe(item.javaClass.name)}")
            item.stackTrace.take(12).forEach { frame ->
                appendLine("  ${safe(frame.className)}.${safe(frame.methodName, 64)}:${frame.lineNumber.coerceAtLeast(0)}")
            }
            current = item.cause
        }
    }.take(2800)
}

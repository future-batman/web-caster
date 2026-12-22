package com.apyaar.castcore.local

/** A byte range to send, both ends included. */
data class ByteRange(val start: Long, val end: Long) {
    val length: Long get() = end - start + 1
}

/** Reads the HTTP "Range" header. Pure, so it is unit-tested. */
object HttpRange {
    sealed interface Result {
        /** No Range header: send the whole file. */
        data object Whole : Result
        data class Partial(val range: ByteRange) : Result
        /** The range cannot be satisfied: answer 416. */
        data object Invalid : Result
    }

    fun parse(header: String?, size: Long): Result {
        if (header == null) return Result.Whole
        val text = header.trim()
        if (!text.startsWith("bytes=") || size <= 0) return Result.Invalid
        val spec = text.removePrefix("bytes=").trim()
        if (spec.contains(',')) return Result.Invalid // several ranges are not supported
        val dash = spec.indexOf('-')
        if (dash < 0) return Result.Invalid
        val first = spec.substring(0, dash).trim()
        val last = spec.substring(dash + 1).trim()
        val start: Long
        val end: Long
        if (first.isEmpty()) {
            // "-500": the last 500 bytes
            val n = last.toLongOrNull() ?: return Result.Invalid
            if (n <= 0) return Result.Invalid
            start = maxOf(0L, size - n)
            end = size - 1
        } else {
            start = first.toLongOrNull() ?: return Result.Invalid
            end = if (last.isEmpty()) size - 1 else minOf(last.toLongOrNull() ?: return Result.Invalid, size - 1)
        }
        if (start < 0 || start >= size || end < start) return Result.Invalid
        return Result.Partial(ByteRange(start, end))
    }
}

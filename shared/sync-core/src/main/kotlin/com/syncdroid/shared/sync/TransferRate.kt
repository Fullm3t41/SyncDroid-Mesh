package com.syncdroid.shared.sync

import java.util.Locale

fun formatTransferRate(bytesPerSecond: Long): String {
    val safeRate = bytesPerSecond.coerceAtLeast(0L)
    return when {
        safeRate >= GIBIBYTE -> formatRate(safeRate.toDouble() / GIBIBYTE, "GB/s")
        safeRate >= MEBIBYTE -> formatRate(safeRate.toDouble() / MEBIBYTE, "MB/s")
        safeRate >= KIBIBYTE -> formatRate(safeRate.toDouble() / KIBIBYTE, "KB/s")
        else -> "$safeRate B/s"
    }
}

private fun formatRate(value: Double, unit: String): String {
    val pattern = if (value >= 100) "%.0f" else "%.1f"
    return "${String.format(Locale.US, pattern, value)} $unit"
}

private const val KIBIBYTE = 1024L
private const val MEBIBYTE = 1024L * KIBIBYTE
private const val GIBIBYTE = 1024L * MEBIBYTE

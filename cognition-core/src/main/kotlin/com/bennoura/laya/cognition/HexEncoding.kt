package com.bennoura.laya.cognition

/** Locale-independent lowercase hexadecimal encoding, available on Android API 29 and JVM 17. */
internal fun ByteArray.toLowercaseHex(): String {
    val digits = "0123456789abcdef"
    return buildString(size * 2) {
        for (byte in this@toLowercaseHex) {
            val value = byte.toInt() and 0xff
            append(digits[value ushr 4])
            append(digits[value and 0x0f])
        }
    }
}

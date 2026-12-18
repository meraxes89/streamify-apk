package com.maxrave.ktorext.crypto

actual class Hmac actual constructor(algorithm: String, secretKey: String) {
    actual fun getMacTimestampPair(uri: String): Pair<String, String> = Pair("", "")
    actual fun generateHmac(data: String): String = ""
    actual fun validateHmac(data: String, hmac: String): Boolean = true
    actual fun isValidTimestamp(timestamp: String): Boolean = true
}

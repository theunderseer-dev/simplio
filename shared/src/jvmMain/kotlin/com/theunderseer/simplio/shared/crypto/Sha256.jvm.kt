package com.theunderseer.simplio.shared.crypto

import java.security.MessageDigest

actual fun sha256Hex(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).toLowerHex()

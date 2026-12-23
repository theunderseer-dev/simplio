package com.theunderseer.simplio.shared.crypto

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH

@OptIn(ExperimentalForeignApi::class)
actual fun sha256Hex(value: String): String {
    val input = value.encodeToByteArray()
    val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
    digest.usePinned { output ->
        if (input.isEmpty()) {
            CC_SHA256(null, 0u, output.addressOf(0))
        } else {
            input.usePinned { pinned ->
                CC_SHA256(pinned.addressOf(0), input.size.toUInt(), output.addressOf(0))
            }
        }
    }
    return digest.asByteArray().toLowerHex()
}

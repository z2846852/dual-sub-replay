package com.kienhoang.dualsubreplay.translation

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.*
import org.junit.Test

class GoogleSpeechDiagnosticsTest {
    @Test fun distinguishesThrottlingAndRejection() {
        assertTrue(googleSpeechHttpReason(429).contains("请求过于频繁"))
        assertTrue(googleSpeechHttpReason(403).contains("拒绝"))
        assertTrue(googleSpeechHttpReason(503).contains("服务异常"))
    }
    @Test fun categorizesNetworkErrorsWithoutLeakingAddresses() {
        val secret = "private.example"
        assertFalse(googleSpeechNetworkReason(UnknownHostException(secret)).contains(secret))
        assertTrue(googleSpeechNetworkReason(UnknownHostException(secret)).contains("DNS"))
        assertTrue(googleSpeechNetworkReason(SocketTimeoutException(secret)).contains("超时"))
    }
}

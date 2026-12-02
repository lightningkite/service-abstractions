package com.lightningkite.services.ai.ollama

import com.lightningkite.services.ai.LlmAccess
import kotlin.test.Test
import kotlin.test.assertTrue

class SchemeRegistrationTest {
    @Test
    fun schemeRegistrationSmoke() {
        // Touching the companion triggers scheme registration via its init.
        OllamaLlmAccess.Companion
        assertTrue(LlmAccess.Settings.supports("ollama"), "ollama:// should be registered")
    }
}

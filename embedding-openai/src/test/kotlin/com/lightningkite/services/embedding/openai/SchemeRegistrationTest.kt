package com.lightningkite.services.embedding.openai

import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.embedding.EmbeddingService
import kotlin.test.Test
import kotlin.test.assertEquals

class SchemeRegistrationTest {
    @Test
    fun companionRegistersTheScheme() {
        OpenAiEmbeddingService.Companion
        val service = EmbeddingService.Settings("openai://text-embedding-3-small?apiKey=k&dimensions=256")("embedder", TestSettingContext())
        assertEquals(256, (service as OpenAiEmbeddingService).dimensions)
    }
}

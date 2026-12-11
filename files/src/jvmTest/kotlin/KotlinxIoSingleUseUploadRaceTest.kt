import com.lightningkite.services.TestSettingContext
import com.lightningkite.services.data.Data
import com.lightningkite.services.data.MediaType
import com.lightningkite.services.data.TypedData
import com.lightningkite.services.files.KotlinxIoExternalFileSystem
import com.lightningkite.services.kfile.workingDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

/**
 * The single-use contract callers rely on to scan an upload where it lies: of uploads racing through one
 * request, exactly one lands, and the stored content and media type are both that one's.
 */
class KotlinxIoSingleUseUploadRaceTest {
    private val system = KotlinxIoExternalFileSystem(
        "files",
        TestSettingContext(),
        workingDirectory.then("build/test-files/race-${Uuid.random()}"),
        serveUrl = "http://localhost:8080/files/",
    )

    @Test
    fun exactlyOneConcurrentUploadLands() = runBlocking {
        repeat(50) { round ->
            val file = system.root.then("jail", "$round.file")
            val url = file.uploadRequest(1.minutes).url
            val contenders = listOf(
                TypedData(Data.Text("benign"), MediaType.Image.PNG),
                TypedData(Data.Text("<script>"), MediaType.Text.Html),
            )
            val results = contenders.map { content ->
                async(Dispatchers.IO) { runCatching { system.acceptUpload(url, content) }.isSuccess }
            }.awaitAll()

            assertEquals(1, results.count { it }, "Round $round: exactly one upload must land")
            val winner = contenders[results.indexOf(true)]
            val stored = file.get()!!
            assertEquals(winner.data.text(), stored.data.text(), "Round $round")
            assertEquals(winner.mediaType, stored.mediaType, "Round $round: the loser must not change the media type")
        }
    }
}

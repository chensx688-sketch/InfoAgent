package com.infoagent.data.settings

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.infoagent.agent.ChatMessage
import com.infoagent.agent.OpenAiCompatibleClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [34])
class ModelPresetsDispatchTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun productionModelTransportDoesNotFollowRedirects() {
        assertFalse(OpenAiCompatibleClient.SHARED_HTTP.followRedirects)
        assertFalse(OpenAiCompatibleClient.SHARED_HTTP.followSslRedirects)
    }

    @Test fun selectionIsDurableAndOnlyChosenProviderReceivesRequest() = runBlocking {
        val file = folder.root.resolve("presets.preferences_pb")
        var owner = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val slots = java.util.concurrent.ConcurrentHashMap<String, String>()
        fun open() = ModelCredentialStore(PreferenceDataStoreFactory.create(scope = owner) { file },
            CredentialPointer(slots::get, { id, origin, key ->
                slots[CredentialPointer.origin(id)] = origin
                slots[CredentialPointer.key(id)] = key
                true
            }))
        val seen = mutableListOf<Triple<String, String?, String>>()
        val fakeHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val buf = Buffer()
            requireNotNull(req.body).writeTo(buf)
            seen += Triple(req.url.toString(), req.header("Authorization"), JSONObject(buf.readUtf8()).getString("model"))
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("""{"choices":[{"message":{"content":"{}"}}]}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        try {
            var settings = open()
            val a = "https://one.invalid/v1"
            val b = "https://two.invalid/v2"
            assertNull(settings.saveApi(a, "/a", "alpha", 0.2, 100, "fixture-only-alpha"))
            assertNull(settings.saveCurrentPreset())
            assertNull(settings.saveCurrentPreset())
            assertEquals(1, settings.modelPresets().size)
            assertNull(settings.saveApi(b, "/b", "beta", 0.4, 200, "fixture-only-beta"))
            assertNull(settings.saveCurrentPreset())
            assertEquals("beta", settings.config()?.model)
            assertTrue(seen.isEmpty())
            val presets = settings.modelPresets().associateBy { it.model }
            assertTrue(presets.getValue("beta").current)
            assertFalse(presets.getValue("alpha").current)
            assertNull(settings.selectPreset(presets.getValue("alpha").id))
            assertTrue(seen.isEmpty())
            assertNull(settings.storedKeyFor(b))
            owner.coroutineContext.job.cancelAndJoin()
            owner = CoroutineScope(Dispatchers.IO + SupervisorJob())
            settings = open()
            val client = OpenAiCompatibleClient(fakeHttp)
            suspend fun explicitFixtureRequest(task: ModelTask? = null) =
                settings.config(task)?.let { client.complete(it, listOf(ChatMessage("user", "synthetic"))) }
            explicitFixtureRequest()
            assertNull(settings.selectPreset(presets.getValue("beta").id))
            explicitFixtureRequest()
            assertEquals(listOf(
                Triple("$a/a", "Bearer fixture-only-alpha", "alpha"),
                Triple("$b/b", "Bearer fixture-only-beta", "beta"),
            ), seen)
            ModelTask.entries.forEach { assertEquals("beta", settings.config(it)?.model) }
            val alpha = presets.getValue("alpha").id
            val beta = presets.getValue("beta").id
            assertNull(settings.selectTaskModel(ModelTask.ORGANIZE, alpha))
            assertNull(settings.selectTaskModel(ModelTask.BRIEF, beta))
            assertNull(settings.selectTaskModel(ModelTask.MEMORY, alpha))
            assertEquals(2, seen.size)
            owner.coroutineContext.job.cancelAndJoin()
            owner = CoroutineScope(Dispatchers.IO + SupervisorJob())
            settings = open()
            assertEquals(mapOf(ModelTask.ORGANIZE to alpha, ModelTask.BRIEF to beta, ModelTask.MEMORY to alpha),
                settings.taskModelSelections())
            ModelTask.entries.forEach { assertNotNull(explicitFixtureRequest(it)) }
            assertEquals(listOf(
                Triple("$a/a", "Bearer fixture-only-alpha", "alpha"),
                Triple("$b/b", "Bearer fixture-only-beta", "beta"),
                Triple("$a/a", "Bearer fixture-only-alpha", "alpha"),
            ), seen.drop(2))
            assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("fixture-only-"))
            val alphaOrigin = slots.entries.single { it.key.startsWith("api_origin_v2:") && it.value == a }
            slots[alphaOrigin.key] = b
            assertNotNull(settings.selectPreset(alpha))
            assertNotNull(settings.selectTaskModel(ModelTask.BRIEF, alpha))
            assertNull(explicitFixtureRequest(ModelTask.MEMORY))
            assertNull(explicitFixtureRequest(ModelTask.ORGANIZE))
            assertEquals("beta", settings.config(ModelTask.BRIEF)?.model)
            assertEquals("beta", settings.config()?.model)
            assertNull(settings.selectPreset(presets.getValue("beta").id))
            settings.forgetPreset(presets.getValue("beta").id)
            assertEquals("beta", settings.config()?.model)
            assertNotNull(settings.selectPreset(presets.getValue("beta").id))
            assertNull(explicitFixtureRequest(ModelTask.BRIEF))
            assertNull(settings.selectTaskModel(ModelTask.BRIEF, null))
            assertEquals("beta", settings.config(ModelTask.BRIEF)?.model)
            assertEquals(5, seen.size)
        } finally {
            owner.coroutineContext.job.cancelAndJoin()
        }
    }
}

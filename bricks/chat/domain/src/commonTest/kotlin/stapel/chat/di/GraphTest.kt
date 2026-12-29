@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.chat.di

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.koin.core.annotation.KoinInternalApi
import org.koin.dsl.module
import stapel.audio.AccountAudioStorage
import stapel.audio.AudioFileFormat
import stapel.audio.AudioStorage
import stapel.audio.RecordedAudio
import stapel.cache.ManagedStapelCache
import stapel.cache.di.cacheModule
import stapel.chat.ChatUnsent
import stapel.chat.StapelChat
import stapel.chat.presentation.ThreadPresenter
import stapel.di.stapelKoin
import stapel.mvi.PresenterContext
import stapel.network.SessionMode
import stapel.network.di.networkModule
import stapel.realtime.di.realtimeModule
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.FakeTransport
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import stapel.testing.testEnvironment
import stapel.wire.ActiveAccount
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** `chatModule()` composed with the substrate it needs. */
class GraphTest {
    @OptIn(KoinInternalApi::class)
    @Test
    fun everyBindingResolves() = runTest {
        val app = stapelKoin(
            modules = listOf(
                runtimeModule(object : PlatformContext {}),
                networkModule(testEnvironment()),
                sessionModule(SessionConfig(mode = SessionMode.BearerTokens)),
                cacheModule(),
                realtimeModule(),
                module { single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } } },
                chatModule(),
            ),
            overrides = listOf(
                testOverridesModule(
                    appScope = backgroundScope,
                    dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
                    transport = FakeTransport(),
                    vault = InMemoryTokenVault(),
                ),
            ),
            global = false,
        )
        try {
            val koin = app.koin
            val definitions = koin.instanceRegistry.instances.values.map { it.beanDefinition }.distinct()
                .filter { it.scopeQualifier == koin.scopeRegistry.rootScope.scopeQualifier && it.kind == org.koin.core.definition.Kind.Singleton }
            for (d in definitions) koin.get<Any>(d.primaryType, d.qualifier)
            assertEquals(null, koin.get<StapelChat>().viewer)
            koin.get<ThreadPresenter> { org.koin.core.parameter.parametersOf(PresenterContext(backgroundScope), "c1") }
        } finally {
            app.close()
        }
    }

    private fun tokens(user: String): TokenPair {
        val b64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        return TokenPair(b64.encode("{}".encodeToByteArray()) + "." + b64.encode("{\"user_id\":\"$user\",\"exp\":4102444800}".encodeToByteArray()) + ".sig", "refresh-$user")
    }

    /** The files of an account's voice messages go with its sign-out; another account's, and an expired bearer session's, stay. */
    @Test
    fun aSignOutDeletesTheAccountsRecordingsAndNobodyElses() = runTest {
        for (cause in listOf(SessionEnd.Logout, SessionEnd.Revoked, SessionEnd.Expired, SessionEnd.AccountChanged)) {
            val files = AudioStorage.memory()
            val app = stapelKoin(
                modules = listOf(
                    runtimeModule(object : PlatformContext {}),
                    networkModule(testEnvironment()),
                    sessionModule(SessionConfig(mode = SessionMode.BearerTokens)),
                    cacheModule(),
                    realtimeModule(),
                    module {
                        single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } }
                        single<AudioStorage> { AccountAudioStorage(files, get<ActiveAccount>()) }
                        single<MediaUploader> { Offline }
                    },
                    chatModule(),
                ),
                overrides = listOf(
                    testOverridesModule(
                        appScope = backgroundScope,
                        dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
                        transport = FakeTransport(),
                        vault = InMemoryTokenVault(),
                    ),
                ),
                global = false,
            )
            try {
                val koin = app.koin
                val session = koin.get<SessionManager>()
                val storage = koin.get<AudioStorage>()
                session.restore()
                session.adopt(tokens("a"), SessionKind.Authenticated)
                val first = storage.create("voice-1.m4a").also { storage.write(it, byteArrayOf(1)) }
                koin.get<ManagedStapelCache>().setAccount("a")
                val across = mutableListOf<ChatUnsent>()
                val asking = backgroundScope.launch { koin.get<StapelChat>().unsent.collect { across += it } }
                runCurrent()
                assertEquals(ChatUnsent("a", 0, 0, hasDraft = false), across.last())
                session.adopt(tokens("b"), SessionKind.Authenticated)
                runCurrent()
                // The cache is still on a: its empty outbox says nothing about b's.
                assertEquals(ChatUnsent("b", 0, 0, hasDraft = false, known = false), across.last(), "a's outbox is taken for b's")
                asking.cancel()
                assertEquals(1, storage.length(first), "a's recording is lost to b's sign-in")
                val second = storage.create("voice-2.m4a").also { storage.write(it, byteArrayOf(1)) }
                // Recorded before recordings were kept by account, or by a storage of the app's own: known by its entry alone.
                val flat = files.create("voice-3.m4a").also { files.write(it, byteArrayOf(1)) }
                koin.get<ManagedStapelCache>().setAccount("b")
                val thread = koin.get<StapelChat>().thread("c1")
                thread.sendVoice(RecordedAudio(flat, AudioFileFormat.M4aAac, 1.seconds, 1, listOf(0.5f), 100.milliseconds, files))
                runCurrent()
                assertEquals(1, koin.get<StapelChat>().unsent.first { it.known }.messages)
                val seen = mutableListOf<ChatUnsent>()
                val watching = backgroundScope.launch { koin.get<StapelChat>().unsent.collect { seen += it } }
                runCurrent()
                val ended = (session.state.value as SessionState.Authenticated).generation
                assertTrue(session.sessionLost(cause))
                runCurrent()
                assertEquals(ChatUnsent(null, 0, 0, hasDraft = false, known = false), seen.last(), "$cause: still the former account's")
                watching.cancel()
                val kept = if (cause == SessionEnd.Expired || cause == SessionEnd.AccountChanged) 1L else -1L
                assertEquals(kept, storage.length(second), "$cause")
                assertEquals(kept, files.length(flat), "$cause, of an entry")
                assertEquals(1, storage.length(first), "$cause deletes another account's recording")
                // The person had said yes to a sign-out of b while its session ended by itself.
                session.signingOut(ended) {}
                assertEquals(-1, storage.length(second), "$cause, then given up")
                assertEquals(-1, files.length(flat), "$cause, then given up, of an entry")
                assertEquals(1, storage.length(first), "$cause, then given up: another account's recording")
            } finally {
                app.close()
            }
        }
    }

    private object Offline : MediaUploader {
        override suspend fun upload(purpose: MediaPurpose, file: FilePart, onProgress: ((sent: Long, total: Long?) -> Unit)?): StapelResult<StoredMedia, StapelError> =
            StapelResult.Err(TransportFailure.Offline())
    }

    /** Each switch reaches its own side of the chat. */
    @Test
    fun theSendingSwitchesReachTheChat() = runTest {
        for ((pictures, voice) in listOf(true to true, false to true, true to false)) {
            val app = stapelKoin(
                modules = listOf(
                    runtimeModule(object : PlatformContext {}),
                    networkModule(testEnvironment()),
                    sessionModule(SessionConfig(mode = SessionMode.BearerTokens)),
                    cacheModule(),
                    realtimeModule(),
                    module {
                        single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } }
                        single<MediaUploader> { Offline }
                    },
                    chatModule(sendPictures = pictures, sendVoice = voice),
                ),
                overrides = listOf(
                    testOverridesModule(
                        appScope = backgroundScope,
                        dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
                        transport = FakeTransport(),
                        vault = InMemoryTokenVault(),
                    ),
                ),
                global = false,
            )
            try {
                val chat = app.koin.get<StapelChat>()
                assertEquals(pictures to voice, chat.config.sendPictures to chat.canSendVoice)
            } finally {
                app.close()
            }
        }
    }
}

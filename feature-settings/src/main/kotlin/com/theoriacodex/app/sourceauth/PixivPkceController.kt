package com.theoriacodex.app.sourceauth

import android.net.Uri
import androidx.core.net.toUri
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.pixiv.DEFAULT_PIXIV_REDIRECT_URI
import com.theoriacodex.sources.pixiv.PixivAuthApi
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class PixivPkceController constructor(
    private val authApi: PixivAuthApi,
    private val credentialsProvider: SourceCredentialsProvider,
    private val sessionStore: PixivPkceSessionStore,
    private val redirectUri: String = DEFAULT_PIXIV_REDIRECT_URI,
    private val random: SecureRandom = SecureRandom(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sessionLifetimeMs: Long = DEFAULT_PIXIV_PKCE_SESSION_LIFETIME_MS,
    private val signInScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val signIns = SharedSignIn(signInScope, ::handleAuthorizationCallback)

    suspend fun completeSignIn(uri: Uri): Result<Unit> = signIns.join(uri).await()

    suspend fun startAuthorizationUri(): Uri = pixivPkceControllerMutex.withLock {
        val session = PixivPkceSession(
            state = randomToken(length = 24),
            codeVerifier = randomToken(length = 64),
            createdAtEpochMs = clock(),
        )
        val authorizationUri = authApi.buildAuthorizationUrl(
            codeChallenge = session.codeVerifier.sha256Base64Url(),
            state = session.state,
        ).toUri()
        sessionStore.writeVerified(session)
        authorizationUri
    }

    internal suspend fun handleAuthorizationCallback(uri: Uri): Result<Unit> {
        return runCatchingPreservingCancellation {
            pixivPkceControllerMutex.withLock {
                if (!isPixivAuthorizationCallback(uri)) {
                    throw IllegalStateException("Unsupported Pixiv callback URI")
                }
                val session = sessionStore.read()
                    ?: throw IllegalStateException("Pixiv authorization session not started")
                val code = PixivPkceSessionPolicy.requireAuthorizationCode(
                    session = session,
                    callbackState = uri.getQueryParameter("state"),
                    authorizationCode = uri.getQueryParameter("code"),
                    authorizationError = uri.getQueryParameter("error"),
                    nowEpochMs = clock(),
                    sessionLifetimeMs = sessionLifetimeMs,
                    allowMissingCallbackState = uri.callbackKind() == PixivCallbackKind.PROVIDER_NATIVE,
                )

                val tokens = authApi.exchangeAuthorizationCode(
                    code = code,
                    codeVerifier = session.codeVerifier,
                    redirectUri = redirectUri,
                )
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    credentialsProvider.savePixivTokens(tokens)
                    val consumed = sessionStore.consume(session)
                    check(consumed) {
                        "Pixiv authorization session could not be finalized"
                    }
                }
            }
        }
    }

    private fun randomToken(length: Int): String {
        return buildString(length) {
            repeat(length) {
                append(tokenAlphabet[random.nextInt(tokenAlphabet.size)])
            }
        }
    }
}

internal class SharedSignIn(
    private val scope: CoroutineScope,
    private val exchange: suspend (Uri) -> Result<Unit>,
) {
    private var latest: Pair<Uri, Deferred<Result<Unit>>>? = null

    @Synchronized
    fun join(callback: Uri): Deferred<Result<Unit>> =
        latest?.takeIf { (joined, result) -> joined == callback && result.mayStillSucceed() }?.second
            ?: scope.async { exchange(callback) }.also { latest = callback to it }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun Deferred<Result<Unit>>.mayStillSucceed() = !isCompleted || (!isCancelled && getCompleted().isSuccess)
}

private val tokenAlphabet: List<Char> = PIXIV_PKCE_TOKEN_ALPHABET.toList()
private val pixivPkceControllerMutex = Mutex()

private fun String.sha256Base64Url(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val bytes = digest.digest(toByteArray(Charsets.UTF_8))
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

package com.theoriacodex.extensionhost

import com.theoriacodex.domain.series.ExtensionChoiceStore
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.series.ExtensionRepoList
import com.theoriacodex.domain.series.storedRepoAddress
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class StoredExtensionRepoList(private val choices: ExtensionChoiceStore) : ExtensionRepoList {
    override suspend fun repos(): List<ExtensionRepo> = choices.choices().repos

    override suspend fun restore(repos: List<ExtensionRepo>): Map<String, String> {
        val problems = LinkedHashMap<String, String>()
        val accepted = LinkedHashMap<String, ExtensionRepo>()
        for (repo in repos) {
            val url = storedRepoAddress(repo.url)
            val key = repo.signingKey.lowercase()
            when {
                !isHttps(url) -> problems[repo.url] = NOT_HTTPS
                !key.matches(FINGERPRINT) -> problems[repo.url] = "Names no signing key"
                else -> accepted.putIfAbsent(url, ExtensionRepo(url, repo.name.ifBlank { url }, key))
            }
        }
        choices.update { current ->
            val held = current.repos.mapTo(HashSet()) { it.url }
            current.copy(repos = current.repos + accepted.values.filter { it.url !in held })
        }
        return problems
    }
}

internal val FINGERPRINT = Regex("[0-9a-f]{64}")

internal const val NOT_HTTPS = "Not an https address"

internal fun isHttps(url: String) = url.toHttpUrlOrNull()?.isHttps == true

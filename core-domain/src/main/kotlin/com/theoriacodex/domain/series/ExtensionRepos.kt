package com.theoriacodex.domain.series

import com.theoriacodex.domain.encoding.asciiHost
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

data class ExtensionRepo(
    val url: String,
    val name: String,
    val signingKey: String,
)

data class NewExtensionRepo(val url: String, val signingKey: String? = null)

fun storedRepoAddress(url: String): String {
    val trimmed = url.trim().trimEnd('/')
    return LEGACY_REPO_FILES.firstNotNullOfOrNull { file -> trimmed.removeSuffix("/$file").takeIf { it != trimmed } } ?: trimmed
}

private val LEGACY_REPO_FILES = listOf("index.min.json", "repo.json")

fun repoHost(url: String): String? {
    val rest = url.trim().takeIf { it.startsWith(HTTPS_PREFIX) }?.substring(HTTPS_PREFIX.length) ?: return null
    val authorityEnd = rest.indexOfFirst { it in AUTHORITY_ENDS }.takeIf { it >= 0 } ?: rest.length
    val authority = rest.substring(0, authorityEnd).substringAfterLast('@')
    val host = if (authority.startsWith('[')) authority.substringBefore(']') + "]" else authority.substringBefore(':')
    return asciiHost(host)
}

private const val HTTPS_PREFIX = "https://"
private const val AUTHORITY_ENDS = "/\\?#"

data class RepoExtension(
    val repo: String,
    val packageName: String,
    val name: String,
    val languages: List<String>,
    val versionName: String,
    val kind: SeriesKind,
    val status: Status,
    val iconUrl: String? = null,
    val sources: List<SourceKey> = emptyList(),
) {
    enum class Status {
        AVAILABLE,

        INSTALLED,

        UPDATE,

        OTHER_KEY,
    }
}

data class RepoListing(val extensions: List<RepoExtension>, val problems: Map<String, String> = emptyMap())

interface ExtensionRepos {
    val changes: Flow<Unit> get() = emptyFlow()

    suspend fun repos(): List<ExtensionRepo>

    suspend fun add(repos: List<NewExtensionRepo>): Map<String, String>

    suspend fun restore(repos: List<ExtensionRepo>): Map<String, String>

    suspend fun remove(url: String)

    suspend fun available(refresh: Boolean = false): RepoListing

    suspend fun install(repo: String, packageName: String): String?

    suspend fun uninstall(id: String)
}

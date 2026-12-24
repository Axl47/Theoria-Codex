package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class CreatorAliasesTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun profile(source: SourceKey, id: String, query: String? = "q:$id") =
        CreatorProfile(source, "Name $id", id, uploadsQuery = query)

    private val pixiv = profile(SourceKey.PIXIV, "1")
    private val gelbooru = profile(SourceKey.GELBOORU, "1")
    private val iwara = profile(SourceKey.IWARA, "1")

    @Test fun `group keys cannot be forged by joining profile keys (ADR 0251)`() {
        val a = CreatorProfile(SourceKey.PIXIV, "a", "b", uploadsQuery = "q")
        val b = CreatorProfile(SourceKey.PIXIV, "c", "d", uploadsQuery = "q")
        val forged = CreatorProfile(SourceKey.PIXIV, "x", "bpixiv:d", uploadsQuery = "q")
        assertNotEquals(creatorGroupKey(listOf(a, b)), creatorGroupKey(listOf(forged)))
        assertNotEquals(creatorGroupKey(listOf(a, b)), creatorGroupKey(listOf(b, a)))
    }

    @Test fun `normalization holds its invariants and is idempotent for random input (ADR 0251)`() {
        val random = Random(7)
        val pool = (0 until 24).map { profile(SourceKey.PIXIV, "$it", if (it % 9 == 0) null else "q$it") }
        repeat(300) {
            val groups = List(random.nextInt(0, 8)) { List(random.nextInt(0, 12)) { pool.random(random) } }
            val normalized = normalizeCreatorAliases(groups)
            assertEquals(normalized, normalizeCreatorAliases(normalized))
            val keys = normalized.flatten().map { it.followKey() }
            assertEquals(keys.size, keys.toSet().size)
            normalized.forEach { group ->
                assertTrue(group.size in 2..MAX_ALIAS_MEMBERS)
                assertTrue(group.all { !it.uploadsQuery.isNullOrBlank() })
            }
        }
    }

    @Test fun `overlapping groups merge, and a union over the cap drops the later group whole`() {
        val many = (1..7).map { profile(SourceKey.PIXIV, "m$it") }
        val merged = normalizeCreatorAliases(listOf(listOf(pixiv, gelbooru), listOf(gelbooru, iwara)))
        assertEquals(listOf(listOf(pixiv, gelbooru, iwara)), merged)
        val dropped = normalizeCreatorAliases(listOf(many, listOf(many.first(), pixiv, gelbooru)))
        assertEquals(listOf(many), dropped)
    }

    @Test fun `linking merges whole groups, refuses a ninth profile, and unlinking dissolves a pair`() {
        val linked = emptyList<List<CreatorProfile>>().linked(pixiv, gelbooru)
        assertEquals(listOf(listOf(pixiv, gelbooru)), linked)
        assertEquals(listOf(listOf(pixiv, gelbooru, iwara)), linked.linked(gelbooru, iwara))
        assertEquals(emptyList<List<CreatorProfile>>(), linked.unlinked(gelbooru))
        val full = (1..8).map { profile(SourceKey.PIXIV, "f$it") }
        val group = full.drop(1).fold(emptyList<List<CreatorProfile>>()) { groups, next -> groups.linked(full.first(), next) }
        assertTrue(runCatching { group.linked(full.first(), pixiv) }.isFailure)
        assertTrue(runCatching { emptyList<List<CreatorProfile>>().linked(pixiv, profile(SourceKey.IWARA, "9", null)) }.isFailure)
    }

    @Test fun `linking and unlinking never touch a follow record, and group follows start with blank marks (ADR 0251)`() = runTest {
        val settings = InMemorySettingsRepository()
        val repository = CreatorFollowsRepository(settings)
        repository.follow(pixiv, emptyList())
        val before = repository.observe().first()
        repository.linkCreators(pixiv, gelbooru)
        assertEquals(before, repository.observe().first())
        repository.followMembers(listOf(pixiv, gelbooru))
        val followed = repository.observe().first()
        assertEquals(before.single(), followed.first())
        assertEquals(emptyList<String>(), followed.last().marks.knownPostIds)
        assertEquals(null, followed.last().marks.checkedAtEpochMs)
        repository.unlinkCreator(gelbooru)
        assertEquals(followed, repository.observe().first())
        assertTrue(settings.observeSettings().first().creatorAliases.isEmpty())
    }

    @Test fun `unfollowing a group removes every followed member and one undo restores them in place`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        repository.follow(iwara, emptyList())
        repository.followMembers(listOf(pixiv, gelbooru))
        val before = repository.observe().first()
        val removed = requireNotNull(repository.unfollow(listOf(pixiv, gelbooru)))
        assertEquals(listOf(iwara), repository.observe().first().map { it.creator })
        repository.restore(removed)
        assertEquals(before, repository.observe().first())
    }

    @Test fun `a group follow at the cap fails whole (ADR 0251)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        repeat(199) { repository.follow(profile(SourceKey.PIXIV, "n$it"), emptyList()) }
        assertTrue(runCatching { repository.followMembers(listOf(pixiv, gelbooru)) }.isFailure)
        assertEquals(199, repository.observe().first().size)
    }

    @Test fun `a group counts each new post once per source`() {
        fun follow(creator: CreatorProfile) = FollowedCreator(creator, creator.followKey(), NewPostMarks(latestPostIds = listOf("a", "b")))
        val sameSource = pixiv.copy(profileId = "2", uploadsQuery = "q:2")
        assertEquals(2, listOf(follow(pixiv), follow(sameSource)).unitNewCount())
        assertEquals(4, listOf(follow(pixiv), follow(gelbooru)).unitNewCount())
    }

    @Test fun `aliases round trip a backup, an alias-free backup keeps its older version, and an older version refuses aliases (ADR 0251)`() {
        val codec = ProfileBackupCodec()
        fun backup(aliases: List<List<CreatorProfile>>) = ProfileBackup(
            1L, RepositoryPolicies.normalizeSettings(AppSettings(creatorAliases = aliases)),
            BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
        )
        fun tree(bytes: ByteArray): JsonObject = DurableJson.parseToJsonElement(bytes.decodeToString()).jsonObject

        val withAliases = codec.encode(backup(listOf(listOf(pixiv, iwara))))
        assertEquals(7, tree(withAliases).getValue("version").jsonPrimitive.int)
        assertEquals(listOf(listOf(pixiv, iwara)), codec.decode(withAliases).settings.creatorAliases)
        assertTrue(tree(codec.encode(backup(emptyList())) ).getValue("version").jsonPrimitive.int < 7)

        val older = withAliases.decodeToString().replace("\"version\":7", "\"version\":6")
        assertTrue(runCatching { codec.decode(older.toByteArray()) }.isFailure)
    }

    @Test fun `a backup whose alias list would need repair is refused whole, never silently fixed (ADR 0251)`() {
        val codec = ProfileBackupCodec()
        val good = DurableJson.parseToJsonElement(
            codec.encode(
                ProfileBackup(
                    1L, RepositoryPolicies.normalizeSettings(AppSettings(creatorAliases = listOf(listOf(pixiv, iwara)))),
                    BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
                ),
            ).decodeToString(),
        ).jsonObject

        fun member(source: String, id: String, query: String? = "q:$id") =
            """{"source":"$source","displayName":"Name $id","profileId":"$id","uploadsQuery":${query?.let { "\"$it\"" }}}"""

        fun refuses(version: Int, groups: String) {
            val settings = good.getValue("settings").jsonObject
            val edited = JsonObject(
                good + ("version" to JsonPrimitive(version)) +
                    ("settings" to JsonObject(settings + ("creatorAliases" to DurableJson.parseToJsonElement(groups)))),
            )
            assertTrue(groups, runCatching { codec.decode(edited.toString().toByteArray()) }.isFailure)
        }

        refuses(7, "[[${member("PIXIV", "1")},${member("IWARA", "2")},${member("PIXIV", "1")}]]")
        refuses(7, "[[${member("PIXIV", "1")},${member("NOPE", "2")}]]")
        refuses(7, "[[${member("PIXIV", "1")},${member("IWARA", "2", query = " ")}]]")
        refuses(7, "[[${member("PIXIV", "1")}]]")
        refuses(7, "[[${member("PIXIV", "1")},${member("IWARA", "2")}],[${member("IWARA", "2")},${member("GELBOORU", "3")}]]")
        refuses(7, "[[${(1..9).joinToString(",") { member("PIXIV", "$it") }}]]")
        refuses(7, (0..100).joinToString(",", "[", "]") { "[${member("PIXIV", "a$it")},${member("IWARA", "b$it")}]" })
        refuses(6, "null")
        refuses(6, "[]")
    }

    @Test fun `a 101st group is refused instead of being dropped (ADR 0251)`() {
        val groups = (0 until MAX_ALIAS_GROUPS).fold(emptyList<List<CreatorProfile>>()) { aliases, index ->
            aliases.linked(profile(SourceKey.PIXIV, "a$index"), profile(SourceKey.IWARA, "b$index"))
        }
        assertEquals(MAX_ALIAS_GROUPS, groups.size)
        assertTrue(runCatching { groups.linked(profile(SourceKey.PIXIV, "x"), profile(SourceKey.IWARA, "y")) }.isFailure)
        assertEquals(groups, groups.linked(profile(SourceKey.PIXIV, "a0"), profile(SourceKey.IWARA, "b0")))
    }

    @Test fun `restoring merges aliases with the local ones and is idempotent (ADR 0251)`() = runTest {
        val local = InMemorySettingsRepository()
        local.updateSettings { it.copy(creatorAliases = listOf(listOf(pixiv, gelbooru))) }
        val service = ProfileBackupService(
            local, FakeBackupStore(), InMemorySavedSearchRepository(), InMemoryReadingPositionRepository(),
            temporary.newFolder().resolve("restore.json"),
        )
        val codec = ProfileBackupCodec()
        val imported = ProfileBackup(
            1L, RepositoryPolicies.normalizeSettings(AppSettings(creatorAliases = listOf(listOf(gelbooru, iwara)))),
            BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList()),
        )
        service.restore(codec.encode(imported))
        val once = local.observeSettings().first().creatorAliases
        service.restore(codec.encode(imported))
        assertEquals(listOf(listOf(pixiv, gelbooru, iwara)), once)
        assertEquals(once, local.observeSettings().first().creatorAliases)
    }
}

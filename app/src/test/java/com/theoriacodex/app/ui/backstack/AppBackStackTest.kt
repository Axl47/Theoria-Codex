package com.theoriacodex.app.ui.backstack

import com.theoriacodex.app.settings.SettingsLink
import com.theoriacodex.app.settings.SettingsPage
import android.app.Application
import com.theoriacodex.app.series.ExtensionsSubpage
import com.theoriacodex.app.series.SeriesPageLink
import com.theoriacodex.app.series.SharedEntryFocus
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppBackStackTest {
    private val stack = AppBackStack()

    @Test fun `Home never leaves, and every closed screen not yet released is released once (ADR 0350)`() {
        assertFalse(stack.pop())
        stack.push(AppScreen.Settings())
        val settings = stack.current.id
        stack.push(AppScreen.Viewer)
        val viewer = stack.current.id
        stack.replaceTop(AppScreen.Creator(creator))
        val creator = stack.current.id
        stack.popToHome()
        assertEquals(listOf(AppScreen.Home), screens())
        val released = mutableListOf<String>()
        stack.released(settings)
        repeat(2) { stack.releaseClosed(released::add) }
        assertEquals(listOf(viewer, creator).sorted(), released.sorted())
    }

    @Test fun `reusing the top keeps its id and marks but is a new entry, and only the same kind is reused (ADR 0350)`() {
        stack.push(AppScreen.LibrarySearch("one"))
        val first = stack.current
        first.marks = EntryMarks(tagSheetRequested = true)
        stack.push(AppScreen.LibrarySearch("two"), reuseTop = true)
        assertEquals(listOf(AppScreen.Home, AppScreen.LibrarySearch("two")), screens())
        assertNotSame(first, stack.current)
        assertEquals(first.id to first.marks, stack.current.id to stack.current.marks)
        stack.push(AppScreen.Viewer, reuseTop = true)
        assertNotEquals(first.id, stack.current.id)
    }

    @Test fun `a screen belongs to the nearest Search under it, and a trail is the unbroken run of Viewers (ADR 0350)`() {
        stack.push(AppScreen.Viewer)
        assertNull(stack.current.searchOrigin)
        stack.push(AppScreen.BranchSearch(title = "cat"))
        val search = stack.current.id
        stack.push(AppScreen.Viewer)
        stack.push(AppScreen.Viewer)
        assertEquals(search, stack.current.searchOrigin)
        assertEquals(listOf(stack.entries[3]), stack.current.viewersBelow)
    }

    @Test fun `a list saved by an earlier release loads every screen (ADR 0350)`() {
        val everything = listOf(
            AppScreen.Home,
            AppScreen.Settings(),
            AppScreen.Settings(SettingsLink(SettingsPage.SITES, search = "key")),
            AppScreen.BuiltInSite(SourceKey.PIXIV),
            AppScreen.SiteForm,
            AppScreen.Extensions(ExtensionsSubpage.REPOS, addRepo = "https://repo.example"),
            AppScreen.Series(
                SeriesId(source, "/manga/1"), entry = "/ch/2", shared = SharedEntryFocus("/ch/2", 2f, 3, 4), link = SeriesPageLink("https://web.example"),
            ),
            AppScreen.SeriesSourceResults(source, genre = "Drama", search = "cat"),
            AppScreen.Creator(creator),
            AppScreen.CodexDetail("codex"),
            AppScreen.LibrarySearch("profile"),
            AppScreen.Triage(ViewerStreamSource.CODEX, "codex:1", setOf("2")),
            AppScreen.BranchSearch(query = "saved", title = "cat"),
            AppScreen.Viewer,
        )
        val restored = decodeBackStack(SAVED)
        assertEquals(everything, restored.map { it.screen })
        assertEquals(AppScreen.serializer().descriptor.getElementDescriptor(1).elementsCount, everything.distinctBy { it::class }.size)
        assertEquals(2, restored.last().revision)
        assertEquals(EntryMarks("cat", "tag:cat", "danbooru\ncat", listOf("danbooru\ndog"), true, true, true), restored.last().marks)
        assertEquals(restored[12].id, restored.last().searchOrigin)
        val again = decodeBackStack(encodeBackStack(restored))
        assertEquals(restored.map { listOf(it.id, it.screen, it.revision, it.marks) }, again.map { listOf(it.id, it.screen, it.revision, it.marks) })
    }

    @Test fun `a damaged list keeps what is readable below the damage, and never crashes (ADR 0350)`() {
        fun kinds(text: String?) = AppBackStack(decodeBackStack(text)).entries.map { it.screen }
        val home = """{"id":"1","screen":{"type":"home"}}"""
        val settings = """{"id":"2","screen":{"type":"settings","new":1},"later":true}"""
        val viewer = """{"id":"4","screen":{"type":"viewer"}}"""
        assertEquals(listOf(AppScreen.Home, AppScreen.Settings()), kinds("""[$home,$settings,{"id":"3","screen":{"type":"gone"}},$viewer]"""))
        assertEquals(listOf(AppScreen.Home), kinds("""[$home,{"id":"3","screen":{"type":"series","source":"no such site","address":"/1"}}]"""))
        listOf(null, "", "[]", "{}", "{", "[$settings]", "[$home,$home]").forEach { assertEquals(it, listOf(AppScreen.Home), kinds(it)) }
    }

    private fun screens() = stack.entries.map { it.screen }

    private companion object {
        val source = SourceKey.parseOrThrow("custom_mihon_1")
        val creator = CreatorProfile(SourceKey.PIXIV, "artist", "1", uploadsQuery = "user:1")
        const val SAVED = """[{"id":"0","screen":{"type":"home"}},""" +
            """{"id":"1","screen":{"type":"settings"}},""" +
            """{"id":"1a","screen":{"type":"settings","link":{"page":"SITES","search":"key"}}},""" +
            """{"id":"1b","screen":{"type":"built-in-site","source":"PIXIV"}},""" +
            """{"id":"1c","screen":{"type":"site-form"}},""" +
            """{"id":"2","screen":{"type":"extensions","page":"REPOS","addRepo":"https://repo.example"}},""" +
            """{"id":"3","screen":{"type":"series","source":"custom_mihon_1","address":"/manga/1","entry":"/ch/2","sharedEntry":"/ch/2",""" +
            """"sharedNumber":2.0,"sharedPage":3,"sharedAt":4,"linked":true,"linkWeb":"https://web.example"}},""" +
            """{"id":"4","screen":{"type":"series-results","source":"custom_mihon_1","genre":"Drama","search":"cat"}},""" +
            """{"id":"5","screen":{"type":"creator","creator":["PIXIV","artist","1","","user:1"]}},""" +
            """{"id":"6","screen":{"type":"codex","codexId":"codex"}},""" +
            """{"id":"7","screen":{"type":"library-search","profileId":"profile"}},""" +
            """{"id":"8","screen":{"type":"triage","source":"CODEX","feedKey":"codex:1","removesAlsoIn":["2"]}},""" +
            """{"id":"9","screen":{"type":"search","query":"saved","title":"cat"}},""" +
            """{"id":"10","screen":{"type":"viewer"},"revision":2,"marks":{"trailLabel":"cat","trailKey":"tag:cat","trailTag":"danbooru\ncat",""" +
            """"trailReplay":["danbooru\ndog"],"sharedFocusUsed":true,"linkedEntryOpened":true,"tagSheetRequested":true}}]"""
    }
}

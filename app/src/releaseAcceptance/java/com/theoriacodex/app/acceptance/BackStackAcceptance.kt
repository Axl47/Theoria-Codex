package com.theoriacodex.app.acceptance

import com.theoriacodex.app.ui.backstack.decodeBackStack
import com.theoriacodex.app.ui.backstack.encodeBackStack

internal fun verifySavedScreens() {
    val restored = decodeBackStack(SAVED_SCREENS)
    check(restored.map { it.id } == List(11) { "$it" }) { "saved screens restored as ${restored.map { it.id to it.screen }}" }
    val again = decodeBackStack(encodeBackStack(restored))
    check(again.map { it.screen to it.marks } == restored.map { it.screen to it.marks }) { "saved screens came back as ${again.map { it.screen }}" }
}

private const val SAVED_SCREENS = """[{"id":"0","screen":{"type":"home"}},""" +
    """{"id":"1","screen":{"type":"settings"}},""" +
    """{"id":"2","screen":{"type":"extensions","page":"REPOS","addRepo":"https://repo.example"}},""" +
    """{"id":"3","screen":{"type":"series","source":"custom_mihon_1","address":"/manga/1","entry":"/ch/2","linked":true}},""" +
    """{"id":"4","screen":{"type":"series-results","source":"custom_mihon_1","genre":"Drama"}},""" +
    """{"id":"5","screen":{"type":"creator","creator":["PIXIV","artist","1","",""]}},""" +
    """{"id":"6","screen":{"type":"codex","codexId":"codex"}},""" +
    """{"id":"7","screen":{"type":"library-search","profileId":"profile"}},""" +
    """{"id":"8","screen":{"type":"triage","source":"CODEX","feedKey":"codex:1","removesAlsoIn":["2"]}},""" +
    """{"id":"9","screen":{"type":"search","title":"cat"}},""" +
    """{"id":"10","screen":{"type":"viewer"},"revision":2,"marks":{"trailLabel":"cat","trailReplay":["dog"]}}]"""

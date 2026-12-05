package com.theoriacodex.app.settings.sites

import com.theoriacodex.app.source.SiteCheckTarget
import com.theoriacodex.app.source.SiteChecks
import com.theoriacodex.domain.source.ProbeFailure
import com.theoriacodex.domain.source.SiteProbeResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class CustomSiteCheckOwnershipTest {
    private val controller = FakeCustomSitesController().apply {
        onProbe = { call -> if (call.headers.userAgent == null) blocked else supported() }
    }
    private val blocked = SiteProbeResult.Unreachable(address("safebooru.org"), ProbeFailure.BLOCKED)

    private class StartedCheck(val target: SiteCheckTarget, val origin: SiteForm?)

    @Test fun `a new site's browser check never applies to a form state other than the one that started it (ADR 0243)`() = runTest {
        repeat(SEEDS) { seed -> interleave(Random(seed)) }
    }

    private fun TestScope.interleave(random: Random) {
        lateinit var checks: SiteChecks
        val owner = CustomSitesViewModel(controller, siteChecks(controller, backgroundScope).also { checks = it }, backgroundScope)
        backgroundScope.launch { owner.acceptSetupRequests() }
        runCurrent()
        val started = mutableListOf<StartedCheck>()
        repeat(STEPS) {
            when (random.nextInt(9)) {
                0 -> {
                    val before = checks.opened
                    owner.onAction(CustomSitesAction.VerifyNewSite)
                    checks.opened?.takeIf { it !== before }?.let { started += StartedCheck(it.target, owner.state.value.form) }
                }
                1 -> owner.onAction(CustomSitesAction.SetAddress(ADDRESSES.random(random)))
                2 -> owner.onAction(CustomSitesAction.SetLabel("label ${random.nextInt(3)}"))
                3 -> owner.onAction(CustomSitesAction.Probe)
                4 -> controller.requestSetup("https://${ADDRESSES.random(random)}", probe = false)
                5 -> owner.onAction(CustomSitesAction.CloseForm)
                6 -> owner.onAction(CustomSitesAction.StartAdd)
                7 -> checks.opened?.let { checks.pageLoaded(it, "WebView/${random.nextInt(3)}", letThrough = true) }
                else -> started.randomOrNull(random)?.let { check -> completeLate(owner, check, random) }
            }
            runCurrent()
        }
    }

    private fun TestScope.completeLate(owner: CustomSitesViewModel, check: StartedCheck, random: Random) {
        val before = owner.state.value.form
        backgroundScope.launch { check.target.complete("Late/${random.nextInt(3)}") }
        runCurrent()
        if (before !== check.origin) assertSame(before, owner.state.value.form)
    }

    private companion object {
        const val SEEDS = 300
        const val STEPS = 40
        val ADDRESSES = listOf("safebooru.org", "safebooru.org/sub", "gelbooru.com")
    }
}

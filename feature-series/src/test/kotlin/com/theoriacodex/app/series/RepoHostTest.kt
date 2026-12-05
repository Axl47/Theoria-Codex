package com.theoriacodex.domain.series

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepoHostTest {
    @Test fun `the host is the full registrable name a request would reach`() {
        val cases = mapOf(
            "https://raw.githubusercontent.com.mirror-cdn.attacker.dev/index.min.json" to "raw.githubusercontent.com.mirror-cdn.attacker.dev",
            " https://Raw.GitHubUserContent.com:443/keiyoushi/extensions/repo " to "raw.githubusercontent.com",
            "https://raw.githubusercontent.com@attacker.dev/index.min.json" to "attacker.dev",
            "https://attacker.dev\\@raw.githubusercontent.com/index.min.json" to "attacker.dev",
            "https://github。com.attacker.dev/repo" to "github.com.attacker.dev",
            "https://repo.example?x=@github.com" to "repo.example",
        )
        cases.forEach { (url, host) -> assertEquals(url, host, repoHost(url)) }
    }

    @Test fun `a lookalike unicode host shows as punycode`() {
        val host = repoHost("https://gіthub.com/repo")
        assertTrue(host.orEmpty(), host.orEmpty().startsWith("xn--"))
    }

    @Test fun `addresses a repo add would refuse show no host`() {
        listOf("", "http://repo.example", "repo.example/index.min.json", "https:///index.min.json").forEach { assertNull(it, repoHost(it)) }
    }
}

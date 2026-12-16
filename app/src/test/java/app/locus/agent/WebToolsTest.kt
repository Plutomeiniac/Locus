package app.locus.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebToolsTest {
    @Test fun onlyHttpAndHttpsAreAllowed() {
        assertEquals("https://example.com/a?b=1", WebUrl.check("https://example.com/a?b=1"))
        assertEquals("HTTP://Example.com", WebUrl.check("HTTP://Example.com"))
        listOf(
            "javascript:alert(1)", "file:///sdcard/secret.txt", "content://media/external/1", "intent://scan#Intent;scheme=zxing;end",
            "data:text/html,<script>x</script>", "ftp://example.com", "about:blank", "mailto:a@b.c", "https://user:pw@evil.example/",
            "https:///nohost", "https://exa mple.com", "",
        ).forEach { assertNull(it, WebUrl.check(it)) }
    }

    @Test fun normalizeAddsHttpsToBareAddresses() {
        assertEquals("https://example.com", WebUrl.normalize("example.com"))
        assertEquals("https://localhost:8080/x", WebUrl.normalize("localhost:8080/x"))
        assertEquals("http://example.com", WebUrl.normalize(" http://example.com "))
        assertNull(WebUrl.normalize("javascript:alert(1)"))
        assertNull(WebUrl.normalize("JavaScript:alert(1)"))
        assertNull(WebUrl.normalize("intent:#Intent;end"))
        assertNull(WebUrl.normalize("data:text/plain,hi"))
    }

    private val ddg = """
        <div class="result results_links results_links_deep result--ad">
          <h2 class="result__title"><a rel="nofollow" class="result__a" href="https://duckduckgo.com/y.js?ad_domain=ads.example&amp;u3=x">Buy stuff</a></h2>
          <a class="result__snippet" href="https://duckduckgo.com/y.js?x">Ad snippet</a>
        </div>
        <div class="result results_links results_links_deep web-result ">
          <h2 class="result__title">
            <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fkotlinlang.org%2Fdocs%2Fhome.html&amp;rut=abc">Kotlin <b>Docs</b> &amp; more</a>
          </h2>
          <a class="result__url" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fkotlinlang.org">kotlinlang.org</a>
          <a class="result__snippet" href="//duckduckgo.com/l/?uddg=x">Learn <b>Kotlin</b>&#39;s basics &#x2014; fast.</a>
        </div>
        <div class="result results_links web-result">
          <h2 class="result__title"><a class="result__a" rel="nofollow" href="https://example.org/page">Direct link</a></h2>
        </div>
        <div class="result web-result">
          <a class="result__a" href="//duckduckgo.com/l/?uddg=javascript%3Aalert(1)">Evil</a>
          <div class="result__snippet">dropped with its bad link</div>
        </div>
    """.trimIndent()

    @Test fun parsesDuckDuckGoResultsAndUnwrapsRedirects() {
        val r = WebSearch.parse(ddg)
        assertEquals(2, r.size)
        assertEquals(SearchResult("Kotlin Docs & more", "https://kotlinlang.org/docs/home.html", "Learn Kotlin's basics — fast."), r[0])
        assertEquals(SearchResult("Direct link", "https://example.org/page", ""), r[1])
        assertEquals(1, WebSearch.parse(ddg, max = 1).size)
        assertTrue(WebSearch.parse("<html>captcha</html>").isEmpty())
    }

    @Test fun searchUrlEncodesQuery() {
        assertEquals("https://html.duckduckgo.com/html/?q=a+%26+b%3F", WebSearch.url("a & b?"))
    }

    @Test fun pageFormatKeepsElementsWithinResultCap() {
        val els = (1..60).map { WebElement(it, "link", "Link number $it with a long label", "https://example.com/" + "p".repeat(90)) }
        val out = WebTools.format(Page("https://example.com/", "T", "x".repeat(20_000), els))
        assertTrue(out.startsWith(WebTools.MARK))
        assertTrue(out.length <= Tools.MAX_RESULT)
        assertTrue(out.contains("[1] link \"Link number 1"))
        assertTrue(out.contains("scroll down"))
        assertTrue(WebTools.format(Page("about:blank", "", "")).contains("No page is open"))
    }
}

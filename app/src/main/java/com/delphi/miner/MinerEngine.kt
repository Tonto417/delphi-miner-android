package com.delphi.miner

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

object MinerEngine {
    private val blockedDomains = listOf(
        "kalshi.com", "x.com", "twitter.com", "reddit.com",
        "buses.co.uk", "unitetheunion.org", "news.google.com", "bing.com"
    )

    fun checkTelemetry(market: CompetitionMarket): EvidenceFinding? {
        val q = market.question.lowercase(Locale.US)
        val nowIso = MinerStore.nowIsoUtc()

        if (q.contains("rhine") && q.contains("kaub")) {
            val url = "https://www.pegelonline.wsv.de/webservices/rest-api/v2/stations/KAUB/W/currentmeasurement.json"
            val raw = DelphiApiClient.httpGet(url, emptyMap()) ?: return null
            val obj = JSONObject(raw)
            val cm = obj.optDouble("value", Double.NaN)
            val ts = obj.optString("timestamp", nowIso)
            if (!cm.isNaN()) {
                val dir = if (cm > 115.0) "YES" else "NO"
                val probTo = if (dir == "YES") 0.76 else 0.24
                return buildFinding(
                    market, "TELEMETRY", dir, probTo, false,
                    "$ts: WSV Pegelonline live gauge at Kaub reports W = $cm cm ($url).",
                    "Live WSV Pegelonline reading ($cm cm vs 115 cm threshold) updates trajectory toward Dec 3 settlement.",
                    url
                )
            }
        }

        if (q.contains("wikipedia") && q.contains("siteinfo")) {
            val url = "https://en.wikipedia.org/w/api.php?action=query&meta=siteinfo&siprop=statistics&format=json"
            val raw = DelphiApiClient.httpGet(url, emptyMap()) ?: return null
            val articles = JSONObject(raw).optJSONObject("query")?.optJSONObject("statistics")?.optLong("articles", -1L) ?: -1L
            if (articles > 0) {
                val dir = if (articles >= 7260000L) "YES" else "NO"
                return buildFinding(
                    market, "TELEMETRY", dir, if (dir == "YES") 0.76 else 0.30, false,
                    "$nowIso: Wikipedia siteinfo API reports $articles articles ($url).",
                    "Direct Wikimedia statistics API establishes current article count ($articles).",
                    url
                )
            }
        }

        if (q.contains("oven-sh/bun")) {
            val url = "https://api.github.com/repos/oven-sh/bun/releases/latest"
            val raw = DelphiApiClient.httpGet(url, emptyMap()) ?: return null
            val obj = JSONObject(raw)
            val tag = obj.optString("tag_name", "")
            val pub = obj.optString("published_at", nowIso)
            if (tag.isNotBlank()) {
                val reached = tag >= "bun-v1.4.6"
                return buildFinding(
                    market, "TELEMETRY", if (reached) "YES" else "NO", if (reached) 0.99 else 0.45, reached,
                    "$pub: GitHub Releases API for oven-sh/bun reports latest tag $tag ($url).",
                    "Official GitHub Releases API deterministically tracks oven-sh/bun release tags.",
                    url
                )
            }
        }

        if (q.contains("go 1.27.5") || q.contains("go.dev/doc/devel/release")) {
            val url = "https://go.dev/dl/?mode=json"
            val raw = DelphiApiClient.httpGet(url, emptyMap()) ?: return null
            val arr = JSONArray(raw)
            if (arr.length() > 0) {
                var hasTarget = false
                for (i in 0 until arr.length()) {
                    if (arr.getJSONObject(i).optString("version", "").contains("go1.27.5")) hasTarget = true
                }
                val latest = arr.getJSONObject(0).optString("version", "unknown")
                return buildFinding(
                    market, "TELEMETRY", if (hasTarget) "YES" else "NO", if (hasTarget) 0.99 else 0.45, hasTarget,
                    "$nowIso: Official go.dev/dl/?mode=json lists latest $latest (go1.27.5 present: $hasTarget) ($url).",
                    "Official Go release JSON deterministically verifies whether go1.27.5 is live.",
                    url
                )
            }
        }

        return null
    }

    fun checkFreshVerifiedNews(market: CompetitionMarket, maxAgeHours: Int = 3): EvidenceFinding? {
        val query = buildQuery(market.question)
        if (query.isBlank()) return null
        val rssUrl = "https://www.bing.com/news/search?q=" + URLEncoder.encode(query, "UTF-8") + "&format=rss"
        val xml = DelphiApiClient.httpGet(rssUrl, emptyMap()) ?: return null
        val items = xml.split("<item>").drop(1).take(8)
        val cutoffMs = System.currentTimeMillis() - maxAgeHours * 3600L * 1000L

        for (item in items) {
            val title = extractTag(item, "title") ?: continue
            val rawLink = extractTag(item, "link") ?: continue
            val pubStr = extractTag(item, "pubDate") ?: continue
            val directUrl = extractDirectHttpsUrl(rawLink) ?: continue
            if (blockedDomains.any { directUrl.lowercase(Locale.US).contains(it) }) continue

            val pubMs = parseRssDate(pubStr) ?: continue
            if (pubMs < cutoffMs) continue

            val html = DelphiApiClient.httpGet(directUrl, emptyMap()) ?: continue
            val text = html.replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (text.length < 350) continue
            val lower = text.lowercase(Locale.US)
            if (lower.contains("subscribe to continue reading") || lower.contains("access denied")) continue

            val entities = extractEntities(market.question)
            val matched = entities.filter { lower.contains(it.lowercase(Locale.US)) }
            if (matched.size < 2) continue

            val pubIso = toIsoUtc(pubMs)
            val dir = inferDirection(market.question, "$title $text")
            return buildFinding(
                market, "VERIFIED_NEWS", dir, if (dir == "YES") 0.74 else 0.26, false,
                "$pubIso: $title ($directUrl).",
                "Verified breaking report matching ${matched.joinToString(", ")} published at $pubIso.",
                directUrl
            )
        }
        return null
    }

    private fun buildFinding(
        market: CompetitionMarket,
        sourceType: String,
        direction: String,
        probTo: Double,
        deterministic: Boolean,
        factBullet: String,
        mechanism: String,
        url: String
    ): EvidenceFinding {
        val note = "DIRECTION: $direction | IMPLIED PROBABILITY SHIFT: ${(market.yesPrice * 100).toInt()}.0% -> ${(probTo * 100).toInt()}.0%\n\n" +
            "PRIMARY DATED FACTS:\n- $factBullet\n\n" +
            "CAUSAL RESOLUTION MECHANISM:\n$mechanism"
        val md = "# $sourceType Evidence Extract\n\n- **Market**: ${market.marketId}\n- **Direction**: $direction\n- **Fact**: $factBullet\n- **Source**: $url\n"
        return EvidenceFinding(
            marketId = market.marketId,
            sourceType = sourceType,
            direction = direction,
            impliedFrom = market.yesPrice,
            impliedTo = probTo,
            isDeterministic = deterministic,
            note = note,
            primaryUrl = url,
            markdownContent = md
        )
    }

    private fun extractDirectHttpsUrl(rawLink: String): String? {
        return try {
            val u = URL(rawLink)
            if (u.host.contains("bing.com")) {
                val q = u.query ?: return null
                val param = q.split("&").firstOrNull { it.startsWith("url=") } ?: return null
                val decoded = URLDecoder.decode(param.removePrefix("url="), "UTF-8")
                if (decoded.startsWith("https://")) decoded else null
            } else if (rawLink.startsWith("https://")) rawLink else null
        } catch (_: Exception) {
            null
        }
    }

    private fun extractTag(xml: String, tag: String): String? {
        val m = Regex("<$tag>([\\s\\S]*?)</$tag>", RegexOption.IGNORE_CASE).find(xml) ?: return null
        return m.groupValues[1]
            .replace("<![CDATA[", "")
            .replace("]]>", "")
            .replace("&amp;", "&")
            .trim()
    }

    private fun parseRssDate(raw: String): Long? {
        val formats = listOf("EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss z")
        for (fmt in formats) {
            try {
                return SimpleDateFormat(fmt, Locale.US).parse(raw)?.time
            } catch (_: Exception) {}
        }
        return null
    }

    private fun toIsoUtc(ms: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(java.util.Date(ms))
    }

    private fun buildQuery(question: String): String {
        val stop = setOf("will", "the", "and", "for", "per", "its", "on", "by", "at", "or", "of", "in")
        return question.replace(Regex("[^a-zA-Z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length > 2 && !stop.contains(it.lowercase(Locale.US)) }
            .take(6)
            .joinToString(" ")
    }

    private fun extractEntities(question: String): List<String> {
        val stop = setOf("will", "the", "and", "for", "per", "its", "from", "with", "that", "this", "have", "more", "than", "least", "after", "2026", "2027", "utc")
        return question.replace(Regex("[^a-zA-Z0-9.\\-\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && !stop.contains(it.lowercase(Locale.US)) }
            .distinct()
    }

    private fun inferDirection(question: String, text: String): String {
        val l = text.lowercase(Locale.US)
        val neg = l.contains("reject") || l.contains("fail") || l.contains("delay") || l.contains("cancel") || l.contains("miss")
        return if (neg) "NO" else "YES"
    }
}

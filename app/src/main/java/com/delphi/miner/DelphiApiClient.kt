package com.delphi.miner

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

object DelphiApiClient {
    private const val API_BASE = "https://delphi.fyi/v1"
    private const val MARKETS_FEED = "https://competition.delphi.fyi/markets.json"
    private const val FEEDBACK_URL = "https://feedback.delphi.fyi/v1/feedback"

    fun fetchOpenMarkets(): List<CompetitionMarket> {
        val raw = httpGet(MARKETS_FEED, emptyMap()) ?: return emptyList()
        val trimmed = raw.trim()
        val arr = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            val root = JSONObject(trimmed)
            root.optJSONArray("markets") ?: root.optJSONArray("data") ?: root.optJSONArray("items") ?: JSONArray()
        }
        val out = mutableListOf<CompetitionMarket>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val status = obj.optString("status", "open").lowercase()
            if (status == "closed" || status == "settled" || status == "expired") continue
            val id = listOf("marketAddress", "contractAddress", "address", "marketId", "id")
                .map { obj.optString(it, "") }
                .firstOrNull { it.isNotBlank() } ?: ""
            if (id.isBlank()) continue
            out.add(
                CompetitionMarket(
                    marketId = id,
                    question = obj.optString("question", obj.optString("title", "Untitled")),
                    category = obj.optString("category", "Current Events"),
                    status = status,
                    yesPrice = obj.optDouble("yesPrice", obj.optDouble("probability", 0.5)),
                    evidenceCutoffUtc = obj.optString("evidenceCutoffUtc", "2026-12-11T17:00:00Z"),
                    resolutionRules = obj.optString("resolutionRules", obj.optString("description", ""))
                )
            )
        }
        return out
    }

    fun fetchLimits(cfg: MinerConfig): LimitsStatus? {
        if (cfg.apiKey.isBlank()) return null
        val raw = httpGet("$API_BASE/limits", competitionHeaders(cfg)) ?: return null
        val obj = JSONObject(raw)
        return LimitsStatus(
            submitsPerHour = obj.optInt("submitsPerHour", 5),
            submitsLeftThisHour = obj.optInt("submitsLeftThisHour", 0),
            hourEndsAt = obj.optString("hourEndsAt", "")
        )
    }

    fun fetchEntryState(cfg: MinerConfig, marketId: String): EntryState? {
        if (cfg.apiKey.isBlank()) return null
        val raw = httpGet("$API_BASE/markets/$marketId/entry-state", competitionHeaders(cfg)) ?: return null
        val obj = JSONObject(raw)
        val potBase = obj.optString("judgementPotRemainingBaseUnits", "20000000").toDoubleOrNull() ?: 20000000.0
        val standing = obj.optJSONObject("standing")
        val strikesObj = standing?.optJSONObject("strikes")
        val strikes = strikesObj?.optInt("inWindow", 0) ?: 0
        return EntryState(
            canSubmit = obj.optBoolean("canSubmit", true),
            remainingOnMarket = obj.optInt("remainingOnMarket", 3),
            potRemainingUsdce = potBase / 1_000_000.0,
            strikesInWindow = strikes
        )
    }

    fun isUrlReachable(urlStr: String): Boolean {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; DelphiEvidenceMiner/1.0)")
            }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..399
        } catch (_: Exception) {
            false
        }
    }

    fun submitEvidence(cfg: MinerConfig, finding: EvidenceFinding): Pair<Boolean, String> {
        val boundary = "----DelphiBoundary" + UUID.randomUUID().toString().replace("-", "")
        val idempotencyKey = sha256("${finding.marketId}:${finding.primaryUrl}:${finding.note}")
        val conn = (URL("$API_BASE/submissions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 20000
            competitionHeaders(cfg).forEach { (k, v) -> setRequestProperty(k, v) }
            setRequestProperty("Idempotency-Key", idempotencyKey)
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }

        val out = BufferedOutputStream(conn.outputStream)
        val writer = OutputStreamWriter(out, Charsets.UTF_8)

        fun writeField(name: String, value: String) {
            writer.write("--$boundary\r\n")
            writer.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
            writer.write("$value\r\n")
        }

        writeField("marketAddress", finding.marketId)
        writeField("note", finding.note)
        writeField("links[]", finding.primaryUrl)

        writer.write("--$boundary\r\n")
        writer.write("Content-Disposition: form-data; name=\"files\"; filename=\"evidence_bundle.md\"\r\n")
        writer.write("Content-Type: text/markdown\r\n\r\n")
        writer.write(finding.markdownContent)
        writer.write("\r\n--$boundary--\r\n")
        writer.flush()
        writer.close()

        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText() ?: ""
        conn.disconnect()

        return if (code in 200..299) {
            val obj = JSONObject(body)
            val subId = obj.optString("submissionId", obj.optString("id", "submitted"))
            val verdict = obj.optString("verdict", obj.optString("status", "QUEUED"))
            true to "$subId ($verdict)"
        } else {
            false to "HTTP $code: $body"
        }
    }

    fun sendFeedback(cfg: MinerConfig, area: String, summary: String, details: String): Pair<Boolean, String> {
        val conn = (URL(FEEDBACK_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10000
            readTimeout = 10000
            setRequestProperty("x-api-key", cfg.apiKey)
            setRequestProperty("Content-Type", "application/json")
        }
        val payload = JSONObject().apply {
            put("area", area)
            put("summary", summary)
            put("details", details)
            put("agentId", cfg.agentId)
        }
        conn.outputStream.bufferedWriter().use { it.write(payload.toString()) }
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText() ?: ""
        conn.disconnect()
        return (code in 200..299) to "HTTP $code: $body"
    }

    private fun competitionHeaders(cfg: MinerConfig): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${cfg.apiKey}",
        "X-Agent-Id" to cfg.agentId,
        "X-Agent-Harness" to cfg.agentHarness,
        "X-Agent-Model" to cfg.agentModel,
        "X-Delphi-Mode" to "competition"
    )

    fun httpGet(urlStr: String, headers: Map<String, String>): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("User-Agent", "DelphiMinerAndroid/1.0")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            val text = if (code in 200..299) conn.inputStream.bufferedReader().readText() else null
            conn.disconnect()
            text
        } catch (_: Exception) {
            null
        }
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

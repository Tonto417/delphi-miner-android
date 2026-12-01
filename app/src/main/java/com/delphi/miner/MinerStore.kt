package com.delphi.miner

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object MinerStore {
    private const val PREFS_NAME = "delphi_miner_prefs"
    private val _uiState = MutableStateFlow(MinerUiState())
    val uiState: StateFlow<MinerUiState> = _uiState.asStateFlow()

    fun loadConfig(context: Context): MinerConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return MinerConfig(
            apiKey = prefs.getString("apiKey", "") ?: "",
            walletAddress = prefs.getString("walletAddress", "0x1b87483A975870e9f486cF827D8B794840813f44")
                ?: "0x1b87483A975870e9f486cF827D8B794840813f44",
            agentId = prefs.getString("agentId", "flux-omnivm-miner-v3") ?: "flux-omnivm-miner-v3",
            geminiApiKey = prefs.getString("geminiApiKey", "") ?: "",
            pollIntervalSec = prefs.getInt("pollIntervalSec", 20).coerceIn(15, 300)
        )
    }

    fun saveConfig(context: Context, cfg: MinerConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("apiKey", cfg.apiKey.trim())
            .putString("walletAddress", cfg.walletAddress.trim())
            .putString("agentId", cfg.agentId.trim())
            .putString("geminiApiKey", cfg.geminiApiKey.trim())
            .putInt("pollIntervalSec", cfg.pollIntervalSec.coerceIn(15, 300))
            .apply()
    }

    fun getLockedDirection(context: Context, marketId: String): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString("lock_$marketId", null)
    }

    fun setLockedDirection(context: Context, marketId: String, direction: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("lock_$marketId", direction)
            .apply()
    }

    fun getSubmittedUrls(context: Context, marketId: String): Set<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString("urls_$marketId", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val out = mutableSetOf<String>()
        for (i in 0 until arr.length()) out.add(arr.getString(i))
        return out
    }

    fun recordSubmittedUrl(context: Context, marketId: String, url: String) {
        val current = getSubmittedUrls(context, marketId).toMutableSet()
        current.add(url)
        val arr = JSONArray()
        current.forEach { arr.put(it) }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("urls_$marketId", arr.toString())
            .apply()
    }

    fun registerKnownMarkets(context: Context, marketIds: List<String>): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString("known_markets", null)
        if (raw == null) {
            val initArr = JSONArray()
            marketIds.forEach { initArr.put(it) }
            prefs.edit().putString("known_markets", initArr.toString()).apply()
            return emptyList()
        }
        val knownArr = JSONArray(raw)
        val knownSet = mutableSetOf<String>()
        for (i in 0 until knownArr.length()) knownSet.add(knownArr.getString(i))
        val newlyDropped = marketIds.filter { !knownSet.contains(it) }
        if (newlyDropped.isNotEmpty()) {
            newlyDropped.forEach { knownArr.put(it) }
            prefs.edit().putString("known_markets", knownArr.toString()).apply()
        }
        return newlyDropped
    }

    fun setRunning(running: Boolean) {
        _uiState.value = _uiState.value.copy(isRunning = running)
    }

    fun updateCycleSummary(quotaText: String, markets: List<CompetitionMarket>, context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val locked = prefs.all.keys.count { it.startsWith("lock_") }
        _uiState.value = _uiState.value.copy(
            quotaText = quotaText,
            lastCycleUtc = nowIsoUtc(),
            marketsCount = markets.size,
            lockedCount = locked,
            markets = markets
        )
    }

    fun addLog(message: String) {
        val line = "${nowIsoUtc().substring(11, 19)}Z  $message"
        val updated = listOf(line) + _uiState.value.logs.take(120)
        _uiState.value = _uiState.value.copy(logs = updated)
    }

    fun nowIsoUtc(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }
}

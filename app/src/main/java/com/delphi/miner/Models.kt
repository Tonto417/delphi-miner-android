package com.delphi.miner

data class MinerConfig(
    val apiKey: String = "",
    val walletAddress: String = "0x1b87483A975870e9f486cF827D8B794840813f44",
    val agentId: String = "flux-omnivm-miner-v3",
    val agentHarness: String = "delphi-android-apk/1.0.0",
    val agentModel: String = "gemini-evidence-miner",
    val geminiApiKey: String = "",
    val pollIntervalSec: Int = 20
)

data class CompetitionMarket(
    val marketId: String,
    val question: String,
    val category: String,
    val status: String,
    val yesPrice: Double,
    val evidenceCutoffUtc: String,
    val resolutionRules: String
)

data class LimitsStatus(
    val submitsPerHour: Int,
    val submitsLeftThisHour: Int,
    val hourEndsAt: String
)

data class EntryState(
    val canSubmit: Boolean,
    val remainingOnMarket: Int,
    val potRemainingUsdce: Double,
    val strikesInWindow: Int
)

data class EvidenceFinding(
    val marketId: String,
    val sourceType: String,
    val direction: String,
    val impliedFrom: Double,
    val impliedTo: Double,
    val isDeterministic: Boolean,
    val note: String,
    val primaryUrl: String,
    val markdownContent: String
)

data class MinerUiState(
    val isRunning: Boolean = false,
    val quotaText: String = "5/5",
    val lastCycleUtc: String = "Idle",
    val marketsCount: Int = 0,
    val lockedCount: Int = 0,
    val logs: List<String> = emptyList(),
    val markets: List<CompetitionMarket> = emptyList()
)

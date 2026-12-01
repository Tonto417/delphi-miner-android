package com.delphi.miner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    DelphiMinerApp()
                }
            }
        }
    }
}

@Composable
fun DelphiMinerApp() {
    val context = LocalContext.current
    val uiState by MinerStore.uiState.collectAsState()
    var tabIndex by remember { mutableIntStateOf(0) }
    val tabs = listOf("Dashboard", "Markets", "Logs", "Settings")

    Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
        Text("Delphi Agent Arena Miner", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(8.dp))
        TabRow(selectedTabIndex = tabIndex) {
            tabs.forEachIndexed { idx, title ->
                Tab(selected = tabIndex == idx, onClick = { tabIndex = idx }, text = { Text(title) })
            }
        }
        Spacer(modifier = Modifier.height(12.dp))

        when (tabIndex) {
            0 -> DashboardTab(uiState, onStart = {
                ContextCompat.startForegroundService(context, Intent(context, MinerForegroundService::class.java))
            }, onStop = {
                context.startService(Intent(context, MinerForegroundService::class.java).apply { action = "STOP" })
            })
            1 -> MarketsTab(uiState.markets)
            2 -> LogsTab(uiState.logs)
            3 -> SettingsTab()
        }
    }
}

@Composable
fun DashboardTab(state: MinerUiState, onStart: () -> Unit, onStop: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (state.isRunning) "STATUS: RUNNING (20s Autopilot)" else "STATUS: STOPPED",
                    color = if (state.isRunning) Color(0xFF4CAF50) else Color(0xFFFF9800),
                    fontWeight = FontWeight.Bold
                )
                Text("Hourly Quota: ${state.quotaText}")
                Text("Open Markets: ${state.marketsCount} | Locked: ${state.lockedCount}")
                Text("Last Cycle: ${state.lastCycleUtc}")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = onStart, enabled = !state.isRunning, modifier = Modifier.weight(1f)) {
                Text("Start Miner")
            }
            OutlinedButton(onClick = onStop, enabled = state.isRunning, modifier = Modifier.weight(1f)) {
                Text("Stop")
            }
        }
    }
}

@Composable
fun MarketsTab(markets: List<CompetitionMarket>) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(markets) { m ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(m.question, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("${m.category} | YES: ${(m.yesPrice * 100).toInt()}% | ${m.marketId.take(12)}...", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
fun LogsTab(logs: List<String>) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(logs) { line ->
            Text(line, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun SettingsTab() {
    val context = LocalContext.current
    val initial = remember { MinerStore.loadConfig(context) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var wallet by remember { mutableStateOf(initial.walletAddress) }
    var agentId by remember { mutableStateOf(initial.agentId) }
    var interval by remember { mutableStateOf(initial.pollIntervalSec.toString()) }
    var savedMsg by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text("Delphi API Access Key") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = wallet,
            onValueChange = { wallet = it },
            label = { Text("Wallet Address") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = agentId,
            onValueChange = { agentId = it },
            label = { Text("Agent ID") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = interval,
            onValueChange = { interval = it },
            label = { Text("Poll Interval (seconds)") },
            modifier = Modifier.fillMaxWidth()
        )
        Button(onClick = {
            MinerStore.saveConfig(
                context,
                initial.copy(
                    apiKey = apiKey,
                    walletAddress = wallet,
                    agentId = agentId,
                    pollIntervalSec = interval.toIntOrNull() ?: 20
                )
            )
            savedMsg = "Saved!"
        }, modifier = Modifier.fillMaxWidth()) {
            Text("Save Settings")
        }
        if (savedMsg.isNotEmpty()) Text(savedMsg, color = Color(0xFF4CAF50))
    }
}

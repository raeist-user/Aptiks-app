package com.aptiks.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

val Accent = Color(0xFFE2B714)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, onPrimary = Color.Black, background = Color(0xFF171717), surface = Color(0xFF252525))) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding().padding(16.dp)) { App(viewModel()) }
                }
            }
        }
    }
}

@Composable
fun App(vm: AppModel) {
    when {
        vm.token == null -> SignIn(vm)
        vm.match != null -> MatchScreen(vm, vm.match!!)
        else -> Home(vm)
    }
}

@Composable
fun SignIn(vm: AppModel) {
    var register by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var accept by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        Text("Aptiks", style = MaterialTheme.typography.displaySmall, color = Accent)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(if (register) "Username" else "Email or username") })
        if (register) OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Email") })
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Password") }, visualTransformation = PasswordVisualTransformation())
        if (register) Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(accept, { accept = it })
            Text("I am at least 13 and agree to the Terms and Privacy Policy")
        }
        Button({ vm.signIn(register, name.trim(), email.trim(), password, accept) }, Modifier.fillMaxWidth(), enabled = !vm.busy) {
            Text(if (vm.busy) "Please wait…" else if (register) "Create account" else "Log in")
        }
        TextButton({ register = !register; vm.error = "" }) { Text(if (register) "I already have an account" else "Create an account") }
        Text(vm.error, color = MaterialTheme.colorScheme.error)
    }
}

private val games = listOf(
    "random" to "Quick match", "mathduel" to "Math Duel", "wpmduel" to "Typing: paragraph", "sentence" to "Typing: 10 sentences",
    "wordchain" to "Word Chain", "spellthemost" to "Spell the Most", "guesscountry" to "Guess the Country", "wikirace" to "Wiki Race",
)

@Composable
fun Home(vm: AppModel) {
    var ranks by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val u = vm.user
        Text(u?.optString("displayName") ?: "Aptiks", style = MaterialTheme.typography.headlineMedium, color = Accent)
        if (u != null) Text("Rating ${u.optInt("rating")} · ${u.optInt("wins")}W ${u.optInt("losses")}L ${u.optInt("draws")}D")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({ ranks = false }) { Text("Play") }
            TextButton({ ranks = true; vm.loadLeaders() }) { Text("Ranks") }
            TextButton({ vm.logout() }) { Text("Log out") }
        }
        if (!vm.online) {
            Text("Connecting… the server can take a minute to wake up.")
            TextButton({ vm.reconnect() }) { Text("Retry now") }
        }
        if (vm.error.isNotEmpty()) Text(vm.error, color = MaterialTheme.colorScheme.error)
        if (vm.queued) {
            BackHandler { vm.cancelQueue() }
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Finding an opponent…")
            OutlinedButton({ vm.cancelQueue() }) { Text("Cancel") }
        } else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ranks) {
                BackHandlerItem { ranks = false }
                itemsIndexed(vm.leaders) { i, p -> Text("${i + 1}.  ${p.name}  —  ${p.rating}") }
            } else itemsIndexed(games) { _, (id, label) ->
                Button({ if (id == "sentence") vm.join("wpmduel", "sentence") else vm.join(id) }, Modifier.fillMaxWidth(), enabled = vm.online) { Text(label) }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.BackHandlerItem(back: () -> Unit) = item { BackHandler(onBack = back) }

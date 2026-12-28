package com.aptiks.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import kotlinx.coroutines.delay

@Composable
fun MatchScreen(vm: AppModel, m: Match) {
    var confirm by remember { mutableStateOf(false) }
    BackHandler { if (m.result != null) vm.leaveMatch() else confirm = true }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Leave this match?") },
        confirmButton = { TextButton({ confirm = false; vm.leaveMatch() }) { Text("Leave") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Stay") } },
    )

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(200) } }
    val left = ((m.deadline - now - vm.clockOffset) / 1000).coerceAtLeast(0)

    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(8.dp)) {
        m.players.forEach { p ->
            Text("${if (p.id == vm.myId) "You" else p.name} (${p.rating})  ·  ${m.values[p.id] ?: if (m.gameId == "wordchain") 3 else 0}${unit(m)}")
        }
        if (m.result != null) Results(vm, m) else {
            if (m.deadline > 0) Text("${left}s", color = Accent, style = MaterialTheme.typography.titleLarge)
            Text(m.note)
            when (m.gameId) {
                "mathduel" -> MathGame(vm, m, locked = now + vm.clockOffset < m.lockedUntil)
                "wordchain" -> WordGame(vm, m)
                "spellthemost" -> {
                    Text(m.init.optString("category"), style = MaterialTheme.typography.headlineSmall)
                    Entry("Name one", clearKey = 0) { vm.act("submit", it) }
                }
                "guesscountry" -> CountryGame(vm, m)
                "wpmduel" -> TypingGame(vm, m)
                "wikirace" -> WikiGame(vm, m)
            }
        }
    }
}

private fun unit(m: Match) = when (m.gameId) {
    "wordchain" -> " ♥"
    "wikirace" -> " clicks"
    "wpmduel" -> if (m.init.optString("mode") == "sentence") "/10" else "%"
    else -> " pts"
}

/** A one-line answer box that clears itself after sending. */
@Composable
private fun Entry(label: String, clearKey: Any, number: Boolean = false, enabled: Boolean = true, onTyping: (String) -> Unit = {}, onSend: (String) -> Unit) {
    var text by remember(clearKey) { mutableStateOf("") }
    val send = { if (enabled && text.isNotBlank()) { onSend(text.trim()); text = "" } }
    OutlinedTextField(
        text, { text = it; onTyping(it) }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Phone else KeyboardType.Text, imeAction = ImeAction.Send, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onSend = { send() }),
    )
    Button({ send() }, enabled = enabled) { Text("Send") }
}

@Composable
private fun MathGame(vm: AppModel, m: Match, locked: Boolean) {
    if (m.question < 0) return
    Text("Question ${m.question + 1} of ${m.init.optInt("total")}")
    Text(m.prompt, style = MaterialTheme.typography.headlineMedium)
    Entry("Answer", clearKey = m.question, number = true, enabled = !locked, onTyping = { vm.act("answer", it, live = true) }) { vm.act("answer", it) }
}

@Composable
private fun WordGame(vm: AppModel, m: Match) {
    if (m.prompt.isEmpty()) return
    val mine = m.turnId == vm.myId
    Text("Starts with ${m.prompt}", style = MaterialTheme.typography.headlineMedium)
    Text(if (mine) "Your turn" else "Wait for your turn")
    Entry("Word", clearKey = m.turnId, enabled = mine) { vm.act("word", it) }
}

@Composable
private fun ColumnScope.CountryGame(vm: AppModel, m: Match) {
    val context = LocalContext.current
    val loader = remember { ImageLoader.Builder(context).components { add(SvgDecoder.Factory()) }.build() }
    m.code?.let {
        AsyncImage("${BuildConfig.SERVER_URL}/api/maps/country/$it.svg", "Country to guess", loader, Modifier.fillMaxWidth().weight(1f, fill = false))
        Entry("Country name", clearKey = it) { guess -> vm.act("guess", guess) }
        TextButton({ vm.act("skip") }) { Text("Skip") }
    }
}

@Composable
private fun TypingGame(vm: AppModel, m: Match) {
    val sentenceMode = m.init.optString("mode") == "sentence"
    val target = if (sentenceMode) m.sentence else m.init.optString("text")
    var text by remember(target) { mutableStateOf("") }
    var sent by remember(target) { mutableLongStateOf(0L) }
    val correct = text.commonPrefixWith(target).length
    Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        Text(buildAnnotatedString {
            withStyle(SpanStyle(color = Accent)) { append(target.take(correct)) }
            append(target.drop(correct))
        }, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Start)
        OutlinedTextField(
            text,
            { new ->
                if (new.length - text.length > 20) return@OutlinedTextField // no pasting
                text = new
                val time = System.currentTimeMillis()
                if (time - sent > 200 || new == target) { sent = time; vm.act("progress", new) }
                if (sentenceMode && new.trim() == target) vm.act("submit", new)
            },
            Modifier.fillMaxWidth(), enabled = m.deadline > 0,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        )
    }
}

@Composable
private fun ColumnScope.WikiGame(vm: AppModel, m: Match) {
    var filter by remember(m.page) { mutableStateOf("") }
    Text("Target: ${m.init.optString("target")}", color = Accent)
    Text(m.page.ifEmpty { "Start: ${m.init.optString("start")}" }, style = MaterialTheme.typography.headlineSmall)
    OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), label = { Text("Filter links") }, singleLine = true)
    TextButton({ vm.act("reload") }) { Text("Reload page") }
    LazyColumn(Modifier.weight(1f)) {
        items(m.links.filter { it.contains(filter, ignoreCase = true) }) { link ->
            TextButton({ vm.act("navigate", link) }) { Text(link) }
        }
    }
}

@Composable
private fun Results(vm: AppModel, m: Match) {
    val r = m.result ?: return
    val rankings = r.getJSONArray("rankings")
    val rows = (0 until rankings.length()).map { rankings.getJSONObject(it) }
    val mine = rows.firstOrNull { it.getString("id") == vm.myId }
    val tied = mine != null && rows.count { it.getInt("rank") == mine.getInt("rank") } > 1
    val delta = r.getJSONObject("deltas").optInt(vm.myId)
    Text(if (tied) "Draw" else if (mine?.getInt("rank") == 1) "You won!" else "You lost", style = MaterialTheme.typography.displaySmall, color = Accent)
    Text("Rating ${if (delta >= 0) "+" else ""}$delta")
    Text(m.note)
    Button({ vm.rematch() }) { Text("Rematch") }
    OutlinedButton({ vm.leaveMatch() }) { Text("Home") }
}

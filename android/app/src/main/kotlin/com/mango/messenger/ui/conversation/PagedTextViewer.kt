package com.mango.messenger.ui.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.File

@Composable
internal fun PagedTextViewer(file: File, id: String) {
    var position by rememberSaveable(id) { mutableLongStateOf(0L) }
    var history by rememberSaveable(id) { mutableStateOf(arrayListOf<Long>()) }
    var query by rememberSaveable(id) { mutableStateOf("") }
    var fontSize by rememberSaveable(id) { mutableFloatStateOf(16f) }
    var page by remember(id) { mutableStateOf<TextPage?>(null) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var searching by remember(id) { mutableStateOf(false) }
    var searchJob by remember(id) { mutableStateOf<Job?>(null) }
    var searchGeneration by remember(id) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    LaunchedEffect(file, position) {
        page = null; error = null
        try {
            page = withContext(Dispatchers.IO) { val job = currentCoroutineContext(); readTextPage(file, position, checkActive = { job.ensureActive() }) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "Не удалось прочитать текст. Можно сохранить оригинал или открыть в другом приложении." }
    }
    fun move(target: Long, record: Boolean = true) {
        searchGeneration++; searchJob?.cancel(); searching = false
        if (record && target != position) history = ArrayList((history + position).takeLast(200))
        position = target; scope.launch { scroll.scrollTo(0) }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.padding(12.dp)) {
            OutlinedTextField(query, onValueChange = { searchGeneration++; searchJob?.cancel(); searching = false; query = it.take(512) }, label = { Text("Поиск в файле") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = query.isNotEmpty() && !searching, onClick = {
                    searching = true; error = null
                    val generation = ++searchGeneration
                    searchJob = scope.launch {
                        try {
                            val found = withContext(Dispatchers.IO) { val job = currentCoroutineContext(); findTextMatch(file, query, position + if (page?.text?.startsWith(query, true) == true) 1 else 0, checkActive = { job.ensureActive() }) }
                            if (found == null) error = "Дальше совпадений нет" else { history = ArrayList((history + position).takeLast(200)); position = found; scroll.scrollTo(0) }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = "Поиск недоступен для этого файла" }
                        finally { if (generation == searchGeneration) searching = false }
                    }
                }) { Text(if (searching) "Поиск…" else "Найти дальше") }
                TextButton(onClick = { history = arrayListOf(); move(0, record = false) }) { Text("В начало") }
                TextButton(onClick = { fontSize = (fontSize - 2).coerceAtLeast(12f) }) { Text("A−") }
                TextButton(onClick = { fontSize = (fontSize + 2).coerceAtMost(28f) }) { Text("A+") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (page == null && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
                SelectionContainer { Text(page?.text?.ifEmpty { "Файл пуст" }.orEmpty(), fontSize = fontSize.sp) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(enabled = history.isNotEmpty(), onClick = { val previous = history.last(); history = ArrayList(history.dropLast(1)); move(previous, record = false) }) { Text("Назад") }
                Text("Символ ${position + 1}", style = MaterialTheme.typography.labelSmall)
                TextButton(enabled = page?.hasMore == true, onClick = { page?.let { move(it.next) } }) { Text("Далее") }
            }
        }
    }
}

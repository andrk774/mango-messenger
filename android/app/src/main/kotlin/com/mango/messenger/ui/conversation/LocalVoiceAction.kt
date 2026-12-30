package com.mango.messenger.ui.conversation

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// No rememberSaveable, transcript cache, clipboard or remote fallback.
@Composable
internal fun LocalVoiceAction(
    identity: String,
    authorize: suspend () -> Unit = {},
    load: suspend () -> ByteArray,
) {
    key(identity) {
        val context = LocalContext.current.applicationContext
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val scope = rememberCoroutineScope()
        var job by remember { mutableStateOf<Job?>(null) }
        var status by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf(false) }
        var text by remember { mutableStateOf<String?>(null) }
        var error by remember { mutableStateOf<String?>(null) }

        fun hide() {
            job?.cancel()
            text = null
            error = null
            confirm = false
        }
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) hide()
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer); hide() }
        }

        fun start(download: Boolean) {
            if (job != null) return
            error = null
            job = scope.launch {
                var failure = "Не удалось проверить доступ к записи."
                try {
                    status = "Проверяем доступ"
                    authorize()
                    status = if (download) "Загружаем модель" else "Проверяем модель"
                    failure = "Не удалось проверить или загрузить модель. Проверьте сеть и свободное место."
                    if (!RussianSpeech.prepare(context, download)) {
                        confirm = true
                        return@launch
                    }
                    status = "Получаем запись"
                    failure = "Не удалось получить голосовое сообщение."
                    if (download) authorize()
                    val data = load()
                    status = "Распознаём на устройстве"
                    failure = "Не удалось распознать запись. Проверьте формат и длительность до пяти минут."
                    val result = RussianSpeech.recognize(context, data)
                    authorize()
                    currentCoroutineContext().ensureActive()
                    text = result
                } catch (e: CancellationException) { throw e }
                catch (e: LocalSpeechFailure) { currentCoroutineContext().ensureActive(); error = e.notice }
                catch (_: LinkageError) { currentCoroutineContext().ensureActive(); error = "Распознавание недоступно на этом устройстве." }
                catch (_: Exception) { currentCoroutineContext().ensureActive(); error = failure }
                finally { job = null }
            }
        }

        TextButton(onClick = { if (job != null || text != null) hide() else start(false) }) {
            Text(when {
                job != null -> "$status · Отмена"
                text != null -> "Скрыть текст"
                else -> "Расшифровать на устройстве"
            }, style = MaterialTheme.typography.labelMedium)
        }
        if (confirm) {
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("Скачать русскую модель?") },
                text = { Text("Для распознавания потребуется 29 МБ. Файлы Vosk загрузятся с Hugging Face. Запись и текст останутся на устройстве.") },
                confirmButton = { TextButton(onClick = { confirm = false; start(true) }) { Text("Скачать") } },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } },
            )
        }
        text?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

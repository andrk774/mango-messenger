package com.mango.messenger.ui.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.canhub.cropper.CropImageView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun AvatarCropDialog(source: Uri, onCancel: () -> Unit, onSave: (ByteArray) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val crop = remember(source) { CropImageView(context).apply { setAspectRatio(1, 1) } }
    var ready by remember(source) { mutableStateOf(false) }
    var saving by remember(source) { mutableStateOf(false) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    val folder = remember(source) { File(context.cacheDir, "crop-" + java.util.UUID.randomUUID()) }
    val input = remember(folder) { File(folder, "source") }
    val output = remember(folder) { File(folder, "avatar.png") }
    DisposableEffect(crop) {
        crop.setOnSetImageUriCompleteListener { _, _, failure ->
            ready = failure == null
            if (!ready) error = "Не удалось прочитать фото."
        }
        crop.setOnCropImageCompleteListener { _, result ->
            scope.launch {
                try {
                    check(result.error == null)
                    val bytes = withContext(Dispatchers.IO) { output.inputStream().use { it.readBytesLimited() } }
                    onSave(bytes)
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { saving = false; error = "Не удалось обрезать фото." }
            }
        }
        onDispose {
            crop.setOnSetImageUriCompleteListener(null)
            crop.setOnCropImageCompleteListener(null)
            crop.clearImage()
            input.delete()
            output.delete()
            folder.delete()
        }
    }
    LaunchedEffect(source) {
        try {
            withContext(Dispatchers.IO) {
                require(source.scheme == "content")
                val bytes = checkNotNull(context.contentResolver.openInputStream(source)).use { it.readBytesLimited() }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 100_000_000)
                check(folder.mkdir())
                input.writeBytes(bytes)
            }
            crop.setImageUriAsync(Uri.fromFile(input))
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { error = "Выберите доступное изображение до 10 МБ и 100 Мп." }
    }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Фото профиля", style = MaterialTheme.typography.titleLarge)
                Text("Перемещайте рамку и меняйте масштаб двумя пальцами.")
                AndroidView(factory = { crop }, modifier = Modifier.fillMaxWidth().weight(1f))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onCancel) { Text("Отмена") }
                    TextButton(enabled = ready && !saving, onClick = { crop.rotateImage(90) }) { Text("Повернуть") }
                    Button(enabled = ready && !saving, onClick = {
                        saving = true
                        crop.croppedImageAsync(saveCompressFormat = Bitmap.CompressFormat.PNG,
                            reqWidth = 512, reqHeight = 512, customOutputUri = Uri.fromFile(output))
                    }) { Text("Сохранить") }
                }
            }
        }
    }
}

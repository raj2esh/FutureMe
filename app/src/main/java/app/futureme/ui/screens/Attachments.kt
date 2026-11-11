package app.futureme.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import app.futureme.core.crypto.CryptoException
import app.futureme.domain.Attachment
import app.futureme.domain.AttachmentHealth
import app.futureme.domain.AttachmentType
import app.futureme.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private fun decodeSampled(bytes: ByteArray, target: Int): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    var sample = 1
    while (o.outWidth / (sample * 2) >= target && o.outHeight / (sample * 2) >= target) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

/** Shows a capsule's attachments. A damaged or missing file affects only its own tile, never the letter. */
@Composable
fun AttachmentSection(attachments: List<Attachment>, canRemove: Boolean, onRemove: (Attachment) -> Unit = {}) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }
    var viewer by remember { mutableStateOf<Attachment?>(null) }
    var playing by remember { mutableStateOf<Pair<String, MediaPlayer>?>(null) }
    DisposableEffect(Unit) { onDispose { playing?.second?.release(); container.attachments.clearViewCache() } }

    if (attachments.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(attachments, key = { it.id }) { a ->
                Box(Modifier.size(112.dp).clip(RoundedCornerShape(16.dp))) {
                    GlassCard(Modifier.fillMaxSize(), onClick = {
                        if (a.health != AttachmentHealth.OK) { message = "“${a.displayName}” can't be opened right now, but your letter is safe."; return@GlassCard }
                        when (a.type) {
                            AttachmentType.PHOTO, AttachmentType.VIDEO -> viewer = a
                            AttachmentType.AUDIO -> scope.launch {
                                playing?.second?.let { runCatching { it.stop() }; it.release() }
                                if (playing?.first == a.id) { playing = null; return@launch }
                                try {
                                    val f = container.attachments.decryptToCache(a)
                                    val mp = MediaPlayer().apply { setDataSource(f.absolutePath); prepare(); setOnCompletionListener { playing = null }; start() }
                                    playing = a.id to mp
                                } catch (e: Exception) { message = describeFailure(e) }
                            }
                            AttachmentType.DOCUMENT -> scope.launch {
                                try {
                                    val f = container.attachments.decryptToCache(a)
                                    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
                                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, a.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                                } catch (e: ActivityNotFoundException) { message = "No app on this phone can open this kind of document." }
                                catch (e: Exception) { message = describeFailure(e) }
                            }
                        }
                    }) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (a.type == AttachmentType.PHOTO && a.health == AttachmentHealth.OK) {
                                val bmp by produceState<Bitmap?>(null, a.id) {
                                    value = withContext(Dispatchers.IO) {
                                        runCatching { val out = ByteArrayOutputStream(); container.attachments.readTo(a, out); decodeSampled(out.toByteArray(), 256) }.getOrNull()
                                    }
                                }
                                bmp?.let { Image(it.asImageBitmap(), a.displayName, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } ?: CircularProgressIndicator(Modifier.size(24.dp))
                            } else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(when { a.health != AttachmentHealth.OK -> Icons.Default.Warning; a.type == AttachmentType.AUDIO -> if (playing?.first == a.id) Icons.Default.Clear else Icons.Default.PlayArrow; a.type == AttachmentType.VIDEO -> Icons.Default.PlayArrow; else -> Icons.Default.Info }, null)
                                    Text(a.displayName, maxLines = 2, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    if (canRemove) IconButton({ onRemove(a) }, Modifier.align(Alignment.TopEnd).size(32.dp)) { Icon(Icons.Default.Close, "Remove ${a.displayName}") }
                }
            }
        }
        message?.let { Muted(it, style = MaterialTheme.typography.labelMedium) }
    }

    viewer?.let { a ->
        Dialog(onDismiss = { viewer = null }) {
            if (a.type == AttachmentType.PHOTO) {
                val bmp by produceState<Bitmap?>(null, a.id) {
                    value = withContext(Dispatchers.IO) { runCatching { val out = ByteArrayOutputStream(); container.attachments.readTo(a, out); decodeSampled(out.toByteArray(), 1600) }.getOrNull() }
                }
                bmp?.let { Image(it.asImageBitmap(), a.displayName, Modifier.fillMaxWidth(), contentScale = ContentScale.Fit) } ?: LoadingBox()
            } else {
                val file by produceState<java.io.File?>(null, a.id) { value = runCatching { container.attachments.decryptToCache(a) }.getOrNull() }
                file?.let { f ->
                    AndroidView({ ctx -> VideoView(ctx).apply { setVideoPath(f.absolutePath); setMediaController(MediaController(ctx).also { it.setAnchorView(this) }); setOnPreparedListener { start() } } }, Modifier.fillMaxWidth().height(320.dp))
                } ?: LoadingBox()
            }
        }
    }
}

@Composable
private fun Dialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) { Column(Modifier.padding(8.dp)) { content(); TextButton(onDismiss, Modifier.align(Alignment.End)) { Text("Close") } } }
    }
}

fun describeFailure(e: Exception): String = when (e) {
    is CryptoException -> friendlyCrypto(e.failure) + " The rest of your letter is unaffected."
    else -> "Couldn't open this attachment (${e.message ?: e.javaClass.simpleName}). The rest of your letter is unaffected."
}

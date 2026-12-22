package com.vish.statussaver

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = if (intent.action == Intent.ACTION_SEND)
            intent.getStringExtra(Intent.EXTRA_TEXT) else null
        setContent { MaterialTheme { App(shared) } }
    }
}

private const val STATUS_DOC =
    "content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fmedia%2Fcom.whatsapp%2FWhatsApp%2FMedia%2F.Statuses"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun App(shared: String? = null) {
    var showReels by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(shared != null) }
    if (showReels) ReelDialog(shared.orEmpty()) { showReels = false }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("p", Context.MODE_PRIVATE) }
    var treeUri by remember { mutableStateOf(prefs.getString("tree", null)?.let { Uri.parse(it) }) }
    var files by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }

    fun refresh() {
        val u = treeUri ?: return
        scope.launch {
            files = withContext(Dispatchers.IO) {
                DocumentFile.fromTreeUri(ctx, u)?.listFiles()
                    ?.filter { val t = it.type ?: ""; t.startsWith("image/") || t.startsWith("video/") }
                    ?.sortedByDescending { it.lastModified() } ?: emptyList()
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.edit().putString("tree", uri.toString()).apply()
            treeUri = uri
        }
    }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, treeUri) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) refresh() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    val pagerState = rememberPagerState(pageCount = { 2 })
    val tab = pagerState.currentPage
    val photos = files.filter { it.type?.startsWith("image/") == true }
    val videos = files.filter { it.type?.startsWith("video/") == true }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Status Saver") },
                actions = {
                    TextButton(onClick = { showReels = true }) { Text("Reels") }
                    TextButton(onClick = { refresh() }) { Text("Refresh") }
                    TextButton(onClick = { picker.launch(Uri.parse(STATUS_DOC)) }) { Text("Folder") }
                }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (treeUri != null) {
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { scope.launch { pagerState.animateScrollToPage(0) } },
                        text = { Text("Photos (${photos.size})") })
                    Tab(selected = tab == 1, onClick = { scope.launch { pagerState.animateScrollToPage(1) } },
                        text = { Text("Videos (${videos.size})") })
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (treeUri == null) {
                    Column(
                        Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("Tap below, then press \"Use this folder\" and Allow. Open WhatsApp and view some statuses first.")
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { picker.launch(Uri.parse(STATUS_DOC)) }) { Text("Select .Statuses folder") }
                    }
                } else {
                    HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                        val list = if (page == 0) photos else videos
                        Box(Modifier.fillMaxSize()) {
                            if (list.isEmpty()) {
                                Text(
                                    if (page == 0) "No photos found. View some statuses in WhatsApp, then Refresh."
                                    else "No videos found. View some statuses in WhatsApp, then Refresh.",
                                    Modifier.align(Alignment.Center).padding(24.dp)
                                )
                            } else {
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(2),
                                    contentPadding = PaddingValues(8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(list, key = { it.uri.toString() }) { f -> Tile(f) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Tile(f: DocumentFile) {
    val ctx = LocalContext.current
    val isVideo = f.type?.startsWith("video") == true
    val bmp by produceState<Bitmap?>(null, f.uri) { value = withContext(Dispatchers.IO) { loadThumb(ctx, f) } }

    Card {
        Column {
            Box(
                Modifier.fillMaxWidth().aspectRatio(0.75f).clickable {
                    try {
                        ctx.startActivity(
                            Intent(Intent.ACTION_VIEW).setDataAndType(f.uri, f.type)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        )
                    } catch (e: Exception) {
                        Toast.makeText(ctx, "No app to open this", Toast.LENGTH_SHORT).show()
                    }
                }
            ) {
                bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                if (isVideo) Text("▶ Video", Modifier.align(Alignment.BottomStart).padding(6.dp))
            }
            Button(
                onClick = {
                    val ok = saveFile(ctx, f)
                    Toast.makeText(ctx, if (ok) "Saved to Gallery" else "Save failed", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save") }
        }
    }
}

fun loadThumb(ctx: Context, f: DocumentFile): Bitmap? = try {
    if (f.type?.startsWith("video") == true) {
        val r = MediaMetadataRetriever()
        r.setDataSource(ctx, f.uri)
        val b = r.getFrameAtTime(0)
        r.release()
        b
    } else {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(f.uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (o.outWidth / s > 600) s *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = s }
        ctx.contentResolver.openInputStream(f.uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
    }
} catch (e: Exception) { null }

fun saveFile(ctx: Context, f: DocumentFile): Boolean = try {
    val isVideo = f.type?.startsWith("video") == true
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
        put(MediaStore.MediaColumns.MIME_TYPE, f.type)
        put(
            MediaStore.MediaColumns.RELATIVE_PATH,
            (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/StatusSaver"
        )
    }
    val col = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val out = ctx.contentResolver.insert(col, values)
    if (out == null) false else {
        ctx.contentResolver.openOutputStream(out)?.use { o ->
            ctx.contentResolver.openInputStream(f.uri)?.use { it.copyTo(o) }
        }
        true
    }
} catch (e: Exception) { false }
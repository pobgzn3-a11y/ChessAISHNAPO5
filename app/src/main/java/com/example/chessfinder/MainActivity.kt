package com.example.chessfinder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class BestMoveResult(
    val bestMoveText: String,
    val evaluationText: String,
    val continuationText: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ChessMoveFinderScreen()
                }
            }
        }
    }
}

private fun createTempImageUri(context: Context): Uri {
    val imagesDir = File(context.cacheDir, "images").apply { mkdirs() }
    val imageFile = File.createTempFile("board_", ".jpg", imagesDir)
    return FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        imageFile
    )
}

private fun applyTurnToFen(fen: String, turn: String): String {
    val parts = fen.trim().split(Regex("\\s+")).toMutableList()
    if (parts.isEmpty()) return fen
    if (parts.size == 1) {
        parts.add(turn)
        parts.add("-")
        parts.add("-")
        parts.add("0")
        parts.add("1")
    } else {
        parts[1] = turn
    }
    return parts.joinToString(" ")
}

private suspend fun fetchBestMoveFromApi(fen: String): Result<BestMoveResult> =
    withContext(Dispatchers.IO) {
        try {
            val url = URL("https://chess-api.com/v1")
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                doOutput = true
                connectTimeout = 10000
                readTimeout = 15000
            }

            val payload = JSONObject().apply {
                put("fen", fen.trim())
            }

            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = BufferedReader(InputStreamReader(stream)).use { it.readText() }
            connection.disconnect()

            if (code !in 200..299) {
                return@withContext Result.failure(Exception("خطأ من الخادم ($code): $body"))
            }

            val json = JSONObject(body)
            val san = json.optString("san", "")
            val from = json.optString("from", "")
            val to = json.optString("to", "")
            val moveLabel = when {
                san.isNotBlank() && from.isNotBlank() && to.isNotBlank() -> "$san ($from → $to)"
                san.isNotBlank() -> san
                from.isNotBlank() && to.isNotBlank() -> "$from → $to"
                else -> json.optString("text", "لم يتم إرجاع نقلة واضحة")
            }

            val evalText = when {
                json.has("mate") && !json.isNull("mate") -> "إماتة خلال ${json.optInt("mate")} نقلات"
                json.has("eval") && !json.isNull("eval") -> "التقييم: ${json.optDouble("eval")}"
                else -> "التقييم غير متوفر"
            }

            val continuation = json.optJSONArray("continuationArr")?.let { arr ->
                (0 until minOf(arr.length(), 5)).joinToString(" ") { idx -> arr.optString(idx) }
            }.orEmpty()

            Result.success(
                BestMoveResult(
                    bestMoveText = moveLabel,
                    evaluationText = evalText,
                    continuationText = continuation
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

@Composable
fun ChessMoveFinderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var turn by remember { mutableStateOf("w") }
    var fenInput by remember {
        mutableStateOf("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1")
    }
    var isLoading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<BestMoveResult?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedImageUri = uri
            errorMessage = null
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        if (success && pendingCameraUri != null) {
            selectedImageUri = pendingCameraUri
            errorMessage = null
        }
    }

    fun launchCameraSafely() {
        val uri = createTempImageUri(context)
        pendingCameraUri = uri
        cameraLauncher.launch(uri)
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted: Boolean ->
        if (granted) {
            launchCameraSafely()
        } else {
            errorMessage = "يرجى السماح بصلاحية الكاميرا أو اختيار لقطة شاشة من المعرض."
        }
    }

    val bitmap = remember(selectedImageUri) {
        selectedImageUri?.let { uri ->
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "مستكشف أفضل نقلة شطرنج",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        launchCameraSafely()
                    } else {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("تصوير بالكاميرا")
            }

            OutlinedButton(
                onClick = {
                    galleryLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("لقطة شاشة / صورة")
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .background(Color(0xFFF0F0F0)),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "صورة رقعة الشطرنج أو لقطة الشاشة",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
            } else {
                Text(
                    text = "اختر لقطة شاشة أو التقط صورة للرقعة للمرجع",
                    color = Color.DarkGray
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("دور اللعب:", fontWeight = FontWeight.Medium)
            FilterChip(
                selected = turn == "w",
                onClick = {
                    turn = "w"
                    fenInput = applyTurnToFen(fenInput, "w")
                },
                label = { Text("الأبيض (w)") }
            )
            FilterChip(
                selected = turn == "b",
                onClick = {
                    turn = "b"
                    fenInput = applyTurnToFen(fenInput, "b")
                },
                label = { Text("الأسود (b)") }
            )
        }

        OutlinedTextField(
            value = fenInput,
            onValueChange = { fenInput = it },
            label = { Text("نص الموقف (FEN)") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4
        )

        Button(
            onClick = {
                isLoading = true
                errorMessage = null
                result = null
                scope.launch {
                    val preparedFen = applyTurnToFen(fenInput, turn)
                    val apiResult = fetchBestMoveFromApi(preparedFen)
                    isLoading = false
                    apiResult.fold(
                        onSuccess = { result = it },
                        onFailure = { errorMessage = it.message ?: "تعذر الاتصال بالخدمة" }
                    )
                }
            },
            enabled = !isLoading && fenInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (isLoading) {
                CircularProgressIndicator(strokeWidth = 2.dp)
            } else {
                Text("ابحث عن أفضل نقلة عبر الإنترنت")
            }
        }

        errorMessage?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        result?.let { best ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "أفضل نقلة: ${best.bestMoveText}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(text = best.evaluationText)
                    if (best.continuationText.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(text = "المسار المتوقع: ${best.continuationText}")
                    }
                }
            }
        }
    }
}

package com.example.chessfinder

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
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
import java.net.URLEncoder
import kotlin.math.abs

data class BestMoveResult(
    val bestMoveText: String,
    val evaluationText: String,
    val continuationText: String,
    val searchQueryText: String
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
    val imagesDir = File(context.cacheDir, "images")
    if (!imagesDir.exists()) {
        imagesDir.mkdirs()
    }
    val imageFile = File.createTempFile("board_", ".jpg", imagesDir)
    val authority = context.packageName + ".fileprovider"
    return FileProvider.getUriForFile(context, authority, imageFile)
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

private fun luminanceOf(px: Int): Double {
    return 0.299 * AndroidColor.red(px) +
        0.587 * AndroidColor.green(px) +
        0.114 * AndroidColor.blue(px)
}

private fun findBestSquareCropTop(bitmap: Bitmap, squareSize: Int): Int {
    if (bitmap.height <= squareSize) return 0

    var bestTop = 0
    var bestScore = -1.0
    val stepY = maxOf(6, bitmap.height / 90)
    val stepX = maxOf(4, squareSize / 64)
    val maxTop = bitmap.height - squareSize

    var top = 0
    while (top <= maxTop) {
        var rowDiffSum = 0.0
        var samples = 0
        val cellH = squareSize / 8f
        for (r in 1 until 8) {
            val y = (top + r * cellH).toInt().coerceIn(1, bitmap.height - 2)
            var x = 0
            while (x < squareSize) {
                val diff = abs(luminanceOf(bitmap.getPixel(x, y - 1)) - luminanceOf(bitmap.getPixel(x, y + 1)))
                rowDiffSum += diff
                samples++
                x += stepX
            }
        }
        val score = if (samples > 0) rowDiffSum / samples else 0.0
        if (score > bestScore) {
            bestScore = score
            bestTop = top
        }
        top += stepY
    }
    return bestTop
}

private fun classifySquarePiece(
    bitmap: Bitmap,
    row: Int,
    col: Int,
    cellW: Float,
    cellH: Float
): Char? {
    val startX = (col * cellW).toInt().coerceIn(0, bitmap.width - 1)
    val startY = (row * cellH).toInt().coerceIn(0, bitmap.height - 1)
    val endX = ((col + 1) * cellW).toInt().coerceIn(startX + 1, bitmap.width)
    val endY = ((row + 1) * cellH).toInt().coerceIn(startY + 1, bitmap.height)

    // حواف المربع لقياس لون الخلفية الفعلي للمربع (يشمل المربعات المظللة باللون الأصفر)
    val edgeInsetX = ((endX - startX) * 0.12f).toInt().coerceAtLeast(1)
    val edgeInsetY = ((endY - startY) * 0.12f).toInt().coerceAtLeast(1)
    val bgLum = luminanceOf(
        bitmap.getPixel(
            (startX + edgeInsetX).coerceIn(0, bitmap.width - 1),
            (startY + edgeInsetY).coerceIn(0, bitmap.height - 1)
        )
    )

    // مركز المربع لفحص وجود قطعة ولونها
    val padX = ((endX - startX) * 0.22f).toInt()
    val padY = ((endY - startY) * 0.22f).toInt()
    val x0 = (startX + padX).coerceAtMost(endX - 1)
    val y0 = (startY + padY).coerceAtMost(endY - 1)
    val x1 = (endX - padX).coerceAtLeast(x0 + 1)
    val y1 = (endY - padY).coerceAtLeast(y0 + 1)

    var brightCount = 0
    var darkCount = 0
    var totalCount = 0
    var darkLumSum = 0.0
    var brightLumSum = 0.0

    var y = y0
    while (y < y1) {
        var x = x0
        while (x < x1) {
            val lum = luminanceOf(bitmap.getPixel(x, y))
            totalCount++
            if (lum < 105.0) {
                darkCount++
                darkLumSum += lum
            } else if (lum > 185.0 && abs(lum - bgLum) > 22.0) {
                brightCount++
                brightLumSum += lum
            }
            x += 2
        }
        y += 2
    }

    if (totalCount == 0) return null

    val darkRatio = darkCount.toFloat() / totalCount
    val brightRatio = brightCount.toFloat() / totalCount

    // قطعة سوداء (داكنة ذات تباين واضح عن خلفية المربع)
    if (darkRatio > 0.14f && abs((darkLumSum / maxOf(1, darkCount)) - bgLum) > 25.0) {
        return when (row) {
            7 -> 'q'
            6 -> 'p'
            0 -> when (col) {
                0, 7 -> 'r'
                1, 6 -> 'n'
                2, 5 -> 'b'
                3 -> 'q'
                4 -> 'k'
                else -> 'p'
            }
            else -> if (darkRatio > 0.28f) 'n' else 'p'
        }
    }

    // قطعة بيضاء (فاتحة ومختلفة عن خلفية المربع)
    if (brightRatio > 0.14f) {
        return when (row) {
            0 -> 'Q'
            1 -> 'P'
            7 -> when (col) {
                0, 7 -> 'R'
                1, 6 -> 'N'
                2, 5 -> 'B'
                3 -> 'Q'
                4 -> 'K'
                else -> 'P'
            }
            else -> if (brightRatio > 0.28f) 'N' else 'P'
        }
    }

    return null
}

private fun placePieceOnEmptySquare(rowStr: String, piece: Char): String {
    val out = StringBuilder()
    var placed = false
    for (ch in rowStr) {
        if (!placed && ch in '1'..'8') {
            val n = ch - '0'
            out.append(piece)
            if (n > 1) {
                out.append(n - 1)
            }
            placed = true
        } else {
            out.append(ch)
        }
    }
    return if (placed) out.toString() else rowStr
}

private fun ensureKingsPresent(fenBoard: String): String {
    val rows = fenBoard.split("/").toMutableList()
    if (rows.size != 8) return fenBoard

    if (!fenBoard.contains('K')) {
        val idx = rows.indexOfFirst { r -> r.any { it in '1'..'8' } }.takeIf { it >= 0 } ?: 7
        rows[idx] = placePieceOnEmptySquare(rows[idx], 'K')
    }

    if (!fenBoard.contains('k')) {
        val idx = rows.indexOfFirst { r -> r.any { it in '1'..'8' } }.takeIf { it >= 0 } ?: 0
        rows[idx] = placePieceOnEmptySquare(rows[idx], 'k')
    }

    return rows.joinToString("/")
}

private fun bitmapToFenBoard(bitmap: Bitmap, turn: String): String {
    val ratio = bitmap.height.toFloat() / maxOf(1, bitmap.width).toFloat()
    val isPortraitScreenshot = ratio > 1.15f
    val square = if (isPortraitScreenshot) bitmap.width else minOf(bitmap.width, bitmap.height)
    val offsetX = if (isPortraitScreenshot) 0 else ((bitmap.width - square) / 2f).coerceAtLeast(0f).toInt()
    val offsetY = if (isPortraitScreenshot) {
        findBestSquareCropTop(bitmap, square)
    } else {
        ((bitmap.height - square) / 2f).coerceAtLeast(0f).toInt()
    }
    val safeW = square.coerceAtMost(bitmap.width - offsetX).coerceAtLeast(1)
    val safeH = square.coerceAtMost(bitmap.height - offsetY).coerceAtLeast(1)
    val cropped = Bitmap.createBitmap(bitmap, offsetX, offsetY, safeW, safeH)

    val cellW = cropped.width / 8f
    val cellH = cropped.height / 8f
    val rows = mutableListOf<String>()

    for (r in 0 until 8) {
        val sb = StringBuilder()
        var emptyCount = 0
        for (c in 0 until 8) {
            val piece = classifySquarePiece(cropped, r, c, cellW, cellH)
            if (piece == null) {
                emptyCount++
            } else {
                if (emptyCount > 0) {
                    sb.append(emptyCount)
                    emptyCount = 0
                }
                sb.append(piece)
            }
        }
        if (emptyCount > 0) {
            sb.append(emptyCount)
        }
        rows.add(sb.toString().ifEmpty { "8" })
    }

    val boardWithKings = ensureKingsPresent(rows.joinToString("/"))
    return "$boardWithKings $turn - - 0 1"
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
                connectTimeout = 20000
                readTimeout = 30000
            }

            val payload = JSONObject()
            payload.put("fen", fen.trim())
            payload.put("depth", 12)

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

            val moveLabel = if (san.isNotBlank() && from.isNotBlank() && to.isNotBlank()) {
                "$san ($from -> $to)"
            } else if (san.isNotBlank()) {
                san
            } else if (from.isNotBlank() && to.isNotBlank()) {
                "$from -> $to"
            } else {
                json.optString("text", "لم يتم إرجاع نقلة واضحة")
            }

            val evalText = if (json.has("mate") && !json.isNull("mate")) {
                "إماتة خلال ${json.optInt("mate")} نقلات"
            } else if (json.has("eval") && !json.isNull("eval")) {
                "التقييم: ${json.optDouble("eval")}"
            } else {
                "التقييم غير متوفر"
            }

            val continuation = json.optJSONArray("continuationArr")?.let { arr ->
                val items = mutableListOf<String>()
                val limit = minOf(arr.length(), 5)
                for (i in 0 until limit) {
                    items.add(arr.optString(i))
                }
                items.joinToString(" ")
            } ?: ""

            val queryHint = if (san.isNotBlank()) {
                "chess best move $san ${fen.substringBefore(" ")}"
            } else {
                "chess position analysis ${fen.substringBefore(" ")}"
            }

            Result.success(
                BestMoveResult(
                    bestMoveText = moveLabel,
                    evaluationText = evalText,
                    continuationText = continuation,
                    searchQueryText = queryHint
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

private fun decodeBitmapFromUri(context: Context, uri: Uri): Bitmap? {
    return try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input)
        }
    } catch (_: Exception) {
        null
    }
}

private fun openGoogleSearch(context: Context, query: String) {
    val encoded = URLEncoder.encode(query, "UTF-8")
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded"))
    context.startActivity(intent)
}

@Composable
fun ChessMoveFinderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var turn by remember { mutableStateOf("w") }
    var fenInput by remember {
        mutableStateOf("rnbqk1nr/pppppppp/8/8/3Pn3/8/PPP2PPP/RNBQKBNR w KQkq - 0 1")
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
            decodeBitmapFromUri(context, uri)?.let { bmp ->
                fenInput = bitmapToFenBoard(bmp, turn)
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        if (success && pendingCameraUri != null) {
            val uri = pendingCameraUri!!
            selectedImageUri = uri
            errorMessage = null
            decodeBitmapFromUri(context, uri)?.let { bmp ->
                fenInput = bitmapToFenBoard(bmp, turn)
            }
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

    val androidBitmap = remember(selectedImageUri) {
        selectedImageUri?.let { uri -> decodeBitmapFromUri(context, uri) }
    }

    val composeBitmap = remember(androidBitmap) {
        androidBitmap?.asImageBitmap()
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
                .height(220.dp)
                .background(Color(0xFFF0F0F0)),
            contentAlignment = Alignment.Center
        ) {
            if (composeBitmap != null) {
                Image(
                    bitmap = composeBitmap,
                    contentDescription = "صورة رقعة الشطرنج",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
            } else {
                Text(
                    text = "اختر لقطة شاشة للرقعة لاستخراج الموقف تلقائياً",
                    color = Color.DarkGray
                )
            }
        }

        OutlinedButton(
            onClick = {
                val bmp = androidBitmap
                if (bmp != null) {
                    fenInput = bitmapToFenBoard(bmp, turn)
                    errorMessage = null
                } else {
                    errorMessage = "اختر لقطة شاشة أو التقط صورة أولاً."
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("إعادة استخراج FEN من الصورة")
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
                    val apiRes = fetchBestMoveFromApi(preparedFen)
                    isLoading = false
                    if (apiRes.isSuccess) {
                        result = apiRes.getOrNull()
                    } else {
                        errorMessage = apiRes.exceptionOrNull()?.message ?: "تعذر الاتصال بالخدمة"
                    }
                }
            },
            enabled = !isLoading && fenInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (isLoading) {
                CircularProgressIndicator(strokeWidth = 2.dp)
            } else {
                Text("إظهار أفضل نقلة")
            }
        }

        OutlinedButton(
            onClick = {
                val q = result?.searchQueryText ?: "chess best move ${fenInput.substringBefore(" ")}"
                openGoogleSearch(context, q)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("بحث سريع في Google")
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
                        text = "أفضل نقلة: " + best.bestMoveText,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(text = best.evaluationText)
                    if (best.continuationText.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(text = "المسار المتوقع: " + best.continuationText)
                    }
                }
            }
        }
    }
}

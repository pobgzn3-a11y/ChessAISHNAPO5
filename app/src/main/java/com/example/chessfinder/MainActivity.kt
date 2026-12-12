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
import org.json.JSONArray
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
    val engineName: String,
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
    val dir = File(context.cacheDir, "images")
    if (!dir.exists()) dir.mkdirs()
    val file = File.createTempFile("board_", ".jpg", dir)
    return FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
}

private fun decodeBitmap(context: Context, uri: Uri): Bitmap? = try {
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
} catch (_: Exception) {
    null
}

private fun applyTurn(fen: String, turn: String): String {
    val parts = fen.trim().split(Regex("\\s+")).toMutableList()
    if (parts.isEmpty()) return fen
    if (parts.size == 1) {
        parts.addAll(listOf(turn, "-", "-", "0", "1"))
    } else {
        parts[1] = turn
    }
    return parts.joinToString(" ")
}

private fun lum(px: Int): Double =
    0.299 * AndroidColor.red(px) + 0.587 * AndroidColor.green(px) + 0.114 * AndroidColor.blue(px)

private fun findBoardSquareRect(bitmap: Bitmap): IntArray {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return intArrayOf(0, 0, 1, 1)

    val minSide = minOf(w, h)
    if (maxOf(w, h).toFloat() / minSide.toFloat() <= 1.25f) {
        val ox = ((w - minSide) / 2f).toInt().coerceAtLeast(0)
        val oy = ((h - minSide) / 2f).toInt().coerceAtLeast(0)
        return intArrayOf(ox, oy, minSide, minSide)
    }

    val scales = listOf(1.0f, 0.92f, 0.85f, 0.75f, 0.65f, 0.55f, 0.45f)
    val candidateSizes = scales.map { (w * it).toInt() }.distinct().filter { it in 64..minSide }

    var bestSize = minSide
    var bestX = 0
    var bestY = 0
    var bestScore = -1.0

    for (size in candidateSizes) {
        val maxX = (w - size).coerceAtLeast(0)
        val maxY = (h - size).coerceAtLeast(0)
        val stepY = maxOf(10, h / 55)
        val stepX = maxOf(10, w / 20)
        val cellH = size / 8f
        val xStepSample = maxOf(6, size / 40)

        var x = 0
        while (x <= maxX) {
            var yTop = 0
            while (yTop <= maxY) {
                var diffSum = 0.0
                var samples = 0
                for (r in 1 until 8) {
                    val y = (yTop + r * cellH).toInt().coerceIn(1, h - 2)
                    var sx = x + 4
                    while (sx < x + size - 4) {
                        diffSum += abs(lum(bitmap.getPixel(sx, y - 1)) - lum(bitmap.getPixel(sx, y + 1)))
                        samples++
                        sx += xStepSample
                    }
                }
                val score = if (samples > 0) diffSum / samples else 0.0
                if (score > bestScore) {
                    bestScore = score
                    bestSize = size
                    bestX = x
                    bestY = yTop
                }
                yTop += stepY
            }
            if (maxX == 0) break
            x += stepX
        }
    }

    return intArrayOf(bestX, bestY, bestSize, bestSize)
}

private fun classifySquare(bitmap: Bitmap, row: Int, col: Int, cellW: Float, cellH: Float): Char? {
    val xStart = (col * cellW).toInt().coerceIn(0, bitmap.width - 1)
    val yStart = (row * cellH).toInt().coerceIn(0, bitmap.height - 1)
    val xEnd = ((col + 1) * cellW).toInt().coerceIn(xStart + 1, bitmap.width)
    val yEnd = ((row + 1) * cellH).toInt().coerceIn(yStart + 1, bitmap.height)

    val bgLum = lum(
        bitmap.getPixel(
            (xStart + maxOf(1, ((xEnd - xStart) * 0.1f).toInt())).coerceIn(0, bitmap.width - 1),
            (yStart + maxOf(1, ((yEnd - yStart) * 0.1f).toInt())).coerceIn(0, bitmap.height - 1)
        )
    )

    val padX = ((xEnd - xStart) * 0.2f).toInt()
    val padY = ((yEnd - yStart) * 0.2f).toInt()
    val x0 = (xStart + padX).coerceAtMost(xEnd - 1)
    val y0 = (yStart + padY).coerceAtMost(yEnd - 1)
    val x1 = (xEnd - padX).coerceAtLeast(x0 + 1)
    val y1 = (yEnd - padY).coerceAtLeast(y0 + 1)

    var bright = 0
    var dark = 0
    var total = 0
    var darkLumSum = 0.0

    var y = y0
    while (y < y1) {
        var x = x0
        while (x < x1) {
            val v = lum(bitmap.getPixel(x, y))
            total++
            if (v < 95.0) {
                dark++
                darkLumSum += v
            } else if (v > 205.0 && abs(v - bgLum) > 25.0) {
                bright++
            }
            x += 2
        }
        y += 2
    }

    if (total == 0) return null
    val darkRatio = dark.toFloat() / total
    val brightRatio = bright.toFloat() / total

    if (darkRatio > 0.16f && abs((darkLumSum / maxOf(1, dark)) - bgLum) > 28.0) {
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
            else -> if (darkRatio > 0.30f) 'n' else 'p'
        }
    }

    if (brightRatio > 0.16f) {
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
            else -> if (brightRatio > 0.30f) 'N' else 'P'
        }
    }

    return null
}

private fun putPieceInRow(rowStr: String, pieceChar: Char): String {
    val sb = StringBuilder()
    var placed = false
    for (ch in rowStr) {
        if (!placed && ch in '1'..'8') {
            val count = ch - '0'
            sb.append(pieceChar)
            if (count > 1) sb.append(count - 1)
            placed = true
        } else {
            sb.append(ch)
        }
    }
    return if (placed) sb.toString() else rowStr
}

private fun ensureKings(board: String): String {
    val rows = board.split("/").toMutableList()
    if (rows.size != 8) return board
    if (!board.contains('K')) {
        val i = rows.indexOfLast { r -> r.any { it in '1'..'8' } }.takeIf { it >= 0 } ?: 7
        rows[i] = putPieceInRow(rows[i], 'K')
    }
    if (!board.contains('k')) {
        val i = rows.indexOfFirst { r -> r.any { it in '1'..'8' } }.takeIf { it >= 0 } ?: 0
        rows[i] = putPieceInRow(rows[i], 'k')
    }
    return rows.joinToString("/")
}

private fun bitmapToFen(bitmap: Bitmap, turn: String): String {
    val rect = findBoardSquareRect(bitmap)
    val ox = rect[0].coerceIn(0, maxOf(0, bitmap.width - 1))
    val oy = rect[1].coerceIn(0, maxOf(0, bitmap.height - 1))
    val w = rect[2].coerceAtMost(bitmap.width - ox).coerceAtLeast(1)
    val h = rect[3].coerceAtMost(bitmap.height - oy).coerceAtLeast(1)
    val cropped = Bitmap.createBitmap(bitmap, ox, oy, w, h)

    val cellW = cropped.width / 8f
    val cellH = cropped.height / 8f
    val rows = mutableListOf<String>()

    for (r in 0 until 8) {
        val sb = StringBuilder()
        var empty = 0
        for (c in 0 until 8) {
            val p = classifySquare(cropped, r, c, cellW, cellH)
            if (p == null) {
                empty++
            } else {
                if (empty > 0) {
                    sb.append(empty)
                    empty = 0
                }
                sb.append(p)
            }
        }
        if (empty > 0) sb.append(empty)
        rows.add(sb.toString().ifEmpty { "8" })
    }

    return "${ensureKings(rows.joinToString("/"))} $turn - - 0 1"
}

private fun fromChessApi(fen: String): BestMoveResult {
    val conn = (URL("https://chess-api.com/v1").openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        setRequestProperty("Accept", "application/json")
        doOutput = true
        connectTimeout = 25000
        readTimeout = 35000
    }
    return try {
        val bodyJson = JSONObject().apply {
            put("fen", fen.trim())
            put("depth", 8)
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
            it.write(bodyJson.toString())
            it.flush()
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = BufferedReader(InputStreamReader(stream)).use { it.readText() }
        if (code !in 200..299) throw Exception("Chess-API ($code):$text")

        val json = JSONObject(text)
        val san = json.optString("san", "")
        val from = json.optString("from", "")
        val to = json.optString("to", "")
        val move = when {
            san.isNotBlank() && from.isNotBlank() && to.isNotBlank() -> "$san ($from ->$to)"
            san.isNotBlank() -> san
            from.isNotBlank() && to.isNotBlank() -> "$from ->$to"
            else -> json.optString("text", "لم يتم إرجاع نقلة واضحة")
        }
        val eval = when {
            json.has("mate") && !json.isNull("mate") -> "إماتة خلال ${json.optInt("mate")} نقلات"
            json.has("eval") && !json.isNull("eval") -> "التقييم: ${json.optDouble("eval")}"
            else -> "التقييم غير متوفر"
        }
        val cont = json.optJSONArray("continuationArr")?.let { arr ->
            (0 until minOf(arr.length(), 5)).map { i -> arr.optString(i) }.joinToString(" ")
        }.orEmpty()
        val query = if (san.isNotBlank()) "Stockfish best move $san${fen.substringBefore(" ")}"
        else "Stockfish chess position ${fen.substringBefore(" ")}"

        BestMoveResult("Stockfish (Chess-API)", move, eval, cont, query)
    } finally {
        conn.disconnect()
    }
}

private fun fromLichess(fen: String): BestMoveResult {
    val enc = URLEncoder.encode(fen.trim(), "UTF-8")
    val conn = (URL("https://lichess.org/api/cloud-eval?fen=$enc&multiPv=1").openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        setRequestProperty("Accept", "application/json")
        connectTimeout = 25000
        readTimeout = 35000
    }
    return try {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = BufferedReader(InputStreamReader(stream)).use { it.readText() }
        if (code !in 200..299) throw Exception("Lichess ($code):$text")

        val json = JSONObject(text)
        val pv = json.optJSONArray("pvs")?.optJSONObject(0)
        val moves = pv?.optString("moves", "").orEmpty().trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val best = moves.firstOrNull() ?: "لم يتم إرجاع نقلة"
        val cont = moves.take(5).joinToString(" ")
        val eval = when {
            pv != null && pv.has("mate") && !pv.isNull("mate") -> "إماتة خلال ${pv.optInt("mate")} نقلات"
            pv != null && pv.has("cp") && !pv.isNull("cp") -> "التقييم: ${pv.optInt("cp") / 100.0}"
            else -> "التقييم غير متوفر"
        }
        BestMoveResult(
            "Stockfish Cloud (Lichess)",
            best,
            eval,
            cont,
            "Stockfish best move $best${fen.substringBefore(" ")}"
        )
    } finally {
        conn.disconnect()
    }
}

private fun fromGeminiAi(fen: String, turn: String, apiKey: String): BestMoveResult {
    val cleanKey = apiKey.trim()
    if (cleanKey.isBlank()) {
        throw Exception("يرجى إدخال مفتاح Gemini API في الحقل المخصص أولاً.")
    }
    val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent"
    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        setRequestProperty("x-goog-api-key", cleanKey)
        doOutput = true
        connectTimeout = 25000
        readTimeout = 35000
    }
    return try {
        val prompt = "Analyze chess FEN: ${fen.trim()} (turn:$turn). Return best move on line 1 and a brief Arabic explanation on line 2."
        val part = JSONObject().put("text", prompt)
        val content = JSONObject().put("parts", JSONArray().put(part))
        val bodyJson = JSONObject().put("contents", JSONArray().put(content))

        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
            it.write(bodyJson.toString())
            it.flush()
        }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = BufferedReader(InputStreamReader(stream)).use { it.readText() }
        if (code !in 200..299) throw Exception("Gemini AI ($code):$text")

        val json = JSONObject(text)
        val reply = json.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?.optJSONObject(0)
            ?.optString("text", "")
            .orEmpty()
            .trim()

        val lines = reply.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val move = lines.firstOrNull() ?: "لم يتم إرجاع نقلة"
        val reason = lines.drop(1).joinToString(" ").ifBlank { "اقتراح عبر الذكاء

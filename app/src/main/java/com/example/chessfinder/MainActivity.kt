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

    val edgeInsetX = ((endX - startX) * 0.12f).toInt().coerceAtLeast(1)
    val edgeInsetY = ((endY - startY) * 0.12f).toInt().coerceAtLeast(1)
    val bgLum = luminanceOf(
        bitmap.getPixel(
            (startX + edgeInsetX).coerceIn(0, bitmap.width - 1),
            (startY + edgeInsetY).coerceIn(0, bitmap.height - 1)
        )
    )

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
            }
            x += 2
        }
        y += 2
    }

    if (totalCount == 0) return null

    val darkRatio = darkCount.toFloat() / totalCount
    val brightRatio = brightCount.toFloat() / totalCount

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
            val piece = classifySquarePiece(cropped, r, c, cellW

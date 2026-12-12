import android.graphics.Bitmap
import android.graphics.Color as AndroidColor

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

    // أخذ عينة من قلب المربع لتجنب حواف الشبكة
    val padX = ((endX - startX) * 0.2f).toInt()
    val padY = ((endY - startY) * 0.2f).toInt()
    val x0 = (startX + padX).coerceAtMost(endX - 1)
    val y0 = (startY + padY).coerceAtMost(endY - 1)
    val x1 = (endX - padX).coerceAtLeast(x0 + 1)
    val y1 = (endY - padY).coerceAtLeast(y0 + 1)

    var lumSum = 0.0
    var brightPixels = 0
    var darkPixels = 0
    var count = 0

    for (y in y0 until y1 step 2) {
        for (x in x0 until x1 step 2) {
            val px = bitmap.getPixel(x, y)
            val r = AndroidColor.red(px)
            val g = AndroidColor.green(px)
            val b = AndroidColor.blue(px)
            val lum = 0.299 * r + 0.587 * g + 0.114 * b
            lumSum += lum
            if (lum > 185.0) brightPixels++
            if (lum < 85.0) darkPixels++
            count++
        }
    }

    if (count == 0) return null
    val avgLum = lumSum / count
    val isLightSquare = (row + col) % 2 == 0

    // تقدير مبدئي لوجود قطعة بناءً على التباين داخل المربع
    val brightRatio = brightPixels.toFloat() / count
    val darkRatio = darkPixels.toFloat() / count

    return when {
        isLightSquare && darkRatio > 0.14f -> if (avgLum < 145.0) 'q' else 'p'
        !isLightSquare && brightRatio > 0.14f -> if (avgLum > 135.0) 'Q' else 'P'
        isLightSquare && avgLum < 125.0 -> 'n'
        !isLightSquare && avgLum > 165.0 -> 'N'
        else -> null
    }
}

private fun bitmapToFenBoard(bitmap: Bitmap, turn: String): String {
    val square = minOf(bitmap.width, bitmap.height)
    val offsetX = ((bitmap.width - square) / 2f).coerceAtLeast(0f)
    val offsetY = ((bitmap.height - square) / 2f).coerceAtLeast(0f)
    val cropped = Bitmap.createBitmap(
        bitmap,
        offsetX.toInt(),
        offsetY.toInt(),
        square.coerceAtMost(bitmap.width),
        square.coerceAtMost(bitmap.height)
    )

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

    return "${rows.joinToString("/")} $turn - - 0 1"
}

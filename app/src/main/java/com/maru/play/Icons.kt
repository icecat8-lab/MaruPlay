package com.maru.play

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** MaruPlay's own icon set (24x24, line style). */
object MaruIcons {
    private fun vec(name: String, vararg parts: Pair<String, Boolean>): ImageVector {
        val b = ImageVector.Builder(
            name = name, defaultWidth = 24.dp, defaultHeight = 24.dp,
            viewportWidth = 24f, viewportHeight = 24f
        )
        for ((d, filled) in parts) {
            val nodes = PathParser().parsePathString(d).toNodes()
            if (filled) {
                b.addPath(pathData = nodes, fill = SolidColor(Color.Black))
            } else {
                b.addPath(
                    pathData = nodes, stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
                )
            }
        }
        return b.build()
    }

    val Home by lazy {
        vec("home", "M4 11 L12 4 L20 11 M6 9.5 V20 H10 V14 H14 V20 H18 V9.5" to false)
    }
    val Search by lazy {
        vec("search", "M17 10.5 A6.5 6.5 0 1 1 4 10.5 A6.5 6.5 0 1 1 17 10.5 M15.5 15.5 L21 21" to false)
    }
    val History by lazy {
        vec("history", "M21 12 A9 9 0 1 1 3 12 A9 9 0 1 1 21 12 M12 7 V12 L15.5 14" to false)
    }
    val Play by lazy { vec("play", "M8 5 V19 L19.5 12 Z" to true) }
    val Pause by lazy { vec("pause", "M7 5 H10.5 V19 H7 Z M13.5 5 H17 V19 H13.5 Z" to true) }
    val Rewind by lazy { vec("rewind", "M12 6 L6 12 L12 18 M19 6 L13 12 L19 18" to false) }
    val Forward by lazy { vec("forward", "M12 6 L18 12 L12 18 M5 6 L11 12 L5 18" to false) }
    val Close by lazy { vec("close", "M6 6 L18 18 M18 6 L6 18" to false) }
    val ChevronDown by lazy { vec("chevron_down", "M5 9 L12 16 L19 9" to false) }
    val Fullscreen by lazy {
        vec("fullscreen", "M4 9 V4 H9 M15 4 H20 V9 M20 15 V20 H15 M9 20 H4 V15" to false)
    }
    val FullscreenExit by lazy {
        vec("fullscreen_exit", "M9 4 V9 H4 M15 4 V9 H20 M20 15 H15 V20 M4 15 H9 V20" to false)
    }
    val Back by lazy { vec("back", "M20 12 H5 M11 5 L4 12 L11 19" to false) }
    val Pip by lazy {
        vec(
            "pip",
            "M3 5 H21 V19 H3 Z" to false,
            "M12 12 H19 V17 H12 Z" to true
        )
    }
    val More by lazy {
        vec(
            "more",
            "M13.6 5 A1.6 1.6 0 1 1 10.4 5 A1.6 1.6 0 1 1 13.6 5 Z" to true,
            "M13.6 12 A1.6 1.6 0 1 1 10.4 12 A1.6 1.6 0 1 1 13.6 12 Z" to true,
            "M13.6 19 A1.6 1.6 0 1 1 10.4 19 A1.6 1.6 0 1 1 13.6 19 Z" to true
        )
    }
}

package com.ishikawamodz.bedrockhost.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Lightweight Material-style 24dp vector icons without requiring `material-icons-extended`.
 */
object BedrockIcons {

    val Dashboard: ImageVector by lazy {
        vector("Dashboard") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 13f)
                horizontalLineTo(11f)
                verticalLineTo(3f)
                horizontalLineTo(3f)
                close()
                moveTo(3f, 21f)
                horizontalLineTo(11f)
                verticalLineTo(15f)
                horizontalLineTo(3f)
                close()
                moveTo(13f, 21f)
                horizontalLineTo(21f)
                verticalLineTo(11f)
                horizontalLineTo(13f)
                close()
                moveTo(13f, 3f)
                verticalLineTo(9f)
                horizontalLineTo(21f)
                verticalLineTo(3f)
                close()
            }
        }
    }

    val Terminal: ImageVector by lazy {
        vector("Terminal") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6f)
                lineTo(20f, 6f)
                lineTo(20f, 18f)
                lineTo(4f, 18f)
                close()
                moveTo(7.5f, 10f)
                lineTo(10.5f, 12f)
                lineTo(7.5f, 14f)
                moveTo(12.5f, 14f)
                lineTo(16.5f, 14f)
            }
        }
    }

    val Versions: ImageVector by lazy {
        vector("Versions") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                lineTo(20f, 7.5f)
                lineTo(12f, 12f)
                lineTo(4f, 7.5f)
                close()
                moveTo(4f, 12.5f)
                lineTo(12f, 17f)
                lineTo(20f, 12.5f)
                moveTo(4f, 16.5f)
                lineTo(12f, 21f)
                lineTo(20f, 16.5f)
            }
        }
    }

    val Tune: ImageVector by lazy {
        vector("Tune") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(4f, 6f)
                lineTo(20f, 6f)
                moveTo(9f, 4f)
                lineTo(9f, 8f)
                moveTo(4f, 12f)
                lineTo(20f, 12f)
                moveTo(15f, 10f)
                lineTo(15f, 14f)
                moveTo(4f, 18f)
                lineTo(20f, 18f)
                moveTo(10f, 16f)
                lineTo(10f, 20f)
            }
        }
    }

    val Network: ImageVector by lazy {
        vector("Network") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 9f)
                curveTo(8.5f, 4.5f, 15.5f, 4.5f, 20f, 9f)
                moveTo(7.5f, 12.5f)
                curveTo(10f, 10f, 14f, 10f, 16.5f, 12.5f)
                moveTo(10.5f, 16f)
                curveTo(11.3f, 15.2f, 12.7f, 15.2f, 13.5f, 16f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 18.5f)
                moveToRelative(-1.5f, 0f)
                arcTo(1.5f, 1.5f, 0f, true, true, 13.5f, 18.5f)
                arcTo(1.5f, 1.5f, 0f, true, true, 10.5f, 18.5f)
            }
        }
    }

    val Play: ImageVector by lazy {
        vector("Play") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(8f, 5f)
                lineTo(19f, 12f)
                lineTo(8f, 19f)
                close()
            }
        }
    }

    val Stop: ImageVector by lazy {
        vector("Stop") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 6f)
                horizontalLineTo(18f)
                verticalLineTo(18f)
                horizontalLineTo(6f)
                close()
            }
        }
    }

    val Restart: ImageVector by lazy {
        vector("Restart") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(17.65f, 6.35f)
                arcTo(7.96f, 7.96f, 0f, true, false, 19.73f, 14f)
                moveTo(18f, 3f)
                lineTo(18f, 7f)
                lineTo(14f, 7f)
            }
        }
    }

    val Copy: ImageVector by lazy {
        vector("Copy") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 9f)
                horizontalLineTo(19f)
                verticalLineTo(20f)
                horizontalLineTo(9f)
                close()
                moveTo(15f, 9f)
                verticalLineTo(5f)
                horizontalLineTo(5f)
                verticalLineTo(15f)
                horizontalLineTo(9f)
            }
        }
    }

    val OledMoon: ImageVector by lazy {
        vector("OledMoon") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19f, 14.5f)
                arcTo(7.5f, 7.5f, 0f, true, true, 9.5f, 5f)
                arcTo(6f, 6f, 0f, false, false, 19f, 14.5f)
                close()
            }
        }
    }

    val Diagnostics: ImageVector by lazy {
        vector("Diagnostics") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 12f)
                lineTo(7f, 12f)
                lineTo(9.5f, 6f)
                lineTo(14f, 18f)
                lineTo(16.5f, 12f)
                lineTo(21f, 12f)
            }
        }
    }

    val Add: ImageVector by lazy {
        vector("Add") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 5f)
                lineTo(12f, 19f)
                moveTo(5f, 12f)
                lineTo(19f, 12f)
            }
        }
    }

    val Delete: ImageVector by lazy {
        vector("Delete") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 7f)
                lineTo(20f, 7f)
                moveTo(9f, 7f)
                lineTo(9f, 4f)
                lineTo(15f, 4f)
                lineTo(15f, 7f)
                moveTo(6f, 7f)
                lineTo(7f, 20f)
                lineTo(17f, 20f)
                lineTo(18f, 7f)
            }
        }
    }

    val Edit: ImageVector by lazy {
        vector("Edit") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 20f)
                lineTo(8f, 19f)
                lineTo(19f, 8f)
                lineTo(16f, 5f)
                lineTo(5f, 16f)
                close()
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        vector("ChevronDown") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 9f)
                lineTo(12f, 15f)
                lineTo(18f, 9f)
            }
        }
    }

    val Send: ImageVector by lazy {
        vector("Send") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 20f)
                lineTo(21f, 12f)
                lineTo(3f, 4f)
                lineTo(3f, 10f)
                lineTo(15f, 12f)
                lineTo(3f, 14f)
                close()
            }
        }
    }

    val Check: ImageVector by lazy {
        vector("Check") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 12.5f)
                lineTo(10f, 17f)
                lineTo(19f, 7f)
            }
        }
    }

    val Close: ImageVector by lazy {
        vector("Close") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val Search: ImageVector by lazy {
        vector("Search") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(11f, 4f)
                arcTo(7f, 7f, 0f, true, true, 10.99f, 4f)
                moveTo(16.2f, 16.2f)
                lineTo(20f, 20f)
            }
        }
    }

    val Folder: ImageVector by lazy {
        vector("Folder") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 6f)
                lineTo(9.5f, 6f)
                lineTo(11.5f, 8.5f)
                lineTo(21f, 8.5f)
                lineTo(21f, 18.5f)
                lineTo(3f, 18.5f)
                close()
            }
        }
    }

    val FileText: ImageVector by lazy {
        vector("FileText") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 3f)
                lineTo(14f, 3f)
                lineTo(18f, 7f)
                lineTo(18f, 21f)
                lineTo(6f, 21f)
                close()
                moveTo(14f, 3f)
                lineTo(14f, 7f)
                lineTo(18f, 7f)
                moveTo(9f, 12f)
                lineTo(15f, 12f)
                moveTo(9f, 16f)
                lineTo(13.5f, 16f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        vector("Lock") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 11f)
                horizontalLineTo(18f)
                verticalLineTo(20f)
                horizontalLineTo(6f)
                close()
                moveTo(8.5f, 11f)
                verticalLineTo(8f)
                arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 8f)
                verticalLineTo(11f)
            }
        }
    }

    val Upload: ImageVector by lazy {
        vector("Upload") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 15f)
                lineTo(12f, 4f)
                moveTo(8f, 8f)
                lineTo(12f, 4f)
                lineTo(16f, 8f)
                moveTo(4f, 16f)
                verticalLineTo(19f)
                horizontalLineTo(20f)
                verticalLineTo(16f)
            }
        }
    }

    val Archive: ImageVector by lazy {
        vector("Archive") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 5f)
                horizontalLineTo(21f)
                verticalLineTo(9f)
                horizontalLineTo(3f)
                close()
                moveTo(5f, 9f)
                verticalLineTo(19f)
                horizontalLineTo(19f)
                verticalLineTo(9f)
                moveTo(10f, 13f)
                horizontalLineTo(14f)
            }
        }
    }

    val Download: ImageVector by lazy {
        vector("Download") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 4f)
                lineTo(12f, 15f)
                moveTo(8f, 11f)
                lineTo(12f, 15f)
                lineTo(16f, 11f)
                moveTo(4f, 16f)
                verticalLineTo(19f)
                horizontalLineTo(20f)
                verticalLineTo(16f)
            }
        }
    }

    val Share: ImageVector by lazy {
        vector("Share") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(16f, 6f)
                lineTo(8f, 11f)
                moveTo(8f, 13f)
                lineTo(16f, 18f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(18f, 5.5f)
                moveToRelative(-2.5f, 0f)
                arcTo(2.5f, 2.5f, 0f, true, true, 20.5f, 5.5f)
                arcTo(2.5f, 2.5f, 0f, true, true, 15.5f, 5.5f)
                moveTo(6f, 12f)
                moveToRelative(-2.5f, 0f)
                arcTo(2.5f, 2.5f, 0f, true, true, 8.5f, 12f)
                arcTo(2.5f, 2.5f, 0f, true, true, 3.5f, 12f)
                moveTo(18f, 18.5f)
                moveToRelative(-2.5f, 0f)
                arcTo(2.5f, 2.5f, 0f, true, true, 20.5f, 18.5f)
                arcTo(2.5f, 2.5f, 0f, true, true, 15.5f, 18.5f)
            }
        }
    }

    val Extract: ImageVector by lazy {
        vector("Extract") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 9f)
                verticalLineTo(19f)
                horizontalLineTo(20f)
                verticalLineTo(9f)
                moveTo(12f, 14f)
                lineTo(12f, 4f)
                moveTo(8.5f, 7.5f)
                lineTo(12f, 4f)
                lineTo(15.5f, 7.5f)
            }
        }
    }

    val MoreVert: ImageVector by lazy {
        vector("MoreVert") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 6f)
                moveToRelative(-1.7f, 0f)
                arcTo(1.7f, 1.7f, 0f, true, true, 13.7f, 6f)
                arcTo(1.7f, 1.7f, 0f, true, true, 10.3f, 6f)
                moveTo(12f, 12f)
                moveToRelative(-1.7f, 0f)
                arcTo(1.7f, 1.7f, 0f, true, true, 13.7f, 12f)
                arcTo(1.7f, 1.7f, 0f, true, true, 10.3f, 12f)
                moveTo(12f, 18f)
                moveToRelative(-1.7f, 0f)
                arcTo(1.7f, 1.7f, 0f, true, true, 13.7f, 18f)
                arcTo(1.7f, 1.7f, 0f, true, true, 10.3f, 18f)
            }
        }
    }

    val FolderCopy: ImageVector by lazy {
        vector("FolderCopy") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 5f)
                lineTo(11f, 5f)
                lineTo(12.5f, 7f)
                lineTo(20f, 7f)
                lineTo(20f, 16f)
                lineTo(6f, 16f)
                close()
                moveTo(3f, 9f)
                lineTo(3f, 19f)
                lineTo(17f, 19f)
            }
        }
    }

    val Extension: ImageVector by lazy {
        vector("Extension") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 9f)
                horizontalLineTo(9.5f)
                arcTo(2f, 2f, 0f, true, true, 13.5f, 9f)
                horizontalLineTo(18f)
                verticalLineTo(13.5f)
                arcTo(2f, 2f, 0f, true, true, 18f, 17.5f)
                verticalLineTo(20f)
                horizontalLineTo(5f)
                close()
            }
        }
    }

    val ArrowBack: ImageVector by lazy {
        vector("ArrowBack") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19f, 12f)
                lineTo(5f, 12f)
                moveTo(11f, 6f)
                lineTo(5f, 12f)
                lineTo(11f, 18f)
            }
        }
    }

    private fun vector(
        name: String,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()
    }
}

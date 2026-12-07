package com.agymobile.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Self-contained Material-style 24dp vector icons so the UI requires no extra icon artifact dependencies.
 */
object AgyIcons {

    val Chat: ImageVector by lazy {
        strokeIcon("AgyChat") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 5.5f)
                curveTo(4f, 4.67f, 4.67f, 4f, 5.5f, 4f)
                horizontalLineTo(18.5f)
                curveTo(19.33f, 4f, 20f, 4.67f, 20f, 5.5f)
                verticalLineTo(15.5f)
                curveTo(20f, 16.33f, 19.33f, 17f, 18.5f, 17f)
                horizontalLineTo(9f)
                lineTo(4.5f, 20.5f)
                verticalLineTo(17f)
                horizontalLineTo(5.5f)
                curveTo(4.67f, 17f, 4f, 16.33f, 4f, 15.5f)
                close()
                moveTo(8f, 9f)
                horizontalLineTo(16f)
                moveTo(8f, 12.5f)
                horizontalLineTo(13f)
            }
        }
    }

    val Folder: ImageVector by lazy {
        strokeIcon("AgyFolder") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 6.5f)
                curveTo(3f, 5.67f, 3.67f, 5f, 4.5f, 5f)
                horizontalLineTo(9.5f)
                lineTo(11.5f, 7.5f)
                horizontalLineTo(19.5f)
                curveTo(20.33f, 7.5f, 21f, 8.17f, 21f, 9f)
                verticalLineTo(18f)
                curveTo(21f, 18.83f, 20.33f, 19.5f, 19.5f, 19.5f)
                horizontalLineTo(4.5f)
                curveTo(3.67f, 19.5f, 3f, 18.83f, 3f, 18f)
                close()
            }
        }
    }

    val FileCode: ImageVector by lazy {
        strokeIcon("AgyFileCode") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 3.5f)
                horizontalLineTo(14f)
                lineTo(18.5f, 8f)
                verticalLineTo(19.5f)
                curveTo(18.5f, 20.05f, 18.05f, 20.5f, 17.5f, 20.5f)
                horizontalLineTo(6.5f)
                curveTo(5.95f, 20.5f, 5.5f, 20.05f, 5.5f, 19.5f)
                verticalLineTo(4.5f)
                curveTo(5.5f, 3.95f, 5.95f, 3.5f, 6.5f, 3.5f)
                close()
                moveTo(14f, 3.5f)
                verticalLineTo(8f)
                horizontalLineTo(18.5f)
                moveTo(10f, 12.5f)
                lineTo(8.5f, 14.5f)
                lineTo(10f, 16.5f)
                moveTo(14f, 12.5f)
                lineTo(15.5f, 14.5f)
                lineTo(14f, 16.5f)
            }
        }
    }

    val Extension: ImageVector by lazy {
        strokeIcon("AgyExtension") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                lineTo(19.5f, 7.2f)
                verticalLineTo(16.8f)
                lineTo(12f, 21f)
                lineTo(4.5f, 16.8f)
                verticalLineTo(7.2f)
                close()
                moveTo(12f, 12f)
                lineTo(19.5f, 7.2f)
                moveTo(12f, 12f)
                lineTo(4.5f, 7.2f)
                moveTo(12f, 12f)
                verticalLineTo(21f)
            }
        }
    }

    val KeyAuth: ImageVector by lazy {
        strokeIcon("AgyKeyAuth") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(8.5f, 14.5f)
                curveTo(6.29f, 14.5f, 4.5f, 12.71f, 4.5f, 10.5f)
                curveTo(4.5f, 8.29f, 6.29f, 6.5f, 8.5f, 6.5f)
                curveTo(10.71f, 6.5f, 12.5f, 8.29f, 12.5f, 10.5f)
                curveTo(12.5f, 12.71f, 10.71f, 14.5f, 8.5f, 14.5f)
                close()
                moveTo(12.5f, 10.5f)
                horizontalLineTo(20.5f)
                moveTo(17.5f, 10.5f)
                verticalLineTo(14f)
                moveTo(20.5f, 10.5f)
                verticalLineTo(13f)
            }
        }
    }

    val ShieldAlert: ImageVector by lazy {
        strokeIcon("AgyShieldAlert") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                lineTo(19f, 6f)
                verticalLineTo(11.5f)
                curveTo(19f, 16.0f, 15.9f, 19.6f, 12f, 21f)
                curveTo(8.1f, 19.6f, 5f, 16.0f, 5f, 11.5f)
                verticalLineTo(6f)
                close()
                moveTo(12f, 8.5f)
                verticalLineTo(13f)
                moveTo(12f, 16f)
                verticalLineTo(16.2f)
            }
        }
    }

    val Terminal: ImageVector by lazy {
        strokeIcon("AgyTerminal") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.5f, 5.5f)
                horizontalLineTo(20.5f)
                verticalLineTo(18.5f)
                horizontalLineTo(3.5f)
                close()
                moveTo(7.5f, 9.5f)
                lineTo(10.5f, 12f)
                lineTo(7.5f, 14.5f)
                moveTo(12.5f, 14.5f)
                horizontalLineTo(16.5f)
            }
        }
    }

    val StopSquare: ImageVector by lazy {
        strokeIcon("AgyStopSquare") {
            path(
                fill = SolidColor(Color.Black),
            ) {
                moveTo(7f, 7f)
                horizontalLineTo(17f)
                verticalLineTo(17f)
                horizontalLineTo(7f)
                close()
            }
        }
    }

    val Copy: ImageVector by lazy {
        strokeIcon("AgyCopy") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 9f)
                horizontalLineTo(19f)
                verticalLineTo(20f)
                horizontalLineTo(9f)
                close()
                moveTo(5f, 15f)
                horizontalLineTo(4.5f)
                verticalLineTo(4.5f)
                horizontalLineTo(15f)
                verticalLineTo(5.5f)
            }
        }
    }

    val OpenInBrowser: ImageVector by lazy {
        strokeIcon("AgyOpenInBrowser") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(14f, 4.5f)
                horizontalLineTo(19.5f)
                verticalLineTo(10f)
                moveTo(19.5f, 4.5f)
                lineTo(11f, 13f)
                moveTo(17.5f, 13.5f)
                verticalLineTo(19f)
                horizontalLineTo(5f)
                verticalLineTo(6.5f)
                horizontalLineTo(10.5f)
            }
        }
    }

    val ArrowUp: ImageVector by lazy {
        strokeIcon("AgyArrowUp") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 19f)
                verticalLineTo(5.5f)
                moveTo(6.5f, 11f)
                lineTo(12f, 5.5f)
                lineTo(17.5f, 11f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        strokeIcon("AgyChevronDown") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 9f)
                lineTo(12f, 15f)
                lineTo(18f, 9f)
            }
        }
    }

    val ChevronUp: ImageVector by lazy {
        strokeIcon("AgyChevronUp") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 15f)
                lineTo(12f, 9f)
                lineTo(18f, 15f)
            }
        }
    }

    val TokenMetrics: ImageVector by lazy {
        strokeIcon("AgyTokenMetrics") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 19f)
                verticalLineTo(13f)
                moveTo(10f, 19f)
                verticalLineTo(8f)
                moveTo(15f, 19f)
                verticalLineTo(11f)
                moveTo(20f, 19f)
                verticalLineTo(5f)
            }
        }
    }

    val SendArrow: ImageVector by lazy {
        strokeIcon("AgySendArrow") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(21f, 3.5f)
                lineTo(10f, 14.5f)
                moveTo(21f, 3.5f)
                lineTo(14.5f, 20.5f)
                lineTo(10f, 14.5f)
                lineTo(3.5f, 10f)
                close()
            }
        }
    }

    val Refresh: ImageVector by lazy {
        strokeIcon("AgyRefresh") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(20f, 11f)
                curveTo(19.5f, 7.1f, 16.2f, 4.2f, 12.2f, 4.2f)
                curveTo(8.7f, 4.2f, 5.8f, 6.4f, 4.7f, 9.5f)
                moveTo(20f, 4.5f)
                verticalLineTo(11f)
                horizontalLineTo(13.8f)
                moveTo(4f, 13f)
                curveTo(4.5f, 16.9f, 7.8f, 19.8f, 11.8f, 19.8f)
                curveTo(15.3f, 19.8f, 18.2f, 17.6f, 19.3f, 14.5f)
                moveTo(4f, 19.5f)
                verticalLineTo(13f)
                horizontalLineTo(10.2f)
            }
        }
    }

    val Plus: ImageVector by lazy {
        strokeIcon("AgyPlus") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 5f)
                verticalLineTo(19f)
                moveTo(5f, 12f)
                horizontalLineTo(19f)
            }
        }
    }

    val Menu: ImageVector by lazy {
        strokeIcon("AgyMenu") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6f)
                horizontalLineTo(20f)
                moveTo(4f, 12f)
                horizontalLineTo(20f)
                moveTo(4f, 18f)
                horizontalLineTo(20f)
            }
        }
    }

    val Trash: ImageVector by lazy {
        strokeIcon("AgyTrash") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 7f)
                horizontalLineTo(20f)
                moveTo(9f, 7f)
                lineTo(9.5f, 4.5f)
                lineTo(14.5f, 4.5f)
                lineTo(15f, 7f)
                moveTo(6f, 7f)
                lineTo(6.8f, 20f)
                lineTo(17.2f, 20f)
                lineTo(18f, 7f)
                moveTo(10f, 11f)
                verticalLineTo(16f)
                moveTo(14f, 11f)
                verticalLineTo(16f)
            }
        }
    }

    val Cloud: ImageVector by lazy {
        strokeIcon("AgyCloud") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.5f, 18.5f)
                curveTo(3.6f, 18.5f, 2.4f, 15.2f, 4.6f, 13.5f)
                curveTo(4.4f, 13f, 4.3f, 12.4f, 4.3f, 11.8f)
                curveTo(4.3f, 8.4f, 7f, 6f, 10.4f, 6.3f)
                curveTo(11.8f, 4.3f, 14.4f, 3.3f, 17f, 3.5f)
                curveTo(20.9f, 3.7f, 23.7f, 6.8f, 23.7f, 10.5f)
                curveTo(23.7f, 14.4f, 20.6f, 17.5f, 16.8f, 17.5f)
                horizontalLineTo(7.5f)
            }
        }
    }

    val AccountCircle: ImageVector by lazy {
        strokeIcon("AgyAccountCircle") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 12f)
                curveTo(14.2f, 12f, 16f, 10.2f, 16f, 8f)
                curveTo(16f, 5.8f, 14.2f, 4f, 12f, 4f)
                curveTo(9.8f, 4f, 8f, 5.8f, 8f, 8f)
                curveTo(8f, 10.2f, 9.8f, 12f, 12f, 12f)
                close()
                moveTo(4f, 20f)
                curveTo(4f, 15.6f, 7.6f, 13f, 12f, 13f)
                curveTo(16.4f, 13f, 20f, 15.6f, 20f, 20f)
            }
        }
    }

    val Login: ImageVector by lazy {
        strokeIcon("AgyLogin") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(10f, 4.5f)
                horizontalLineTo(5.5f)
                verticalLineTo(19.5f)
                horizontalLineTo(10f)
                moveTo(3f, 12f)
                horizontalLineTo(19f)
                moveTo(15f, 8f)
                lineTo(19f, 12f)
                lineTo(15f, 16f)
            }
        }
    }

    val Check: ImageVector by lazy {
        strokeIcon("AgyCheck") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 12.5f)
                lineTo(9.5f, 18f)
                lineTo(20f, 6.5f)
            }
        }
    }

    val Search: ImageVector by lazy {
        strokeIcon("AgySearch") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(11f, 18f)
                curveTo(14.87f, 18f, 18f, 14.87f, 18f, 11f)
                curveTo(18f, 7.13f, 14.87f, 4f, 11f, 4f)
                curveTo(7.13f, 4f, 4f, 7.13f, 4f, 11f)
                curveTo(4f, 14.87f, 7.13f, 18f, 11f, 18f)
                close()
                moveTo(20f, 20f)
                lineTo(16.2f, 16.2f)
            }
        }
    }

    val Pin: ImageVector by lazy {
        strokeIcon("AgyPin") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 17f)
                verticalLineTo(22f)
                moveTo(7f, 13f)
                horizontalLineTo(17f)
                lineTo(15.5f, 9f)
                verticalLineTo(5f)
                horizontalLineTo(16.5f)
                verticalLineTo(3.5f)
                horizontalLineTo(7.5f)
                verticalLineTo(5f)
                horizontalLineTo(8.5f)
                verticalLineTo(9f)
                close()
            }
        }
    }

    val Edit: ImageVector by lazy {
        strokeIcon("AgyEdit") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(15.5f, 4.5f)
                lineTo(19.5f, 8.5f)
                lineTo(8.5f, 19.5f)
                horizontalLineTo(4.5f)
                verticalLineTo(15.5f)
                close()
            }
        }
    }

    val Undo: ImageVector by lazy {
        strokeIcon("AgyUndo") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 7f)
                lineTo(4.5f, 11.5f)
                lineTo(9f, 16f)
                moveTo(5f, 11.5f)
                horizontalLineTo(14.5f)
                curveTo(17.5f, 11.5f, 19.5f, 13.5f, 19.5f, 16.2f)
                curveTo(19.5f, 17.5f, 19f, 18.5f, 18f, 19.5f)
            }
        }
    }

    val Expand: ImageVector by lazy {
        strokeIcon("AgyExpand") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(15f, 4.5f)
                horizontalLineTo(19.5f)
                verticalLineTo(9f)
                moveTo(19.5f, 4.5f)
                lineTo(14f, 10f)
                moveTo(9f, 19.5f)
                horizontalLineTo(4.5f)
                verticalLineTo(15f)
                moveTo(4.5f, 19.5f)
                lineTo(10f, 14f)
            }
        }
    }

    val ArrowDown: ImageVector by lazy {
        strokeIcon("AgyArrowDown") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 5f)
                verticalLineTo(18.5f)
                moveTo(6.5f, 13f)
                lineTo(12f, 18.5f)
                lineTo(17.5f, 13f)
            }
        }
    }

    val Link: ImageVector by lazy {
        strokeIcon("AgyLink") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(10f, 14f)
                lineTo(14f, 10f)
                moveTo(8.5f, 15.5f)
                lineTo(6.5f, 17.5f)
                curveTo(5.1f, 18.9f, 2.9f, 16.7f, 4.3f, 15.3f)
                lineTo(7.3f, 12.3f)
                moveTo(15.5f, 8.5f)
                lineTo(17.5f, 6.5f)
                curveTo(18.9f, 5.1f, 16.7f, 2.9f, 15.3f, 4.3f)
                lineTo(12.3f, 7.3f)
            }
        }
    }

    val Sliders: ImageVector by lazy {
        strokeIcon("AgySliders") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 7f)
                horizontalLineTo(20f)
                moveTo(4f, 12f)
                horizontalLineTo(20f)
                moveTo(4f, 17f)
                horizontalLineTo(20f)
                moveTo(9f, 5f)
                verticalLineTo(9f)
                moveTo(15f, 10f)
                verticalLineTo(14f)
                moveTo(11f, 15f)
                verticalLineTo(19f)
            }
        }
    }

    val ArrowBack: ImageVector by lazy {
        strokeIcon("AgyArrowBack") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19f, 12f)
                horizontalLineTo(5.5f)
                moveTo(11f, 6.5f)
                lineTo(5.5f, 12f)
                lineTo(11f, 17.5f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeIcon("AgyChevronRight") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 6f)
                lineTo(15f, 12f)
                lineTo(9f, 18f)
            }
        }
    }

    val Server: ImageVector by lazy {
        strokeIcon("AgyServer") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 5f)
                horizontalLineTo(20f)
                verticalLineTo(10f)
                horizontalLineTo(4f)
                close()
                moveTo(4f, 14f)
                horizontalLineTo(20f)
                verticalLineTo(19f)
                horizontalLineTo(4f)
                close()
                moveTo(7.5f, 7.5f)
                horizontalLineTo(7.7f)
                moveTo(7.5f, 16.5f)
                horizontalLineTo(7.7f)
            }
        }
    }

    val Smartphone: ImageVector by lazy {
        strokeIcon("AgySmartphone") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7f, 3.5f)
                horizontalLineTo(17f)
                verticalLineTo(20.5f)
                horizontalLineTo(7f)
                close()
                moveTo(11.5f, 17.5f)
                horizontalLineTo(12.5f)
            }
        }
    }

    val Settings: ImageVector by lazy {
        strokeIcon("AgySettings") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 15f)
                curveTo(13.66f, 15f, 15f, 13.66f, 15f, 12f)
                curveTo(15f, 10.34f, 13.66f, 9f, 12f, 9f)
                curveTo(10.34f, 9f, 9f, 10.34f, 9f, 12f)
                curveTo(9f, 13.66f, 10.34f, 15f, 12f, 15f)
                close()
                moveTo(12f, 4f)
                verticalLineTo(6f)
                moveTo(12f, 18f)
                verticalLineTo(20f)
                moveTo(4f, 12f)
                horizontalLineTo(6f)
                moveTo(18f, 12f)
                horizontalLineTo(20f)
                moveTo(6.3f, 6.3f)
                lineTo(7.7f, 7.7f)
                moveTo(16.3f, 16.3f)
                lineTo(17.7f, 17.7f)
                moveTo(17.7f, 6.3f)
                lineTo(16.3f, 7.7f)
                moveTo(7.7f, 16.3f)
                lineTo(6.3f, 17.7f)
            }
        }
    }

    val AttachFile: ImageVector by lazy {
        strokeIcon("AgyAttachFile") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(21.44f, 11.05f)
                lineTo(12.25f, 20.24f)
                curveTo(9.99f, 22.5f, 6.32f, 22.5f, 4.06f, 20.24f)
                curveTo(1.8f, 17.98f, 1.8f, 14.31f, 4.06f, 12.05f)
                lineTo(13.25f, 2.86f)
                curveTo(14.76f, 1.35f, 17.2f, 1.35f, 18.71f, 2.86f)
                curveTo(20.22f, 4.37f, 20.22f, 6.81f, 18.71f, 8.32f)
                lineTo(9.52f, 17.51f)
                curveTo(8.77f, 18.26f, 7.55f, 18.26f, 6.8f, 17.51f)
                curveTo(6.05f, 16.76f, 6.05f, 15.54f, 6.8f, 14.79f)
                lineTo(15.27f, 6.32f)
            }
        }
    }

    private inline fun strokeIcon(
        name: String,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()
}

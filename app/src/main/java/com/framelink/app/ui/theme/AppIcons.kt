package com.framelink.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Minimal vector icons avoiding the ~40MB material-icons-extended debug dex overhead.
 */
object AppIcons {

    val Cast: ImageVector by lazy {
        icon("Cast") {
            path(fill = SolidColor(Color.White)) {
                moveTo(21f, 3f); horizontalLineTo(3f)
                curveTo(1.9f, 3f, 1f, 3.9f, 1f, 5f); verticalLineTo(8f); horizontalLineTo(3f); verticalLineTo(5f)
                horizontalLineTo(21f); verticalLineTo(19f); horizontalLineTo(14f); verticalLineTo(21f)
                horizontalLineTo(21f); curveTo(22.1f, 21f, 23f, 20.1f, 23f, 19f); verticalLineTo(5f)
                curveTo(23f, 3.9f, 22.1f, 3f, 21f, 3f); close()
                moveTo(1f, 18f); verticalLineTo(21f); horizontalLineTo(4f)
                curveTo(4f, 19.34f, 2.66f, 18f, 1f, 18f); close()
                moveTo(1f, 14f); verticalLineTo(16f)
                curveTo(3.76f, 16f, 6f, 18.24f, 6f, 21f); horizontalLineTo(8f)
                curveTo(8f, 17.13f, 4.87f, 14f, 1f, 14f); close()
                moveTo(1f, 10f); verticalLineTo(12f)
                curveTo(5.97f, 12f, 10f, 16.03f, 10f, 21f); horizontalLineTo(12f)
                curveTo(12f, 14.92f, 7.07f, 10f, 1f, 10f); close()
            }
        }
    }

    val LiveTv: ImageVector by lazy {
        icon("LiveTv") {
            path(fill = SolidColor(Color.White)) {
                moveTo(21f, 6f); horizontalLineTo(13.41f); lineTo(16.7f, 2.71f); lineTo(15.29f, 1.29f)
                lineTo(12f, 4.59f); lineTo(8.71f, 1.29f); lineTo(7.3f, 2.71f); lineTo(10.59f, 6f)
                horizontalLineTo(3f); curveTo(1.9f, 6f, 1f, 6.9f, 1f, 8f); verticalLineTo(20f)
                curveTo(1f, 21.1f, 1.9f, 22f, 3f, 22f); horizontalLineTo(21f)
                curveTo(22.1f, 22f, 23f, 21.1f, 23f, 20f); verticalLineTo(8f)
                curveTo(23f, 6.9f, 22.1f, 6f, 21f, 6f); close()
                moveTo(21f, 20f); horizontalLineTo(3f); verticalLineTo(8f); horizontalLineTo(21f); verticalLineTo(20f); close()
                moveTo(9f, 10f); verticalLineTo(18f); lineTo(16f, 14f); close()
            }
        }
    }

    val Copy: ImageVector by lazy {
        icon("Copy") {
            path(fill = SolidColor(Color.White)) {
                moveTo(16f, 1f); horizontalLineTo(4f); curveTo(2.9f, 1f, 2f, 1.9f, 2f, 3f)
                verticalLineTo(17f); horizontalLineTo(4f); verticalLineTo(3f); horizontalLineTo(16f); verticalLineTo(1f); close()
                moveTo(19f, 5f); horizontalLineTo(8f); curveTo(6.9f, 5f, 6f, 5.9f, 6f, 7f)
                verticalLineTo(21f); curveTo(6f, 22.1f, 6.9f, 23f, 8f, 23f); horizontalLineTo(19f)
                curveTo(20.1f, 23f, 21f, 22.1f, 21f, 21f); verticalLineTo(7f); curveTo(21f, 5.9f, 20.1f, 5f, 19f, 5f); close()
                moveTo(19f, 21f); horizontalLineTo(8f); verticalLineTo(7f); horizontalLineTo(19f); verticalLineTo(21f); close()
            }
        }
    }

    val Stop: ImageVector by lazy {
        icon("Stop") {
            path(fill = SolidColor(Color.White)) {
                moveTo(6f, 6f); horizontalLineTo(18f); verticalLineTo(18f); horizontalLineTo(6f); close()
            }
        }
    }

    val Wifi: ImageVector by lazy {
        icon("Wifi") {
            path(fill = SolidColor(Color.White)) {
                moveTo(1f, 9f); lineTo(3f, 11f)
                curveTo(7.97f, 6.03f, 16.03f, 6.03f, 21f, 11f); lineTo(23f, 9f)
                curveTo(16.93f, 2.93f, 7.08f, 2.93f, 1f, 9f); close()
                moveTo(9f, 17f); lineTo(12f, 20f); lineTo(15f, 17f)
                curveTo(13.35f, 15.34f, 10.66f, 15.34f, 9f, 17f); close()
                moveTo(5f, 13f); lineTo(7f, 15f)
                curveTo(9.76f, 12.24f, 14.24f, 12.24f, 17f, 15f); lineTo(19f, 13f)
                curveTo(15.14f, 9.14f, 8.87f, 9.14f, 5f, 13f); close()
            }
        }
    }

    val AspectRatio: ImageVector by lazy {
        icon("AspectRatio") {
            path(fill = SolidColor(Color.White)) {
                moveTo(19f, 12f); horizontalLineTo(17f); verticalLineTo(15f); horizontalLineTo(14f); verticalLineTo(17f)
                horizontalLineTo(19f); verticalLineTo(12f); close()
                moveTo(7f, 9f); horizontalLineTo(10f); verticalLineTo(7f); horizontalLineTo(5f); verticalLineTo(12f)
                horizontalLineTo(7f); verticalLineTo(9f); close()
                moveTo(21f, 3f); horizontalLineTo(3f); curveTo(1.9f, 3f, 1f, 3.9f, 1f, 5f)
                verticalLineTo(19f); curveTo(1f, 20.1f, 1.9f, 21f, 3f, 21f); horizontalLineTo(21f)
                curveTo(22.1f, 21f, 23f, 20.1f, 23f, 19f); verticalLineTo(5f); curveTo(23f, 3.9f, 22.1f, 3f, 21f, 3f); close()
                moveTo(21f, 19f); horizontalLineTo(3f); verticalLineTo(5f); horizontalLineTo(21f); verticalLineTo(19f); close()
            }
        }
    }

    val ScreenRotation: ImageVector by lazy {
        icon("ScreenRotation") {
            path(fill = SolidColor(Color.White)) {
                moveTo(16.48f, 2.52f); curveTo(19.75f, 4.05f, 22.09f, 7.24f, 22.42f, 11f); horizontalLineTo(23.92f)
                curveTo(23.41f, 4.84f, 18.24f, 0f, 11.95f, 0f); lineTo(11.29f, 0.03f); lineTo(15.1f, 3.84f); close()
                moveTo(10.23f, 1.75f); curveTo(9.64f, 1.16f, 8.69f, 1.16f, 8.11f, 1.75f); lineTo(1.75f, 8.11f)
                curveTo(1.16f, 8.7f, 1.16f, 9.65f, 1.75f, 10.23f); lineTo(13.76f, 22.24f)
                curveTo(14.35f, 22.83f, 15.3f, 22.83f, 15.88f, 22.24f); lineTo(22.24f, 15.88f)
                curveTo(22.83f, 15.29f, 22.83f, 14.34f, 22.24f, 13.76f); close()
                moveTo(14.83f, 21.19f); lineTo(2.81f, 9.17f); lineTo(9.17f, 2.81f); lineTo(21.19f, 14.83f); close()
                moveTo(7.52f, 21.48f); curveTo(4.25f, 19.95f, 1.91f, 16.76f, 1.58f, 13f); horizontalLineTo(0.08f)
                curveTo(0.59f, 19.16f, 5.76f, 24f, 12.05f, 24f); lineTo(12.71f, 23.97f); lineTo(8.9f, 20.16f); close()
            }
        }
    }

    val ZoomReset: ImageVector by lazy {
        icon("ZoomReset") {
            path(fill = SolidColor(Color.White)) {
                moveTo(15f, 3f); lineTo(17.3f, 5.3f); lineTo(14.41f, 8.17f); lineTo(15.83f, 9.59f)
                lineTo(18.7f, 6.7f); lineTo(21f, 9f); verticalLineTo(3f); close()
                moveTo(3f, 9f); lineTo(5.3f, 6.7f); lineTo(8.17f, 9.59f); lineTo(9.59f, 8.17f)
                lineTo(6.7f, 5.3f); lineTo(9f, 3f); horizontalLineTo(3f); close()
                moveTo(9f, 21f); lineTo(6.7f, 18.7f); lineTo(9.59f, 15.83f); lineTo(8.17f, 14.41f)
                lineTo(5.3f, 17.3f); lineTo(3f, 15f); verticalLineTo(21f); close()
                moveTo(21f, 15f); lineTo(18.7f, 17.3f); lineTo(15.83f, 14.41f); lineTo(14.41f, 15.83f)
                lineTo(17.3f, 18.7f); lineTo(15f, 21f); horizontalLineTo(21f); close()
            }
        }
    }

    val VolumeUp: ImageVector by lazy {
        icon("VolumeUp") {
            path(fill = SolidColor(Color.White)) {
                moveTo(3f, 9f); verticalLineTo(15f); horizontalLineTo(7f); lineTo(12f, 20f); verticalLineTo(4f)
                lineTo(7f, 9f); horizontalLineTo(3f); close()
                moveTo(16.5f, 12f); curveTo(16.5f, 10.23f, 15.48f, 8.71f, 14f, 7.97f); verticalLineTo(16.02f)
                curveTo(15.48f, 15.29f, 16.5f, 13.77f, 16.5f, 12f); close()
                moveTo(14f, 3.23f); verticalLineTo(5.29f)
                curveTo(16.89f, 6.15f, 19f, 8.83f, 19f, 12f)
                curveTo(19f, 15.17f, 16.89f, 17.85f, 14f, 18.71f); verticalLineTo(20.77f)
                curveTo(18.01f, 19.86f, 21f, 16.28f, 21f, 12f)
                curveTo(21f, 7.72f, 18.01f, 4.14f, 14f, 3.23f); close()
            }
        }
    }

    val VolumeOff: ImageVector by lazy {
        icon("VolumeOff") {
            path(fill = SolidColor(Color.White)) {
                moveTo(16.5f, 12f); curveTo(16.5f, 10.23f, 15.48f, 8.71f, 14f, 7.97f); verticalLineTo(10.18f)
                lineTo(16.45f, 12.63f); curveTo(16.48f, 12.43f, 16.5f, 12.22f, 16.5f, 12f); close()
                moveTo(19f, 12f); curveTo(19f, 12.94f, 18.8f, 13.82f, 18.46f, 14.64f); lineTo(19.97f, 16.15f)
                curveTo(20.63f, 14.91f, 21f, 13.5f, 21f, 12f); curveTo(21f, 7.72f, 18.01f, 4.14f, 14f, 3.23f)
                verticalLineTo(5.29f); curveTo(16.89f, 6.15f, 19f, 8.83f, 19f, 12f); close()
                moveTo(4.27f, 3f); lineTo(3f, 4.27f); lineTo(7.73f, 9f); horizontalLineTo(3f); verticalLineTo(15f)
                horizontalLineTo(7f); lineTo(12f, 20f); verticalLineTo(13.27f); lineTo(16.25f, 17.52f)
                curveTo(15.58f, 18.04f, 14.83f, 18.45f, 14f, 18.7f); verticalLineTo(20.76f)
                curveTo(15.38f, 20.45f, 16.63f, 19.81f, 17.69f, 18.95f); lineTo(19.73f, 21f); lineTo(21f, 19.73f)
                lineTo(12f, 10.73f); lineTo(4.27f, 3f); close()
                moveTo(12f, 4f); lineTo(9.91f, 6.09f); lineTo(12f, 8.18f); verticalLineTo(4f); close()
            }
        }
    }

    val Mic: ImageVector by lazy {
        icon("Mic") {
            path(fill = SolidColor(Color.White)) {
                moveTo(12f, 14f); curveTo(13.66f, 14f, 15f, 12.66f, 15f, 11f); verticalLineTo(5f)
                curveTo(15f, 3.34f, 13.66f, 2f, 12f, 2f); curveTo(10.34f, 2f, 9f, 3.34f, 9f, 5f)
                verticalLineTo(11f); curveTo(9f, 12.66f, 10.34f, 14f, 12f, 14f); close()
                moveTo(17f, 11f); curveTo(17f, 13.76f, 14.76f, 16f, 12f, 16f)
                curveTo(9.24f, 16f, 7f, 13.76f, 7f, 11f); horizontalLineTo(5f)
                curveTo(5f, 14.53f, 7.61f, 17.43f, 11f, 17.92f); verticalLineTo(21f); horizontalLineTo(13f)
                verticalLineTo(17.92f); curveTo(16.39f, 17.43f, 19f, 14.53f, 19f, 11f); horizontalLineTo(17f); close()
            }
        }
    }

    val Terminal: ImageVector by lazy {
        icon("Terminal") {
            path(fill = SolidColor(Color.White)) {
                moveTo(20f, 4f); horizontalLineTo(4f); curveTo(2.9f, 4f, 2f, 4.9f, 2f, 6f)
                verticalLineTo(18f); curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f); horizontalLineTo(20f)
                curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f); verticalLineTo(6f)
                curveTo(22f, 4.9f, 21.1f, 4f, 20f, 4f); close()
                moveTo(20f, 18f); horizontalLineTo(4f); verticalLineTo(8f); horizontalLineTo(20f); verticalLineTo(18f); close()
                moveTo(18f, 17f); horizontalLineTo(12f); verticalLineTo(15f); horizontalLineTo(18f); verticalLineTo(17f); close()
                moveTo(7.5f, 17f); lineTo(6.09f, 15.59f); lineTo(8.67f, 13f); lineTo(6.09f, 10.41f)
                lineTo(7.5f, 9f); lineTo(11.5f, 13f); lineTo(7.5f, 17f); close()
            }
        }
    }

    val Share: ImageVector by lazy {
        icon("Share") {
            path(fill = SolidColor(Color.White)) {
                moveTo(18f, 16.08f); curveTo(17.24f, 16.08f, 16.56f, 16.38f, 16.04f, 16.85f)
                lineTo(8.91f, 12.7f); curveTo(8.96f, 12.47f, 9f, 12.24f, 9f, 12f)
                curveTo(9f, 11.76f, 8.96f, 11.53f, 8.91f, 11.3f); lineTo(15.96f, 7.19f)
                curveTo(16.5f, 7.69f, 17.21f, 8f, 18f, 8f); curveTo(19.66f, 8f, 21f, 6.66f, 21f, 5f)
                curveTo(21f, 3.34f, 19.66f, 2f, 18f, 2f); curveTo(16.34f, 2f, 15f, 3.34f, 15f, 5f)
                curveTo(15f, 5.24f, 15.04f, 5.47f, 15.09f, 5.7f); lineTo(8.04f, 9.81f)
                curveTo(7.5f, 9.31f, 6.79f, 9f, 6f, 9f); curveTo(4.34f, 9f, 3f, 10.34f, 3f, 12f)
                curveTo(3f, 13.66f, 4.34f, 15f, 6f, 15f); curveTo(6.79f, 15f, 7.5f, 14.69f, 8.04f, 14.19f)
                lineTo(15.16f, 18.35f); curveTo(15.11f, 18.56f, 15.08f, 18.78f, 15.08f, 19f)
                curveTo(15.08f, 20.61f, 16.39f, 21.92f, 18f, 21.92f)
                curveTo(19.61f, 21.92f, 20.92f, 20.61f, 20.92f, 19f)
                curveTo(20.92f, 17.39f, 19.61f, 16.08f, 18f, 16.08f); close()
            }
        }
    }

    val Delete: ImageVector by lazy {
        icon("Delete") {
            path(fill = SolidColor(Color.White)) {
                moveTo(6f, 19f); curveTo(6f, 20.1f, 6.9f, 21f, 8f, 21f); horizontalLineTo(16f)
                curveTo(17.1f, 21f, 18f, 20.1f, 18f, 19f); verticalLineTo(7f); horizontalLineTo(6f); verticalLineTo(19f); close()
                moveTo(19f, 4f); horizontalLineTo(15.5f); lineTo(14.5f, 3f); horizontalLineTo(9.5f)
                lineTo(8.5f, 4f); horizontalLineTo(5f); verticalLineTo(6f); horizontalLineTo(19f); verticalLineTo(4f); close()
            }
        }
    }

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()
    }
}

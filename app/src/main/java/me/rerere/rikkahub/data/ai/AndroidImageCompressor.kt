package me.rerere.rikkahub.data.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import me.rerere.ai.util.ExifTransformType
import me.rerere.ai.util.ImageCompressor
import me.rerere.ai.util.calculateImageInSampleSize
import me.rerere.ai.util.calculateImageTargetSize
import me.rerere.ai.util.mapExifOrientationToTransform
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 安卓侧的图片压缩：解码、按需采样、按 EXIF 摆正、重编码 JPEG。
 *
 * 这段逻辑原本长在 `:ai` 的 FileEncoder 里，而 `:ai` 现在是纯 JVM 模块（桌面端要吃同一份字节码），
 * Bitmap/ExifInterface 这些只有安卓有，所以搬到这里、在 [me.rerere.rikkahub.RikkaHubApp] 启动时挂回去。
 * 桌面端不装实现就按原图发送——体积大一点，但不会错。
 */
object AndroidImageCompressor : ImageCompressor {

    override fun compressToJpeg(
        file: File,
        maxDimension: Int,
        maxPixels: Long,
        quality: Int
    ): ByteArray? {
        // 读取图片尺寸
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, options)

        val target = calculateImageTargetSize(
            width = options.outWidth,
            height = options.outHeight,
            maxDimension = maxDimension,
            maxPixels = maxPixels
        )
        // 先用 2 的幂次采样省解码内存，但不采到目标以下，剩下的缩放交给 createScaledBitmap
        options.inSampleSize = calculateImageInSampleSize(
            width = options.outWidth,
            height = options.outHeight,
            targetWidth = target.width,
            targetHeight = target.height
        )
        options.inJustDecodeBounds = false

        val decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
        // 采样后尺寸可能和 outWidth/outHeight 的整除结果差一两像素，以实际解码结果为准
        val bitmap = if (decoded.width > target.width || decoded.height > target.height) {
            Bitmap.createScaledBitmap(decoded, target.width, target.height, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }
        val normalizedBitmap = normalizeByExif(file, bitmap)

        return try {
            val outputStream = ByteArrayOutputStream()
            // 强制使用 JPEG 格式，因为很多提供商不支持 webp
            if (!normalizedBitmap.compress(Bitmap.CompressFormat.JPEG, quality, outputStream)) {
                return null
            }
            outputStream.toByteArray()
        } finally {
            if (normalizedBitmap !== bitmap) {
                normalizedBitmap.recycle()
            }
            bitmap.recycle()
        }
    }

    private fun normalizeByExif(file: File, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val transform = mapExifOrientationToTransform(orientation)
        return applyExifTransform(bitmap, transform)
    }

    private fun applyExifTransform(bitmap: Bitmap, transform: ExifTransformType): Bitmap {
        if (transform == ExifTransformType.NONE) return bitmap

        val matrix = Matrix()
        when (transform) {
            ExifTransformType.NONE -> return bitmap
            ExifTransformType.FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifTransformType.ROTATE_180 -> matrix.setRotate(180f)
            ExifTransformType.FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifTransformType.TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }

            ExifTransformType.ROTATE_90 -> matrix.setRotate(90f)
            ExifTransformType.TRANSVERSE -> {
                matrix.setRotate(270f)
                matrix.postScale(-1f, 1f)
            }

            ExifTransformType.ROTATE_270 -> matrix.setRotate(270f)
        }

        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrElse { bitmap }
    }
}

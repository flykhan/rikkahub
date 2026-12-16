package me.rerere.ai.util

import me.rerere.ai.ui.UIMessagePart
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.Base64
import kotlin.math.max
import kotlin.math.sqrt

private val supportedTypes = setOf(
    "image/jpeg",
    "image/png",
    "image/gif",
    "image/webp",
)

data class EncodedImage(
    val base64: String,
    val mimeType: String
)

enum class ExifTransformType {
    NONE,
    FLIP_HORIZONTAL,
    ROTATE_180,
    FLIP_VERTICAL,
    TRANSPOSE,
    ROTATE_90,
    TRANSVERSE,
    ROTATE_270,
}

// ExifInterface 的 orientation 取值是固定的 1..8（ANDROID 与桌面共用同一套 EXIF 规范）。
// 这里写字面量而不是引 android.media.ExifInterface，是为了让 :ai 保持纯 JVM。
fun mapExifOrientationToTransform(orientation: Int): ExifTransformType = when (orientation) {
    2 -> ExifTransformType.FLIP_HORIZONTAL
    3 -> ExifTransformType.ROTATE_180
    4 -> ExifTransformType.FLIP_VERTICAL
    5 -> ExifTransformType.TRANSPOSE
    6 -> ExifTransformType.ROTATE_90
    7 -> ExifTransformType.TRANSVERSE
    8 -> ExifTransformType.ROTATE_270
    else -> ExifTransformType.NONE
}

/**
 * 把图片压成 JPEG 的平台钩子。
 *
 * `:ai` 是纯 JVM 模块，安卓的 Bitmap 解码和桌面的 ImageIO 都在各自平台实现；
 * 没装实现时（例如单元测试、或者桌面暂时不想压图）直接按原文件编码，不发愁。
 */
interface ImageCompressor {
    /** @return 压缩后的 JPEG 字节；返回 null 表示放弃压缩、按原始字节发送 */
    fun compressToJpeg(file: File, maxDimension: Int, maxPixels: Long, quality: Int): ByteArray?
}

@Volatile
var imageCompressor: ImageCompressor? = null

fun UIMessagePart.Image.encodeBase64(withPrefix: Boolean = true): Result<EncodedImage> = runCatching {
    when {
        this.url.startsWith("file://") -> {
            val filePath =
                URI(this.url).path ?: throw IllegalArgumentException("Invalid file URI: ${this.url}")
            val file = File(filePath)
            if (!file.exists()) {
                throw IllegalArgumentException("File does not exist: ${this.url}")
            }
            val mimeType = file.guessMimeType().getOrThrow()
            // 统一进行压缩处理
            val (encoded, outputMimeType) = file.compressAndEncode(mimeType)
            EncodedImage(
                base64 = if (withPrefix) "data:$outputMimeType;base64,$encoded" else encoded,
                mimeType = outputMimeType
            )
        }

        this.url.startsWith("data:") -> {
            // 从 data URL 提取 mime type
            val mimeType = url.substringAfter("data:").substringBefore(";")
            EncodedImage(base64 = url, mimeType = mimeType)
        }
        this.url.startsWith("http") -> {
            // HTTP URL 无法确定 mime type，默认使用 image/png
            EncodedImage(base64 = url, mimeType = "image/png")
        }
        else -> throw IllegalArgumentException("Unsupported URL format: $url")
    }
}

fun UIMessagePart.Video.encodeBase64(withPrefix: Boolean = true): Result<String> = runCatching {
    when {
        this.url.startsWith("file://") -> {
            val filePath =
                URI(this.url).path ?: throw IllegalArgumentException("Invalid file URI: ${this.url}")
            val file = File(filePath)
            if (!file.exists()) {
                throw IllegalArgumentException("File does not exist: ${this.url}")
            }
            val encoded = file.encodeToBase64Streaming()
            if (withPrefix) "data:video/mp4;base64,$encoded" else encoded
        }

        else -> throw IllegalArgumentException("Unsupported URL format: $url")
    }
}

fun UIMessagePart.Audio.encodeBase64(withPrefix: Boolean = true): Result<String> = runCatching {
    when {
        this.url.startsWith("file://") -> {
            val filePath =
                URI(this.url).path ?: throw IllegalArgumentException("Invalid file URI: ${this.url}")
            val file = File(filePath)
            if (!file.exists()) {
                throw IllegalArgumentException("File does not exist: ${this.url}")
            }
            val encoded = file.encodeToBase64Streaming()
            if (withPrefix) "data:audio/mp3;base64,$encoded" else encoded
        }

        else -> throw IllegalArgumentException("Unsupported URL format: $url")
    }
}

// 主流提供商收到图片后也会缩到 1~2K，再大只会放大请求体：多张原图一起发时 JSON 可达上百 MB 而 OOM (#2365)。
// 主要按总像素限制，长截图保持原宽度，文字仍然清晰。
// 长边仍需低于 OpenAI 等接口的单边 8192px 上限，否则历史里一张超限的图会让整个会话每轮都 400 (#2391)
const val MAX_IMAGE_PIXELS = 4_000_000L
const val MAX_IMAGE_DIMENSION = 8_000

private fun File.compressAndEncode(
    mimeType: String,
    maxDimension: Int = MAX_IMAGE_DIMENSION,
    maxPixels: Long = MAX_IMAGE_PIXELS,
    quality: Int = 85
): Pair<String, String> {
    // GIF 保持原样（可能是动图）
    if (mimeType == "image/gif") {
        return Pair(encodeToBase64Streaming(), mimeType)
    }

    val compressor = imageCompressor
        ?: return Pair(encodeToBase64Streaming(), mimeType)

    // 历史图片每轮请求都会重新编码，命中缓存时跳过解码和 JPEG 重编码
    val cacheKey = "$absolutePath|${lastModified()}|${length()}|$maxDimension|$maxPixels|$quality"
    // 缓存文件可能在命中后、读取前被系统清理，读取失败按未命中处理，继续从原图编码
    ImageEncodeCache.get(cacheKey)
        ?.let { cached -> runCatching { cached.encodeToBase64Streaming() }.getOrNull() }
        ?.let { encoded -> return Pair(encoded, "image/jpeg") }

    val jpegBytes = compressor.compressToJpeg(
        file = this,
        maxDimension = maxDimension,
        maxPixels = maxPixels,
        quality = quality
    ) ?: return Pair(encodeToBase64Streaming(), mimeType)
    ImageEncodeCache.put(cacheKey, jpegBytes)
    return Pair(Base64.getEncoder().withoutPadding().encodeToString(jpegBytes), "image/jpeg")
}

private fun File.encodeToBase64Streaming(): String {
    val byteArrayOutputStream = ByteArrayOutputStream()
    Base64.getEncoder().withoutPadding().wrap(byteArrayOutputStream).use { base64Stream ->
        inputStream().use { input ->
            input.copyTo(base64Stream, bufferSize = 8 * 1024)
        }
    }
    return byteArrayOutputStream.toString(Charsets.ISO_8859_1.name())
}

data class ImageSize(val width: Int, val height: Int)

/** 等比缩放到长边不超过 [maxDimension]、总像素不超过 [maxPixels]，已在限制内时保持原尺寸 */
fun calculateImageTargetSize(
    width: Int,
    height: Int,
    maxDimension: Int,
    maxPixels: Long
): ImageSize {
    if (width <= 0 || height <= 0) return ImageSize(width, height)

    val pixelScale = sqrt(maxPixels.toDouble() / (width.toLong() * height))
    val dimensionScale = maxDimension.toDouble() / max(width, height)
    val scale = minOf(1.0, pixelScale, dimensionScale)
    if (scale >= 1.0) return ImageSize(width, height)

    return ImageSize(
        width = (width * scale).toInt().coerceAtLeast(1),
        height = (height * scale).toInt().coerceAtLeast(1)
    )
}

/** 不让采样后的尺寸小于目标尺寸的最大 2 的幂次采样率 */
fun calculateImageInSampleSize(
    width: Int,
    height: Int,
    targetWidth: Int,
    targetHeight: Int
): Int {
    if (width <= 0 || height <= 0) return 1

    var inSampleSize = 1
    while (width / (inSampleSize * 2) >= targetWidth && height / (inSampleSize * 2) >= targetHeight) {
        inSampleSize *= 2
    }
    return inSampleSize
}

private fun File.guessMimeType(): Result<String> = runCatching {
    inputStream().use { input ->
        val bytes = ByteArray(16)
        val read = input.read(bytes)
        if (read < 12) error("File too short to determine MIME type")

        // 判断 HEIF/HEIC/AVIF 格式：ISO-BMFF 容器，"ftyp" box 位于字节 4..8，主品牌码位于 8..12
        // 新手机的 HDR HEIF 照片常用 heix/hevc/mif1/msf1 等品牌码，而非仅 heic，需全部识别
        if (bytes.copyOfRange(4, 8).toString(Charsets.US_ASCII) == "ftyp") {
            when (bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII)) {
                "heic", "heix", "heim", "heis",
                "hevc", "hevx", "hevm", "hevs",
                "mif1", "msf1", "heif",
                -> return@runCatching "image/heic"

                "avif", "avis" -> return@runCatching "image/avif"
            }
        }

        // 判断 JPEG 格式：开头为 0xFF 0xD8
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
            return@runCatching "image/jpeg"
        }

        // 判断 PNG 格式：开头为 89 50 4E 47 0D 0A 1A 0A
        if (bytes.copyOfRange(0, 8).contentEquals(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
            )
        ) {
            return@runCatching "image/png"
        }

        // 判断WebP格式：开头为 "RIFF" + 4字节长度 + "WEBP"
        if (bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF" && bytes.copyOfRange(8, 12)
                .toString(Charsets.US_ASCII) == "WEBP"
        ) {
            return@runCatching "image/webp"
        }

        // 判断 GIF 格式：开头为 "GIF89a" 或 "GIF87a"
        val header = bytes.copyOfRange(0, 6).toString(Charsets.US_ASCII)
        if (header == "GIF89a" || header == "GIF87a") {
            return@runCatching "image/gif"
        }

        error(
            "Failed to guess MIME type: $header, ${
                bytes.joinToString(",") {
                    it.toUByte().toString()
                }
            }"
        )
    }
}

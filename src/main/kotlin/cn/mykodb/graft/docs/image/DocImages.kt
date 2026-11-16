package cn.mykodb.graft.docs.image

import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.Identifier
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * 文档里的图片。
 *
 * 图片不走纹理资源包那一套：路径由文档自己解析，字节直接从 [net.minecraft.server.packs.resources.ResourceManager]
 * 里读。排版只需要宽高，所以先只读文件头（PNG/JPEG/GIF），纹理留到第一次真正绘制时才解码上传，
 * [clear] 在退出阅读器、资源重载时调用。
 */
object DocImages {
    private class Entry(val id: Identifier, val width: Int, val height: Int) {
        /** 只有文件头解析不出来（生僻格式）时才退回整张解码，像素先放这里等建纹理。 */
        var image: NativeImage? = null
        var texture: DynamicTexture? = null
        var registered: Identifier? = null

        /** 解码失败过就别每帧再试：坏图通常整份资源都坏，重试只会白读盘。 */
        var decodeFailed = false
    }

    private val cache = HashMap<Identifier, Entry?>()
    private val textureNames = AtomicInteger()

    /** 把文档里的相对路径解析成资源 id。绝对形式（`ns:path`）原样使用。 */
    fun resolve(docPath: String, src: String): Identifier? {
        val trimmed = src.trim().substringBefore(' ').substringBefore('#')
        if (trimmed.isEmpty()) return null
        if (trimmed.contains(':')) {
            return runCatching { Identifier.parse(trimmed) }.getOrNull()
        }
        val folder = docPath.substringBeforeLast('/', "")
        val joined = if (folder.isEmpty()) trimmed else "$folder/$trimmed"
        val normalized = normalize(joined) ?: return null
        return Identifier.fromNamespaceAndPath("graft", normalized)
    }

    /** 读一张图的像素尺寸；读失败会缓存成 null，避免每帧重试。 */
    fun size(id: Identifier): Pair<Int, Int>? {
        val entry = entry(id) ?: return null
        return entry.width to entry.height
    }

    /** 拿到可绘制的纹理 id，第一次调用时才会真正解码并上传显存。 */
    fun texture(id: Identifier): Identifier? {
        val entry = entry(id) ?: return null
        entry.registered?.let { return it }
        if (entry.decodeFailed) return null
        val image = entry.image ?: decode(id) ?: run {
            entry.decodeFailed = true
            return null
        }
        val minecraft = Minecraft.getInstance()
        val texture = DynamicTexture({ "graft docs image ${entry.id}" }, image)
        texture.upload()
        val name = Identifier.fromNamespaceAndPath(
            "graft",
            "docs_image/${textureNames.incrementAndGet()}",
        )
        minecraft.textureManager.register(name, texture)
        entry.image = null
        entry.texture = texture
        entry.registered = name
        return name
    }

    /** 资源包重载或退出界面时清掉，下次用新内容重建。 */
    fun clear() {
        cache.values.filterNotNull().forEach { entry ->
            // release 内部已经 close 过纹理，这里只再管还没上传成纹理的原图。
            entry.registered?.let { minecraft().textureManager.release(it) }
            entry.image?.close()
            entry.texture = null
            entry.registered = null
            entry.image = null
        }
        cache.clear()
    }

    private fun entry(id: Identifier): Entry? {
        if (cache.containsKey(id)) return cache[id]
        val entry = read(id)
        cache[id] = entry
        return entry
    }

    private fun read(id: Identifier): Entry? {
        val resource = runCatching {
            minecraft().resourceManager.getResource(id).orElse(null)
        }.getOrNull() ?: return null
        val header = runCatching { resource.open().use { readHeader(it) } }.getOrNull()
        if (header != null) return Entry(id, header.first, header.second)
        // 认不出的格式：整张解一次，像素留着建纹理
        val image = runCatching { resource.open().use { NativeImage.read(it) } }.getOrNull() ?: return null
        return Entry(id, image.width, image.height).also { it.image = image }
    }

    private fun decode(id: Identifier): NativeImage? = runCatching {
        minecraft().resourceManager.getResource(id)
            .map { resource -> resource.open().use { NativeImage.read(it) } }
            .orElse(null)
    }.getOrNull()

    /**
     * 只读文件头拿宽高。
     *
     * 数据包里的图片基本只有 PNG，JPEG/GIF 顺带支持；认不出来返回 null，由调用方退回整张解码。
     */
    private fun readHeader(stream: InputStream): Pair<Int, Int>? {
        val head = ByteArray(HEADER_SIZE)
        var filled = 0
        while (filled < head.size) {
            val read = stream.read(head, filled, head.size - filled)
            if (read < 0) break
            filled += read
        }
        if (filled < 10) return null
        return when {
            isPng(head) && filled >= 24 -> beInt(head, 16) to beInt(head, 20)
            isGif(head) -> leShort(head, 6) to leShort(head, 8)
            isJpeg(head) -> jpegSize(head, filled)
            else -> null
        }
    }

    private fun isPng(data: ByteArray): Boolean =
        data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte() &&
                data[2] == 'N'.code.toByte() && data[3] == 'G'.code.toByte()

    private fun isGif(data: ByteArray): Boolean =
        data[0] == 'G'.code.toByte() && data[1] == 'I'.code.toByte() && data[2] == 'F'.code.toByte()

    private fun isJpeg(data: ByteArray): Boolean =
        data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte()

    /** 在 JPEG 的段里找 SOF，拿到高和宽。 */
    private fun jpegSize(data: ByteArray, length: Int): Pair<Int, Int>? {
        var index = 2
        while (index + 9 < length) {
            if (data[index] != 0xFF.toByte()) {
                index++
                continue
            }
            val marker = data[index + 1].toInt() and 0xFF
            when {
                marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7 -> index += 2
                marker == 0xFF -> index++
                else -> {
                    val segmentLength = beShort(data, index + 2)
                    if (segmentLength < 2) return null
                    val isStartOfFrame = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
                    if (isStartOfFrame) return beShort(data, index + 7) to beShort(data, index + 5)
                    index += 2 + segmentLength
                }
            }
        }
        return null
    }

    private fun beShort(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun beInt(data: ByteArray, offset: Int): Int =
        (beShort(data, offset) shl 16) or beShort(data, offset + 2)

    private fun leShort(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)

    private fun minecraft(): Minecraft = Minecraft.getInstance()

    /** 处理 `./` 和 `..`，越界（跑到资源根上面）就算失败。 */
    private fun normalize(path: String): String? {
        val out = ArrayList<String>()
        path.split('/').forEach { part ->
            when (part) {
                "", "." -> Unit
                ".." -> if (out.isEmpty()) return null else out.removeAt(out.size - 1)
                else -> out += part
            }
        }
        return out.joinToString("/").takeIf { it.isNotEmpty() }
    }

    private const val HEADER_SIZE = 4096
}

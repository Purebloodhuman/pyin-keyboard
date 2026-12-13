package org.pyin.keyboard

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

internal class OfflineTranslation(context: Context) {
    private val folder = File(context.noBackupFilesDir, "translation-$revision")
    private data class Asset(val name: String, val size: Long, val sha256: String)

    val ready: Boolean
        get() = assets.all { asset -> File(folder, asset.name).length() == asset.size } &&
            File(folder, "verified").isFile

    fun download() = synchronized(downloadLock) {
        if (ready) return@synchronized
        check(folder.isDirectory || folder.mkdirs())
        for (asset in assets) {
            val destination = File(folder, asset.name)
            val part = File(folder, "${asset.name}.part")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val connection = URL("$modelUrl/${asset.name}").openConnection().apply {
                    connectTimeout = 20_000
                    readTimeout = 30_000
                }
                connection.getInputStream().use { input ->
                    part.outputStream().buffered().use { output ->
                        val buffer = ByteArray(128 * 1024)
                        var received = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            check(received <= asset.size)
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                        check(received == asset.size)
                    }
                }
                check(digest.digest().joinToString("") { "%02x".format(it) } == asset.sha256)
                check(part.renameTo(destination))
            } finally {
                part.delete()
            }
        }
        File(folder, "verified").createNewFile()
        check(ready)
    }

    fun translate(text: String, cancelled: AtomicBoolean): String {
        check(ready)
        check(text.isNotBlank() && text.length <= maxDraftChars)
        if (cancelled.get()) return ""
        val header = RandomAccessFile(File(folder, "model.safetensors"), "r").use { weights ->
            val bytes = ByteArray(8).also(weights::readFully)
            val length = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).long
            check(length in 1..1_048_575)
            JSONObject(ByteArray(length.toInt()).also(weights::readFully).decodeToString())
        }
        val names = header.keys().asSequence().filter { it != "__metadata__" }.toList()
        val metadata = LongArray(names.size * 4)
        names.forEachIndexed { index, name ->
            val tensor = header.getJSONObject(name)
            check(tensor.getString("dtype") == "BF16")
            val shape = tensor.getJSONArray("shape")
            val offsets = tensor.getJSONArray("data_offsets")
            check(shape.length() in 1..2 && offsets.length() == 2)
            metadata[index * 4] = shape.getLong(0)
            metadata[index * 4 + 1] = if (shape.length() == 2) shape.getLong(1) else 0
            metadata[index * 4 + 2] = offsets.getLong(0)
            metadata[index * 4 + 3] = offsets.getLong(1)
        }
        System.loadLibrary("pyin_translation")
        val bytes = translateNative(folder.absolutePath, text.encodeToByteArray(),
            names.toTypedArray(), metadata, cancelled)
        if (cancelled.get()) return ""
        return checkNotNull(bytes).decodeToString().trim().also { check(it.isNotBlank()) }
    }

    private external fun translateNative(
        directory: String, text: ByteArray, names: Array<String>, metadata: LongArray, cancelled: AtomicBoolean
    ): ByteArray?

    companion object {
        const val maxDraftChars = 384
        private const val revision = "a54829110fb5e663fadd427c13270fde8636060c"
        private const val modelUrl = "https://huggingface.co/freococo/MyanmarTranslator-210M-Pro/resolve/$revision"
        private val downloadLock = Any()
        private val assets = listOf(
            Asset("tokenizer.model", 2_210_735, "abb0486c9edaaf32ee5b10074db0077263407d1fe4006c74ad2c6261285b6403"),
            Asset("model.safetensors", 421_812_880, "b5792cccff854efe02b92ee77817de84786ddcadb022a26bdfe9ee6c594a2349")
        )
    }
}

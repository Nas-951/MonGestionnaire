package com.monapp.gestionnaire

import android.os.ParcelFileDescriptor
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry as LaEntry
import java.io.File

/**
 * Lecture de presque toutes les archives grâce à libarchive :
 * RAR (4 et 5), 7z, ZIP, TAR, CAB, LHA, XAR, CPIO, DEB, RPM, ZST, LZ4...
 */
object LibArchiveSupport {

    private const val AE_IFMT_DIR = 0x4000   // dossier
    private const val AE_IFMT_REG = 0x8000   // fichier ordinaire

    private val filetypeMethod = runCatching {
        LaEntry::class.java.getMethod("filetype", java.lang.Long.TYPE)
    }.getOrNull()

    private val sizeMethod = runCatching {
        LaEntry::class.java.getMethod("size", java.lang.Long.TYPE)
    }.getOrNull()

    private fun fileType(entry: Long): Int? = try {
        filetypeMethod?.invoke(null, entry) as? Int
    } catch (_: Throwable) {
        null
    }

    private fun entrySize(entry: Long): Long = try {
        (sizeMethod?.invoke(null, entry) as? Long) ?: 0L
    } catch (_: Throwable) {
        0L
    }

    private fun toText(value: Any?): String? = when (value) {
        is String -> value
        is ByteArray -> String(value, Charsets.UTF_8)
        else -> null
    }

    private fun nameOf(entry: Long): String =
        toText(LaEntry.pathnameUtf8(entry)) ?: toText(LaEntry.pathname(entry)) ?: ""

    private fun open(file: File, password: String?): Long {
        val archive = Archive.readNew()
        try {
            runCatching { Archive.setCharset(archive, "UTF-8".toByteArray()) }
            Archive.readSupportFilterAll(archive)
            Archive.readSupportFormatAll(archive)
            if (!password.isNullOrEmpty()) {
                Archive.readAddPassphrase(archive, password.toByteArray())
            }
            Archive.readOpenFileName(archive, file.absolutePath.toByteArray(), 65536L)
        } catch (e: Throwable) {
            runCatching { Archive.free(archive) }
            throw e
        }
        return archive
    }

    private fun errorText(archive: Long): String? = try {
        Archive.errorString(archive)?.let { String(it, Charsets.UTF_8) }
    } catch (_: Throwable) {
        null
    }

    /** Vrai si au moins un fichier de l'archive est chiffré. */
    fun hasEncryptedEntries(file: File): Boolean {
        val archive = open(file, null)
        try {
            while (true) {
                val entry = Archive.readNextHeader(archive)
                if (entry == 0L) return false
                if (LaEntry.isEncrypted(entry)) return true
            }
        } finally {
            runCatching { Archive.free(archive) }
        }
    }

    /** Teste le mot de passe en lisant le début du premier fichier chiffré. */
    fun passwordOk(file: File, password: String): Boolean {
        val archive = open(file, password)
        try {
            val buf = java.nio.ByteBuffer.allocateDirect(64)
            while (true) {
                val entry = Archive.readNextHeader(archive)
                if (entry == 0L) return true
                val type = fileType(entry)
                if (type != null && (type and 0xF000) != AE_IFMT_REG) continue
                if (!LaEntry.isEncrypted(entry)) continue
                return try {
                    Archive.readData(archive, buf)
                    true
                } catch (e: Throwable) {
                    val m = (errorText(archive) ?: e.message ?: "")
                    !(m.contains("assphrase", true) || m.contains("assword", true) || m.contains("ecrypt", true))
                }
            }
        } finally {
            runCatching { Archive.free(archive) }
        }
    }

    fun list(file: File, password: String? = null): List<ArchiveEntry> {
        val archive = open(file, password)
        try {
            val out = ArrayList<ArchiveEntry>()
            while (true) {
                val entry = Archive.readNextHeader(archive)
                if (entry == 0L) break
                val name = nameOf(entry)
                if (name.isEmpty()) continue
                val type = fileType(entry)
                val isDir = (type != null && (type and 0xF000) == AE_IFMT_DIR) || name.endsWith("/")
                val isRegular = type == null || (type and 0xF000) == AE_IFMT_REG
                if (!isDir && !isRegular) continue
                out.add(ArchiveEntry(name, isDir, if (isDir) 0L else entrySize(entry)))
            }
            return out
        } catch (e: Throwable) {
            throw Exception(errorText(archive) ?: e.message ?: e.javaClass.simpleName, e)
        } finally {
            runCatching { Archive.free(archive) }
        }
    }

    fun extract(file: File, ctx: ExtractContext): Int {
        val archive = open(file, ctx.password)
        try {
            while (true) {
                ctx.abortIfCancelled()
                val entry = Archive.readNextHeader(archive)
                if (entry == 0L) break
                val name = nameOf(entry)
                if (name.isEmpty()) continue
                val type = fileType(entry)
                val isDir = (type != null && (type and 0xF000) == AE_IFMT_DIR) || name.endsWith("/")
                if (isDir) {
                    ctx.dir(name)
                    continue
                }
                if (type != null && (type and 0xF000) != AE_IFMT_REG) continue
                val out = ctx.fileFor(name) ?: continue
                try {
                    ParcelFileDescriptor.open(
                        out,
                        ParcelFileDescriptor.MODE_WRITE_ONLY or
                            ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_TRUNCATE
                    ).use { pfd -> Archive.readDataIntoFd(archive, pfd.fd) }
                } catch (e: Throwable) {
                    out.delete()
                    throw e
                }
                ctx.done(name)
            }
            return ctx.count
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw Exception(errorText(archive) ?: e.message ?: e.javaClass.simpleName, e)
        } finally {
            runCatching { Archive.free(archive) }
        }
    }
}

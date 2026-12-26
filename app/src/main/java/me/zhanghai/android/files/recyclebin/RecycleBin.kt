/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.recyclebin

import android.os.AsyncTask
import java8.nio.file.FileVisitResult
import java8.nio.file.Files
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.SimpleFileVisitor
import java8.nio.file.StandardCopyOption
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.createDirectories
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

object RecycleBin {
    private const val RECYCLE_BIN_DIR_NAME = "recycle_bin"
    private const val ITEMS_DIR_NAME = "items"
    private const val METADATA_DIR_NAME = "metadata"
    private const val NO_MEDIA_FILE_NAME = ".nomedia"
    private const val METADATA_EXTENSION = ".json"

    private const val KEY_ID = "id"
    private const val KEY_ORIGINAL_PATH = "originalPath"
    private const val KEY_NAME = "name"
    private const val KEY_IS_DIRECTORY = "isDirectory"
    private const val KEY_SIZE = "size"
    private const val KEY_DELETED_AT_MILLIS = "deletedAtMillis"

    private val lock = Any()

    private val rootDir: File
        get() = File(application.getExternalFilesDir(null) ?: application.filesDir, RECYCLE_BIN_DIR_NAME)

    private val itemsDir: File
        get() = File(rootDir, ITEMS_DIR_NAME)

    private val metadataDir: File
        get() = File(rootDir, METADATA_DIR_NAME)

    private fun ensureInitialized() {
        val root = rootDir
        if (!root.exists()) {
            root.mkdirs()
        }
        val noMedia = File(root, NO_MEDIA_FILE_NAME)
        if (!noMedia.exists()) {
            try {
                noMedia.createNewFile()
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }
        val items = itemsDir
        if (!items.exists()) {
            items.mkdirs()
        }
        val metadata = metadataDir
        if (!metadata.exists()) {
            metadata.mkdirs()
        }
    }

    fun getTrashedFile(id: String): File = File(itemsDir, id)

    fun getTrashedPath(id: String): Path = Paths.get(getTrashedFile(id).absolutePath)

    private fun getMetadataFile(id: String): File = File(metadataDir, "$id$METADATA_EXTENSION")

    fun isEnabled(): Boolean = Settings.RECYCLE_BIN_ENABLED.valueCompat

    fun getRetentionDays(): Int =
        RecycleBinRetention.parseRetentionDays(Settings.RECYCLE_BIN_RETENTION_DAYS.valueCompat)

    fun isInRecycleBin(path: Path): Boolean {
        if (!path.isLinuxPath) {
            return false
        }
        return try {
            val rootCanonical = rootDir.canonicalPath
            val pathCanonical = File(path.toString()).canonicalPath
            pathCanonical == rootCanonical ||
                pathCanonical.startsWith("$rootCanonical${File.separator}")
        } catch (e: IOException) {
            val rootAbsolute = rootDir.absolutePath
            val pathAbsolute = path.toString()
            pathAbsolute == rootAbsolute ||
                pathAbsolute.startsWith("$rootAbsolute${File.separator}")
        }
    }

    fun shouldRecycle(path: Path): Boolean =
        isEnabled() && path.isLinuxPath && !isInRecycleBin(path)

    @Throws(IOException::class)
    fun moveToRecycleBin(path: Path): RecycleBinItem {
        val attributes = path.readAttributes(
            BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS
        )
        val isDirectory = attributes.isDirectory
        val name = path.fileName?.toString() ?: path.toString()
        val originalPath = path.toString()
        val size = if (isDirectory) computeDirectorySize(path) else attributes.size()
        val id = UUID.randomUUID().toString()
        synchronized(lock) {
            ensureInitialized()
        }
        val trashedPath = getTrashedPath(id)
        movePath(path, trashedPath)
        val item = RecycleBinItem(
            id = id,
            originalPath = originalPath,
            name = name,
            isDirectory = isDirectory,
            size = size,
            deletedAtMillis = System.currentTimeMillis()
        )
        synchronized(lock) {
            writeMetadata(item)
        }
        RecycleBinLiveData.postRefresh()
        return item
    }

    @Throws(IOException::class)
    fun restore(item: RecycleBinItem): Path {
        val trashedPath = getTrashedPath(item.id)
        if (!trashedPath.exists(LinkOption.NOFOLLOW_LINKS)) {
            synchronized(lock) {
                getMetadataFile(item.id).delete()
            }
            RecycleBinLiveData.postRefresh()
            throw IOException("Trashed file no longer exists: ${item.name}")
        }
        val desiredTarget = Paths.get(item.originalPath)
        desiredTarget.parent?.let { parent ->
            if (!parent.exists(LinkOption.NOFOLLOW_LINKS)) {
                parent.createDirectories()
            }
        }
        val targetPath = RecycleBinRetention.resolveNonConflictingPath(desiredTarget) {
            it.exists(LinkOption.NOFOLLOW_LINKS)
        }
        movePath(trashedPath, targetPath)
        synchronized(lock) {
            getMetadataFile(item.id).delete()
        }
        RecycleBinLiveData.postRefresh()
        return targetPath
    }

    @Throws(IOException::class)
    fun deletePermanently(item: RecycleBinItem) {
        val trashedPath = getTrashedPath(item.id)
        if (trashedPath.exists(LinkOption.NOFOLLOW_LINKS)) {
            deleteRecursively(trashedPath)
        }
        synchronized(lock) {
            getMetadataFile(item.id).delete()
        }
        RecycleBinLiveData.postRefresh()
    }

    @Throws(IOException::class)
    fun restoreAll(items: List<RecycleBinItem>): Int {
        var count = 0
        for (item in items) {
            restore(item)
            count++
        }
        return count
    }

    @Throws(IOException::class)
    fun deleteAllPermanently(items: List<RecycleBinItem>): Int {
        var count = 0
        for (item in items) {
            deletePermanently(item)
            count++
        }
        return count
    }

    @Throws(IOException::class)
    fun empty() {
        val items = loadItems(purgeExpired = false)
        for (item in items) {
            val trashedPath = getTrashedPath(item.id)
            if (trashedPath.exists(LinkOption.NOFOLLOW_LINKS)) {
                deleteRecursively(trashedPath)
            }
            synchronized(lock) {
                getMetadataFile(item.id).delete()
            }
        }
        // Clean up any orphaned files in itemsDir/metadataDir.
        synchronized(lock) {
            itemsDir.listFiles()?.forEach { file ->
                try {
                    deleteRecursively(Paths.get(file.absolutePath))
                } catch (e: IOException) {
                    e.printStackTrace()
                }
            }
            metadataDir.listFiles()?.forEach { it.delete() }
        }
        RecycleBinLiveData.postRefresh()
    }

    fun loadItems(
        purgeExpired: Boolean = true,
        retentionDays: Int = getRetentionDays()
    ): List<RecycleBinItem> {
        val nowMillis = System.currentTimeMillis()
        val items = mutableListOf<RecycleBinItem>()
        val metadataFiles = synchronized(lock) {
            ensureInitialized()
            metadataDir.listFiles { file ->
                file.isFile && file.name.endsWith(METADATA_EXTENSION)
            }?.toList() ?: emptyList()
        }
        for (metadataFile in metadataFiles) {
            val item = readMetadata(metadataFile)
            if (item == null) {
                metadataFile.delete()
                continue
            }
            val trashedPath = getTrashedPath(item.id)
            if (!trashedPath.exists(LinkOption.NOFOLLOW_LINKS)) {
                metadataFile.delete()
                continue
            }
            if (purgeExpired &&
                RecycleBinRetention.isExpired(item.deletedAtMillis, retentionDays, nowMillis)
            ) {
                try {
                    deleteRecursively(trashedPath)
                    metadataFile.delete()
                } catch (e: IOException) {
                    e.printStackTrace()
                    items.add(item)
                }
                continue
            }
            items.add(item)
        }
        items.sortByDescending { it.deletedAtMillis }
        return items
    }

    fun purgeExpiredAsync() {
        val retentionDays = getRetentionDays()
        AsyncTask.THREAD_POOL_EXECUTOR.execute {
            loadItems(purgeExpired = true, retentionDays = retentionDays)
            RecycleBinLiveData.postRefresh()
        }
    }

    private fun computeDirectorySize(directory: Path): Long {
        var totalSize = 0L
        try {
            Files.walkFileTree(directory, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    totalSize += attrs.size()
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                    FileVisitResult.CONTINUE
            })
        } catch (e: IOException) {
            e.printStackTrace()
        }
        return totalSize
    }

    @Throws(IOException::class)
    private fun movePath(source: Path, target: Path) {
        try {
            source.moveTo(target, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.ATOMIC_MOVE)
            return
        } catch (e: IOException) {
            // Fall back to recursive copy + delete (e.g., across mount points).
        }
        Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
            @Throws(IOException::class)
            override fun preVisitDirectory(
                directory: Path,
                attrs: BasicFileAttributes
            ): FileVisitResult {
                val relative = source.relativize(directory)
                val targetDir = if (relative.toString().isEmpty()) target else target.resolve(relative)
                if (!targetDir.exists(LinkOption.NOFOLLOW_LINKS)) {
                    targetDir.createDirectories()
                }
                return FileVisitResult.CONTINUE
            }

            @Throws(IOException::class)
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                val relative = source.relativize(file)
                val targetFile = if (relative.toString().isEmpty()) target else target.resolve(relative)
                try {
                    file.copyTo(
                        targetFile, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES
                    )
                } catch (e: IOException) {
                    file.copyTo(targetFile, LinkOption.NOFOLLOW_LINKS)
                }
                return FileVisitResult.CONTINUE
            }
        })
        deleteRecursively(source)
    }

    @Throws(IOException::class)
    private fun deleteRecursively(path: Path) {
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            @Throws(IOException::class)
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                file.delete()
                return FileVisitResult.CONTINUE
            }

            @Throws(IOException::class)
            override fun postVisitDirectory(directory: Path, exc: IOException?): FileVisitResult {
                if (exc != null) {
                    throw exc
                }
                directory.delete()
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun writeMetadata(item: RecycleBinItem) {
        val json = JSONObject().apply {
            put(KEY_ID, item.id)
            put(KEY_ORIGINAL_PATH, item.originalPath)
            put(KEY_NAME, item.name)
            put(KEY_IS_DIRECTORY, item.isDirectory)
            put(KEY_SIZE, item.size)
            put(KEY_DELETED_AT_MILLIS, item.deletedAtMillis)
        }
        getMetadataFile(item.id).writeText(json.toString())
    }

    private fun readMetadata(file: File): RecycleBinItem? =
        try {
            val json = JSONObject(file.readText())
            RecycleBinItem(
                id = json.getString(KEY_ID),
                originalPath = json.getString(KEY_ORIGINAL_PATH),
                name = json.getString(KEY_NAME),
                isDirectory = json.getBoolean(KEY_IS_DIRECTORY),
                size = json.getLong(KEY_SIZE),
                deletedAtMillis = json.getLong(KEY_DELETED_AT_MILLIS)
            )
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
}

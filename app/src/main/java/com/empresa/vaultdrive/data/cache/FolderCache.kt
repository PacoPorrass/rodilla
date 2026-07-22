package com.empresa.vaultdrive.data.cache

import com.empresa.vaultdrive.data.model.FileItem

object FolderCache {
    private const val TTL_MS = 3 * 60 * 1000L

    private class Entry(val items: List<FileItem>, val ts: Long)  // private class, no data class
    private val map = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private const val MAX_ENTRIES = 30

    private fun key(folderId: String, driveId: String?) = "${driveId ?: "null"}:$folderId"

    fun get(folderId: String, driveId: String?): List<FileItem>? {
        val e = map[key(folderId, driveId)] ?: return null
        if (System.currentTimeMillis() - e.ts > TTL_MS) {
            map.remove(key(folderId, driveId))
            return null
        }
        return e.items
    }

    fun put(folderId: String, driveId: String?, items: List<FileItem>) {
        if (map.size >= MAX_ENTRIES) map.remove(map.keys.first())
        map[key(folderId, driveId)] = Entry(items, System.currentTimeMillis())
    }

    fun invalidate(folderId: String, driveId: String?) {
        map.remove(key(folderId, driveId))
    }

    fun invalidateAll() {
        map.clear()
    }
}

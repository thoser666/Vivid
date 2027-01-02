package com.vivid.feature.streaming

import java.io.File

/**
 * Verwaltet die gespeicherten Replay-Dateien der Replay-Bibliothek:
 * Auflisten, gezielt Löschen und Alles-Löschen. Das Löschen ist auf Dateien
 * im Replay-Verzeichnis beschränkt — Pfade außerhalb werden abgelehnt.
 *
 * Die Klasse enthält keine Android-Abhängigkeiten und ist vollständig
 * per Unit-Test prüfbar.
 */
class ReplayLibrary(
    private val storage: ReplayStorage,
    private val thumbnails: ReplayThumbnailStore? = null,
    private val highlights: HighlightStore? = null,
) {

    /** Alle gespeicherten Replays, neueste zuerst. */
    fun items(): List<File> = storage.list()

    /** Number of persisted highlight marks for one recording. */
    fun highlightCount(file: File): Int = highlights?.load(file)?.size ?: 0

    /**
     * Löscht ein einzelnes Replay. Aus Sicherheitsgründen werden nur Dateien
     * innerhalb des Replay-Verzeichnisses akzeptiert. Das zugehörige Thumbnail
     * wird mitgelöscht.
     *
     * @return true, wenn die Datei gelöscht wurde (oder fehlte).
     */
    fun delete(file: File): Boolean {
        if (!isInsideStorage(file)) return false
        thumbnails?.deleteThumbnail(file)
        highlights?.delete(file)
        return if (file.exists()) file.delete() else true
    }

    /**
     * Löscht alle Replays und gibt die Anzahl der gelöschten Dateien zurück.
     * Dateien, die sich nicht löschen ließen, werden ignoriert (nicht gezählt).
     * Die zugehörigen Thumbnails werden ebenfalls entfernt.
     */
    fun deleteAll(): Int {
        var deleted = 0
        items().forEach { file ->
            thumbnails?.deleteThumbnail(file)
            highlights?.delete(file)
            if (file.delete()) deleted++
        }
        return deleted
    }

    private fun isInsideStorage(file: File): Boolean {
        val dir = storage.directory.canonicalFile
        val target = file.canonicalFile
        return target.parentFile == dir
    }
}

package dev.highlights.core.io

import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/** Remplacement d'un fichier par sa copie temporaire, sans instant où il n'existe plus. */
object AtomicFiles {
    /**
     * Met [tmp] à la place de [target]. Sous Windows, `Files.move(REPLACE_EXISTING)` sans `ATOMIC_MOVE` efface d'abord
     * la cible puis renomme : un lecteur qui passe entre les deux ne trouve plus le fichier (la bibliothèque cachait
     * alors une analyse dont la session se réécrivait : test du dossier surveillé en échec sur la CI de la 1.8.0).
     * `ATOMIC_MOVE` remplace d'un coup (MoveFileEx) ; repli sur le déplacement simple si le volume ne le permet pas.
     */
    fun replace(tmp: Path, target: Path) {
        var attempt = 0
        while (true) {
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                return
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
                return
            } catch (e: AccessDeniedException) {
                // Windows refuse de remplacer un fichier qu'un autre fil tient ouvert à cet instant (lecture de
                // l'index, test d'existence) : il le relâche en quelques millisecondes (AtomicFilesTest).
                if (++attempt >= RETRIES) throw e
                Thread.sleep(RETRY_DELAY_MS)
            }
        }
    }

    /**
     * [file] existe-t-il ? `isRegularFile()` répond non dès que Windows refuse de le lire, ce qui arrive un instant pendant
     * un remplacement : un échec isolé sur la CI, des dizaines de milliers de lectures plus tard (29/12). L'index des
     * analyses passait alors pour absent, et l'écriture suivante l'aurait vidé. Un refus est donc redemandé, et une absence
     * confirmée une fois avant d'y croire.
     */
    fun exists(file: Path): Boolean {
        var absent = 0
        repeat(RETRIES) {
            try {
                return Files.readAttributes(file, BasicFileAttributes::class.java).isRegularFile
            } catch (e: NoSuchFileException) {
                if (++absent >= 2) return false
            } catch (e: AccessDeniedException) {
                // Remplacement en cours : redemandé.
            } catch (e: java.io.IOException) {
                return false
            }
            Thread.sleep(RETRY_DELAY_MS)
        }
        return false
    }

    private const val RETRIES = 100
    private const val RETRY_DELAY_MS = 5L
}

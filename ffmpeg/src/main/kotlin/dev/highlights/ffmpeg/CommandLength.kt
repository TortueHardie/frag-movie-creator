package dev.highlights.ffmpeg

import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.exists

/**
 * Windows refuse de lancer une commande de plus de 32 767 caractères : un montage de 177 plans, une entrée par plan au
 * chemin complet, en demandait 34 000 et ne sortait pas (30/12). Trop longue, la commande part du dossier où sont le
 * plus de ses fichiers, qui n'y sont plus que des noms courts ; les autres chemins deviennent absolus.
 */
internal object CommandLength {
    const val LIMIT = 30_000

    /** Dossier de travail du process (null : celui de l'application) et arguments. */
    data class Launch(val directory: Path?, val args: List<String>)

    fun fit(exe: String, args: List<String>, limit: Int = LIMIT): Launch {
        // Chaque argument compte son espace et ses guillemets éventuels.
        if (exe.length + args.sumOf { it.length + 3 } <= limit) return Launch(null, args)
        val files = args.map(::file)
        val directory = files.mapNotNull { it?.takeIf(Path::isAbsolute)?.parent }.groupingBy { it }.eachCount()
            .maxByOrNull { (dir, count) -> dir.toString().length * count }?.key ?: return Launch(null, args)
        return Launch(
            directory,
            args.mapIndexed { i, arg ->
                val file = files[i]
                when {
                    file == null -> if (i == args.lastIndex) output(arg) else arg
                    file.isAbsolute -> if (file.parent == directory) file.fileName.toString() else arg
                    else -> file.toAbsolutePath().toString()
                }
            },
        )
    }

    /** [arg] s'il désigne un fichier présent ; une option, un filtre ou un nombre n'en est pas un. */
    private fun file(arg: String): Path? =
        if (arg.isEmpty() || arg.startsWith("-")) null else path(arg)?.takeIf { it.exists() }

    /** La sortie n'existe pas encore : relative, elle partirait dans le dossier de travail. */
    private fun output(arg: String): String =
        if (arg.startsWith("-") || ':' in arg) arg else path(arg)?.toAbsolutePath()?.toString() ?: arg

    private fun path(arg: String): Path? = try { Path(arg) } catch (_: InvalidPathException) { null }
}

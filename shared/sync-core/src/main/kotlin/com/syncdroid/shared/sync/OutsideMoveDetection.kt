package com.syncdroid.shared.sync

/** A path's content as one folder scan saw it, or as the index last recorded it. */
data class ScannedContent(
    val relativePath: String,
    val contentSha256: String,
    val sizeBytes: Long,
)

/**
 * Finds files that were renamed or moved outside the app between two scans.
 *
 * A rename looks like one path disappearing and another appearing with the same content. When a
 * missing file is kept on other devices ("removed from this device only"), treating a rename that
 * way would leave the old name everywhere else and copy the new one beside it, so callers delete
 * each returned old path across the mesh instead.
 *
 * Pairs are one-to-one. Empty files and files without a hash are never paired, because identical
 * empty content says nothing about where a file went. When several candidates share content, a
 * candidate with the same file name is preferred, then one in the same parent folder, then path
 * order, so the result does not depend on scan order.
 *
 * @return old path to new path for every detected move.
 */
fun detectOutsideMoves(
    missing: Collection<ScannedContent>,
    appeared: Collection<ScannedContent>,
): Map<String, String> {
    fun key(entry: ScannedContent) = entry.contentSha256.lowercase() to entry.sizeBytes
    fun eligible(entry: ScannedContent) = entry.sizeBytes > 0 && entry.contentSha256.isNotBlank()
    val candidates = appeared.filter(::eligible).groupBy(::key)
    val moves = sortedMapOf<String, String>()
    for ((content, gone) in missing.filter(::eligible).groupBy(::key)) {
        val olds = gone.map(ScannedContent::relativePath).sorted().toMutableList()
        val news = candidates[content].orEmpty().map(ScannedContent::relativePath).sorted().toMutableList()
        val rules = listOf<(String, String) -> Boolean>(
            { old, new -> fileName(old) == fileName(new) },
            { old, new -> parentPath(old) == parentPath(new) },
            { _, _ -> true },
        )
        for (rule in rules) {
            for (old in olds.toList()) {
                val match = news.firstOrNull { rule(old, it) } ?: continue
                news.remove(match); olds.remove(old)
                moves[old] = match
            }
        }
    }
    return moves
}

private fun fileName(path: String) = path.substringAfterLast('/')
private fun parentPath(path: String) = path.substringBeforeLast('/', "")

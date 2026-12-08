package app.index.files.ui

import androidx.appcompat.app.AlertDialog
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.Loc
import app.index.files.data.Root
import app.index.files.data.Roots
import app.index.files.data.VaultSource
import app.index.files.security.VaultEntry

/**
 * Excluir itens de pastas diferentes de uma vez (pesquisa, sorteio com subpastas, duplicados).
 * Cada item precisa de [FileItem.rootId], [FileItem.parentId] e [FileItem.parentPath].
 */
object ScatterDelete {

    fun key(it: FileItem) = "${it.rootId}:${it.id}"

    /**
     * Confirma e apaga. [onDone] recebe as chaves ([key]) do que saiu de fato; não é chamado se a
     * pessoa cancelar.
     */
    fun confirm(main: MainActivity, items: List<FileItem>, vault: VaultEntry? = null, onDone: (Set<String>) -> Unit) {
        if (items.isEmpty()) return
        val roots = HashMap<Long, Root>()
        for (it in items) {
            if (it.rootId !in roots) roots[it.rootId] = Roots.get(main, it.rootId) ?: return
        }
        // Pasta local só com leitura (adicionada antes da fase 7): explica e reabre o seletor.
        roots.values.firstOrNull { !Roots.canWrite(main, it) }?.let { rr ->
            AlertDialog.Builder(main)
                .setTitle(R.string.write_needed_title)
                .setMessage(R.string.write_needed_msg)
                .setPositiveButton(R.string.write_needed_continue) { _, _ -> main.readd(rr) }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        val anyDrive = roots.values.any { it.isDrive }
        AlertDialog.Builder(main)
            .setTitle(main.resources.getQuantityString(R.plurals.delete_title, items.size, items.size))
            .setMessage(if (anyDrive && roots.values.all { it.isDrive }) R.string.delete_drive_msg else R.string.delete_local_msg)
            .setPositiveButton(R.string.delete) { _, _ -> run(main, items, roots, vault, onDone) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun run(main: MainActivity, items: List<FileItem>, roots: Map<Long, Root>, vault: VaultEntry?, onDone: (Set<String>) -> Unit) {
        val sources = roots.mapValues { (_, r) -> Roots.source(main, r).let { base -> vault?.let { VaultSource(base, it) } ?: base } }
        val groups = items.groupBy { it.rootId to it.parentId }.map { (k, list) ->
            val r = roots.getValue(k.first)
            Loc(r, sources.getValue(k.first), k.second, list.first().parentPath, vault) to list
        }
        var deleted: Set<String> = emptySet()
        OpRunner.run(main, R.string.op_deleting, { ops ->
            ops.deleteScattered(groups).also { deleted = HashSet(ops.deleted) }
        }) { onDone(deleted) }
    }
}

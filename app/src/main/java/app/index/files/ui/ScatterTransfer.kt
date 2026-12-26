package app.index.files.ui

import androidx.appcompat.app.AlertDialog
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileOps
import app.index.files.data.Loc
import app.index.files.data.Root
import app.index.files.data.Roots
import app.index.files.data.VaultSource
import app.index.files.security.VaultEntry

/**
 * Copiar ou mover para outra pasta itens de pastas diferentes de uma vez (pesquisa e sorteio).
 * Cada item precisa de [FileItem.rootId], [FileItem.parentId] e [FileItem.parentPath], como no
 * [ScatterDelete]. O destino é escolhido no seletor de pastas; cada pasta de origem é um
 * [FileOps.transfer] (Drive → Drive só troca de pasta no servidor; entre aparelho e Drive copia
 * e, ao mover, apaga a origem depois que a cópia terminou).
 */
object ScatterTransfer {

    /**
     * Escolhe o destino e copia/move. [onDone] recebe as chaves ([ScatterDelete.key]) do que foi
     * movido de fato (vazio ao copiar); não é chamado se a pessoa cancelar.
     */
    fun start(main: MainActivity, items: List<FileItem>, move: Boolean, vault: VaultEntry? = null, onDone: (Set<String>) -> Unit) {
        if (items.isEmpty()) return
        val roots = HashMap<Long, Root>()
        for (it in items) {
            if (it.rootId !in roots) roots[it.rootId] = Roots.get(main, it.rootId) ?: return
        }
        // Mover apaga da origem: pasta local só com leitura explica e reabre o seletor.
        if (move) roots.values.firstOrNull { !Roots.canWrite(main, it) }?.let { rr ->
            AlertDialog.Builder(main)
                .setTitle(R.string.write_needed_title)
                .setMessage(R.string.write_needed_msg)
                .setPositiveButton(R.string.write_needed_continue) { _, _ -> main.readd(rr) }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        DestPicker.pick(
            main, android = false,
            title = if (move) R.string.move_to_title else R.string.copy_to_title,
            here = if (move) R.string.move_here else R.string.copy_here,
            locked = true,
        ) { d -> run(main, items, roots, vault, move, d, onDone) }
    }

    private fun run(
        main: MainActivity, items: List<FileItem>, roots: Map<Long, Root>, vault: VaultEntry?, move: Boolean,
        d: app.index.files.data.dl.Downloads.Dest, onDone: (Set<String>) -> Unit,
    ) {
        val toRoot = Roots.get(main, d.root) ?: return
        val ids = d.ids.split('\n')
        // Destino numa pasta bloqueada: índice e miniaturas cifrados dela.
        val toVault = d.vault?.let { app.index.files.security.Vault.entry(main, it) ?: return }
        val toSrc = Roots.source(main, toRoot).let { b -> toVault?.let { VaultSource(b, it) } ?: b }
        val to = Loc(toRoot, toSrc, ids.last(), d.names.split('\n').drop(1).joinToString("/"), toVault)
        val sources = roots.mapValues { (_, r) -> Roots.source(main, r).let { base -> vault?.let { VaultSource(base, it) } ?: base } }
        val groups = items.groupBy { it.rootId to it.parentId }.map { (k, list) ->
            Loc(roots.getValue(k.first), sources.getValue(k.first), k.second, list.first().parentPath, vault) to list
        }
        var moved: Set<String> = emptySet()
        OpRunner.run(main, if (move) R.string.op_moving else R.string.op_copying, { ops ->
            var res: FileOps.Result? = null
            for ((from, list) in groups) {
                res = ops.transfer(from, list, to, move, ids)
                if (res.cancelled) break
            }
            moved = HashSet(ops.moved)
            res!!
        }) { onDone(moved) }
    }
}

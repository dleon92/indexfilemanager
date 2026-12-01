package app.index.files.data.music

import android.content.Context
import app.index.files.R

/**
 * Ordem das listas de músicas do Index Music (todas as músicas, escolha para playlist, página da
 * playlist). A escolha fica guardada por lista.
 */
object MusicSort {
    /** Ordem em que entraram na playlist. */
    const val PLAYLIST = 0
    /** Últimas que entraram na playlist primeiro. */
    const val PLAYLIST_NEWEST = 1
    const val TITLE = 2
    const val ARTIST = 3
    const val ALBUM = 4
    /** Arquivos mais novos primeiro (adicionados por último às pastas). */
    const val ADDED = 5

    /** Opções das listas da biblioteca. */
    val LIBRARY = intArrayOf(TITLE, ARTIST, ALBUM, ADDED)
    /** Opções da página da playlist. */
    val PLAYLIST_MODES = intArrayOf(PLAYLIST, PLAYLIST_NEWEST, TITLE, ARTIST, ALBUM, ADDED)

    fun label(mode: Int) = when (mode) {
        PLAYLIST -> R.string.sort_playlist
        PLAYLIST_NEWEST -> R.string.sort_playlist_newest
        ARTIST -> R.string.sort_artist
        ALBUM -> R.string.sort_album
        ADDED -> R.string.sort_added
        else -> R.string.sort_title
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("music_sort", Context.MODE_PRIVATE)

    fun get(ctx: Context, list: String, def: Int): Int = prefs(ctx).getInt(list, def)

    fun set(ctx: Context, list: String, mode: Int) = prefs(ctx).edit().putInt(list, mode).apply()

    private val byTitle = compareBy<MTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
    private val inAlbum = compareBy<MTrack>({ it.discNo }, { it.trackNo }).then(byTitle)

    /** [items] na ordem da playlist (ou da consulta); [key] tira a música de cada item. */
    fun <T> sort(items: List<T>, mode: Int, key: (T) -> MTrack): List<T> = when (mode) {
        PLAYLIST -> items
        PLAYLIST_NEWEST -> items.asReversed()
        ARTIST -> items.sortedWith(
            compareBy<T, String>(String.CASE_INSENSITIVE_ORDER) { key(it).mainArtist.ifEmpty { key(it).artist }.ifEmpty { "￿" } }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { key(it).album }
                .thenComparator { a, b -> inAlbum.compare(key(a), key(b)) },
        )
        ALBUM -> items.sortedWith(
            compareBy<T, String>(String.CASE_INSENSITIVE_ORDER) { key(it).album.ifEmpty { "￿" } }
                .thenComparator { a, b -> inAlbum.compare(key(a), key(b)) },
        )
        ADDED -> items.sortedWith(compareByDescending<T> { key(it).modified }.thenComparator { a, b -> byTitle.compare(key(a), key(b)) })
        else -> items.sortedWith { a, b -> byTitle.compare(key(a), key(b)) }
    }
}

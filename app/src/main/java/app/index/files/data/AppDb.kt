package app.index.files.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Banco único do app (SQLiteOpenHelper puro).
 * v1: pastas raiz permitidas + ordenação por pasta.
 * v2: cache de listagem ("files" + "folders_cached"), base do índice de busca da fase 3.
 * v3: folders_cached.dir_mtime (indexação incremental).
 * v4: roots.indexed_at (Drive).
 * v5: player de áudio (playlists, músicas das playlists e pastas de leitura).
 * v6: página de músicas (tags das músicas, histórico de reprodução, dados de fontes públicas).
 * v7: "Manter offline" do Drive (marcações e cópias locais).
 * v8: gênero das músicas e playlists automáticas por gênero.
 */
class AppDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "index.db", null, 17) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE roots(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source TEXT NOT NULL,
                uri TEXT NOT NULL,
                doc_id TEXT NOT NULL,
                name TEXT NOT NULL,
                alias TEXT NOT NULL,
                item_count INTEGER NOT NULL DEFAULT -1,
                created INTEGER NOT NULL)""",
        )
        db.execSQL(
            """CREATE TABLE folder_prefs(
                folder_key TEXT PRIMARY KEY,
                sort_by INTEGER NOT NULL,
                sort_asc INTEGER NOT NULL,
                dirs_first INTEGER NOT NULL)""",
        )
        createV2(db)
        createV3(db)
        createV4(db)
        createV5(db)
        createV6(db)
        createV7(db)
        createV8(db)
        createV9(db)
        createV12(db)
        createV13(db)
        createV14(db)
        createV15(db)
        createV16(db)
        createV17(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createV2(db)
        if (oldVersion < 3) createV3(db)
        if (oldVersion < 4) createV4(db)
        if (oldVersion < 5) createV5(db)
        if (oldVersion < 6) createV6(db)
        if (oldVersion < 7) createV7(db)
        if (oldVersion < 8) createV8(db)
        if (oldVersion < 9) createV9(db)
        if (oldVersion < 10) createV10(db)
        if (oldVersion < 11) createV11(db)
        if (oldVersion < 12) createV12(db)
        if (oldVersion < 13) createV13(db)
        if (oldVersion < 14) createV14(db)
        if (oldVersion < 15) createV15(db)
        if (oldVersion < 16) createV16(db)
        if (oldVersion < 17) createV17(db)
    }

    /**
     * Player de áudio. Música = raiz + id do arquivo (root_id 0: arquivo de outro app, pela Uri).
     * Pastas de leitura = pastas cujas músicas (com subpastas) formam a biblioteca do player.
     */
    /**
     * Página de músicas: tags lidas das músicas das pastas de leitura (artista, álbum, faixa,
     * duração, capa), cada vez que uma música tocou e o que veio de fontes públicas (fotos de
     * artistas, capas, biografia), com a data da consulta.
     */
    private fun createV6(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE music_tracks(
                root_id INTEGER NOT NULL,
                doc_id TEXT NOT NULL,
                name TEXT NOT NULL,
                mime TEXT NOT NULL,
                size INTEGER NOT NULL,
                modified INTEGER NOT NULL,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                main_artist TEXT NOT NULL,
                artist_key TEXT NOT NULL,
                album TEXT NOT NULL,
                album_artist TEXT NOT NULL,
                album_key TEXT NOT NULL,
                year INTEGER NOT NULL,
                track_no INTEGER NOT NULL,
                disc_no INTEGER NOT NULL,
                duration INTEGER NOT NULL,
                art TEXT NOT NULL,
                folder_cover TEXT NOT NULL,
                PRIMARY KEY(root_id, doc_id)) WITHOUT ROWID""",
        )
        db.execSQL("CREATE INDEX music_tracks_artist ON music_tracks(artist_key)")
        db.execSQL("CREATE INDEX music_tracks_album ON music_tracks(album_key)")
        db.execSQL(
            """CREATE TABLE music_plays(
                root_id INTEGER NOT NULL,
                doc_id TEXT NOT NULL,
                played_at INTEGER NOT NULL)""",
        )
        db.execSQL("CREATE INDEX music_plays_at ON music_plays(played_at)")
        db.execSQL(
            """CREATE TABLE music_web(
                key TEXT PRIMARY KEY,
                data TEXT NOT NULL,
                fetched_at INTEGER NOT NULL)""",
        )
    }

    /**
     * Drive offline: o que o usuário marcou (pasta com subpastas, ou arquivo) e cada arquivo
     * coberto por uma marcação, com o tamanho e a data da cópia local (-1 = ainda não baixado).
     */
    /**
     * Gênero: nomes para exibir ("Rock; Pop"), chaves para consulta (";rock;pop;") e de onde
     * veio (0 = não achou, 1 = tag, 2 = fonte pública). Playlists automáticas guardam a chave
     * do gênero e são refeitas a cada varredura. As músicas já lidas são lidas de novo.
     */
    private fun createV8(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE music_tracks ADD COLUMN genre TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE music_tracks ADD COLUMN genre_keys TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE music_tracks ADD COLUMN genre_src INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE music_tracks SET modified=-1")
        db.execSQL("ALTER TABLE playlists ADD COLUMN auto_genre TEXT NOT NULL DEFAULT ''")
    }

    /** v9: quando cada playlist tocou por último (a lista de playlists segue essa ordem). */
    private fun createV9(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE playlists ADD COLUMN played INTEGER NOT NULL DEFAULT 0")
    }

    /**
     * v10: músicas sem álbum ficaram com a capa embutida de outra música sem álbum (erro da
     * varredura). Tira essas capas e lê de novo as tags dessas músicas.
     */
    private fun createV10(db: SQLiteDatabase) {
        db.execSQL("UPDATE music_tracks SET art='', modified=-1 WHERE album_key=''")
    }

    /**
     * v11: banco criado do zero na v10 (dados do app limpos) ficou sem a coluna "played" das
     * playlists (faltava na criação) e o Index Music não abria. Acrescenta se faltar.
     */
    private fun createV11(db: SQLiteDatabase) {
        val has = db.rawQuery("PRAGMA table_info(playlists)", null).use { c ->
            var found = false
            while (c.moveToNext()) if (c.getString(1) == "played") found = true
            found
        }
        if (!has) createV9(db)
    }

    /**
     * v13: offline do Drive com a pasta de cada item e o tamanho no Drive (pastas parcialmente
     * offline e o andamento de cada pasta no gerenciador de downloads).
     */
    /**
     * v14: código do conteúdo (MD5 do Drive) de cada cópia offline. Troca de conteúdo com o mesmo
     * tamanho e data igual ou mais antiga (programas que mantêm a data do arquivo) também baixa
     * de novo. Cópias de antes ficam sem e adotam o código atual na próxima sincronização.
     */
    private fun createV14(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE drive_offline ADD COLUMN local_md5 TEXT NOT NULL DEFAULT ''")
    }

    /**
     * v15: offline do Drive em pasta pública. Cada marcação guarda onde fica a cópia (0 = pasta
     * privada do app, 1 = pasta pública escolhida em [dest]); as marcações de antes ficam privadas.
     * Cada cópia guarda o caminho no aparelho (vazio = o de antes, drive_offline/<id>/<nome>) e a
     * data do arquivo gravado (alterado por fora = baixa de novo; diferente = não apaga).
     */
    private fun createV15(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE drive_pins ADD COLUMN mode INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE drive_pins ADD COLUMN dest TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE drive_offline ADD COLUMN local_path TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE drive_offline ADD COLUMN local_mtime INTEGER NOT NULL DEFAULT 0")
    }

    /**
     * v16: pasta pública que também envia ao Drive o que for adicionado ou alterado nela por fora
     * do Index (nunca apaga no Drive). Desligado nas marcações de antes.
     */
    private fun createV16(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE drive_pins ADD COLUMN upload INTEGER NOT NULL DEFAULT 0")
    }

    /** v17: marcação offline dentro de uma pasta bloqueada (id da pasta protegida; sem nome nem caminho). */
    private fun createV17(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE drive_pins ADD COLUMN vault TEXT NOT NULL DEFAULT ''")
    }

    private fun createV13(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE drive_offline ADD COLUMN parent TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE drive_offline ADD COLUMN size INTEGER NOT NULL DEFAULT -1")
    }

    /** v12: gerenciador de downloads (links e torrents) e as partes de cada download por link. */
    private fun createV12(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE downloads(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                kind INTEGER NOT NULL,
                src TEXT NOT NULL,
                name TEXT NOT NULL,
                dest_root INTEGER NOT NULL,
                dest_ids TEXT NOT NULL,
                dest_names TEXT NOT NULL,
                size INTEGER NOT NULL,
                done INTEGER NOT NULL,
                state INTEGER NOT NULL,
                error TEXT NOT NULL,
                parts INTEGER NOT NULL,
                on_done INTEGER NOT NULL,
                created INTEGER NOT NULL,
                finished INTEGER NOT NULL,
                mime TEXT NOT NULL,
                result TEXT NOT NULL)""",
        )
        db.execSQL(
            """CREATE TABLE dl_parts(
                dl_id INTEGER NOT NULL,
                idx INTEGER NOT NULL,
                start_at INTEGER NOT NULL,
                end_at INTEGER NOT NULL,
                done INTEGER NOT NULL,
                PRIMARY KEY(dl_id, idx))""",
        )
    }

    private fun createV7(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE drive_pins(
                id TEXT PRIMARY KEY,
                root_id INTEGER NOT NULL,
                is_dir INTEGER NOT NULL,
                name TEXT NOT NULL,
                path TEXT NOT NULL,
                parent TEXT NOT NULL,
                added INTEGER NOT NULL)""",
        )
        db.execSQL(
            """CREATE TABLE drive_offline(
                file_id TEXT PRIMARY KEY,
                pin_id TEXT NOT NULL,
                is_dir INTEGER NOT NULL,
                local_size INTEGER NOT NULL,
                local_modified INTEGER NOT NULL)""",
        )
        db.execSQL("CREATE INDEX drive_offline_pin ON drive_offline(pin_id)")
    }

    private fun createV5(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE playlists(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                created INTEGER NOT NULL)""",
        )
        db.execSQL(
            """CREATE TABLE playlist_tracks(
                playlist_id INTEGER NOT NULL,
                pos INTEGER NOT NULL,
                root_id INTEGER NOT NULL,
                doc_id TEXT NOT NULL,
                name TEXT NOT NULL,
                mime TEXT NOT NULL,
                size INTEGER NOT NULL,
                PRIMARY KEY(playlist_id, pos)) WITHOUT ROWID""",
        )
        db.execSQL(
            """CREATE TABLE music_folders(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                root_id INTEGER NOT NULL,
                folder_id TEXT NOT NULL,
                name TEXT NOT NULL,
                path TEXT NOT NULL,
                UNIQUE(root_id, folder_id))""",
        )
    }

    /** Última indexação completa da raiz (o Drive não é reindexado a cada abertura). */
    private fun createV4(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE roots ADD COLUMN indexed_at INTEGER NOT NULL DEFAULT 0")
    }

    /** Data de modificação da pasta quando foi listada: igual na próxima varredura ⇒ não relista. */
    private fun createV3(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE folders_cached ADD COLUMN dir_mtime INTEGER NOT NULL DEFAULT -1")
    }

    private fun createV2(db: SQLiteDatabase) {
        // Um registro por arquivo/pasta já listado. parent_path = caminho relativo
        // da pasta que o contém (para exibir na busca). Origem vem de roots.source.
        db.execSQL(
            """CREATE TABLE files(
                root_id INTEGER NOT NULL,
                doc_id TEXT NOT NULL,
                parent_id TEXT NOT NULL,
                parent_path TEXT NOT NULL,
                name TEXT NOT NULL,
                name_norm TEXT NOT NULL,
                mime TEXT NOT NULL,
                size INTEGER NOT NULL,
                modified INTEGER NOT NULL,
                is_dir INTEGER NOT NULL,
                PRIMARY KEY(root_id, doc_id)) WITHOUT ROWID""",
        )
        db.execSQL("CREATE INDEX files_parent ON files(root_id, parent_id)")
        // Pastas cuja listagem está no cache (distingue "vazia" de "nunca listada").
        db.execSQL(
            """CREATE TABLE folders_cached(
                root_id INTEGER NOT NULL,
                folder_id TEXT NOT NULL,
                listed_at INTEGER NOT NULL,
                PRIMARY KEY(root_id, folder_id)) WITHOUT ROWID""",
        )
    }

    /** Ordenação salva para uma pasta, ou null para usar o padrão global. */
    fun folderSort(key: String): SortSpec? =
        readableDatabase.rawQuery(
            "SELECT sort_by, sort_asc, dirs_first FROM folder_prefs WHERE folder_key=?",
            arrayOf(key),
        ).use { if (it.moveToFirst()) SortSpec(it.getInt(0), it.getInt(1) != 0, it.getInt(2) != 0) else null }

    fun setFolderSort(key: String, spec: SortSpec?) {
        val db = writableDatabase
        if (spec == null) {
            db.delete("folder_prefs", "folder_key=?", arrayOf(key))
            return
        }
        val v = ContentValues(4).apply {
            put("folder_key", key)
            put("sort_by", spec.by)
            put("sort_asc", if (spec.asc) 1 else 0)
            put("dirs_first", if (spec.dirsFirst) 1 else 0)
        }
        db.insertWithOnConflict("folder_prefs", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    companion object {
        @Volatile private var instance: AppDb? = null

        fun get(ctx: Context): AppDb = instance ?: synchronized(this) {
            instance ?: AppDb(ctx.applicationContext).also { instance = it }
        }
    }
}

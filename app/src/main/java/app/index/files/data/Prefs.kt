package app.index.files.data

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate

/** Preferências globais do app (SharedPreferences puro). */
class Prefs private constructor(private val sp: SharedPreferences) {

    /** AppCompatDelegate.MODE_NIGHT_NO / _YES / _FOLLOW_SYSTEM, ou Themes.MODE_SCHEDULE. */
    var themeMode: Int
        get() = sp.getInt("theme_mode", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        set(v) = sp.edit().putInt("theme_mode", v).apply()

    /** Id do tema usado no modo claro (Themes.LIGHT). */
    var lightTheme: String
        get() = sp.getString("light_theme", null) ?: "papel"
        set(v) = sp.edit().putString("light_theme", v).apply()

    /** Id do tema usado no modo escuro. Quem usava "preto real" começa no OLED Puro. */
    var darkTheme: String
        get() = sp.getString("dark_theme", null) ?: if (sp.getBoolean("pure_black", false)) "oled" else "grafite"
        set(v) = sp.edit().putString("dark_theme", v).remove("pure_black").apply()

    /** Modo "por horário": início e fim do escuro, em minutos desde a meia-noite. */
    var scheduleStart: Int
        get() = sp.getInt("schedule_start", 19 * 60)
        set(v) = sp.edit().putInt("schedule_start", v).apply()

    var scheduleEnd: Int
        get() = sp.getInt("schedule_end", 7 * 60)
        set(v) = sp.edit().putInt("schedule_end", v).apply()

    /** Senha do acesso pelo computador (JSON do PasswordRec: só salt e hash). */
    var webPassword: String?
        get() = sp.getString("web_password", null)
        set(v) = sp.edit().putString("web_password", v).apply()

    /** Chave de API do OpenSubtitles (buscar legenda de vídeo); vazia = busca desligada. */
    var openSubtitlesKey: String
        get() = sp.getString("opensubtitles_key", null).orEmpty()
        set(v) = sp.edit().putString("opensubtitles_key", v.trim()).apply()

    /** Porta preferida do acesso pelo computador (se ocupada, tenta as seguintes). */
    var webPort: Int
        get() = sp.getInt("web_port", 8080)
        set(v) = sp.edit().putInt("web_port", v).apply()

    var viewGrid: Boolean
        get() = sp.getBoolean("view_grid", true)
        set(v) = sp.edit().putBoolean("view_grid", v).apply()

    /**
     * Largura mínima da miniatura na grade, em dp (fase 12): as colunas saem da largura
     * disponível. Quem tinha "N colunas" começa no tamanho equivalente num celular.
     */
    var thumbDp: Int
        get() = sp.getInt("thumb_dp", -1).takeIf { it > 0 } ?: when (sp.getInt("grid_columns", 3)) {
            2 -> 160
            4 -> 96
            5 -> 80
            6 -> 64
            else -> 112
        }
        set(v) = sp.edit().putInt("thumb_dp", v).remove("grid_columns").apply()

    // Padrão: data de modificação, mais recentes primeiro. Quem já usava o app passa uma vez para
    // esse padrão (pedido em 12/12/2026); depois vale o que escolher nas configurações.
    init {
        if (!sp.getBoolean("sort_default_date", false)) {
            sp.edit().putInt("sort_by", SortSpec.DATE).putBoolean("sort_asc", false).putBoolean("sort_default_date", true).apply()
        }
    }

    var sortBy: Int
        get() = sp.getInt("sort_by", SortSpec.DATE)
        set(v) = sp.edit().putInt("sort_by", v).apply()

    var sortAsc: Boolean
        get() = sp.getBoolean("sort_asc", false)
        set(v) = sp.edit().putBoolean("sort_asc", v).apply()

    var foldersFirst: Boolean
        get() = sp.getBoolean("folders_first", true)
        set(v) = sp.edit().putBoolean("folders_first", v).apply()

    var showHidden: Boolean
        get() = sp.getBoolean("show_hidden", false)
        set(v) = sp.edit().putBoolean("show_hidden", v).apply()

    /** O Index aparece como local no seletor de arquivos do Android ([IndexDocs]). */
    var systemPicker: Boolean
        get() = sp.getBoolean("system_picker", true)
        set(v) = sp.edit().putBoolean("system_picker", v).apply()

    /** Limite do cache de thumbs em MB; 0 = ilimitado. */
    var thumbLimitMb: Int
        get() = sp.getInt("thumb_limit_mb", 500)
        set(v) = sp.edit().putInt("thumb_limit_mb", v).apply()

    /** Limite das miniaturas do Drive (arquivo permanente próprio) em MB; 0 = ilimitado. */
    var driveThumbLimitMb: Int
        get() = sp.getInt("drive_thumb_limit_mb", 2048)
        set(v) = sp.edit().putInt("drive_thumb_limit_mb", v).apply()

    /** true = filesDir (o sistema não apaga); false = cacheDir. */
    var thumbsInFiles: Boolean
        get() = sp.getBoolean("thumbs_in_files", false)
        set(v) = sp.edit().putBoolean("thumbs_in_files", v).apply()

    /** A apresentação da primeira abertura já apareceu (ou o app veio de uma atualização). */
    var introDone: Boolean
        get() = sp.getBoolean("intro_done", false)
        set(v) = sp.edit().putBoolean("intro_done", v).apply()

    // ---- Pré-carga de miniaturas (fase 10) ----

    /** Drive: pré-carregar miniaturas só com Wi-Fi. */
    var preloadWifiOnly: Boolean
        get() = sp.getBoolean("preload_wifi_only", true)
        set(v) = sp.edit().putBoolean("preload_wifi_only", v).apply()

    /** Liberar a RAM da pré-carga depois de sair da lista sem voltar (minutos). */
    var releaseLeaveMin: Int
        get() = sp.getInt("release_leave_min", 1)
        set(v) = sp.edit().putInt("release_leave_min", v).apply()

    /** … com o app em segundo plano (minutos). */
    var releaseBgMin: Int
        get() = sp.getInt("release_bg_min", 2)
        set(v) = sp.edit().putInt("release_bg_min", v).apply()

    /** … sem interação (minutos). */
    var releaseIdleMin: Int
        get() = sp.getInt("release_idle_min", 5)
        set(v) = sp.edit().putInt("release_idle_min", v).apply()

    /** Conta Google conectada ao Drive (o token em si fica só em memória / Play Services). */
    var driveConnected: Boolean
        get() = sp.getBoolean("drive_connected", false)
        set(v) = sp.edit().putBoolean("drive_connected", v).apply()

    var driveEmail: String?
        get() = sp.getString("drive_email", null)
        set(v) = sp.edit().putString("drive_email", v).apply()

    // Registro de mudanças do Drive: token, desde quando cobre a conta e de qual conta é.
    val driveChangesToken: String? get() = sp.getString("drive_changes_token", null)
    val driveChangesSince: Long get() = sp.getLong("drive_changes_since", 0L)
    val driveChangesEmail: String? get() = sp.getString("drive_changes_email", null)

    fun setDriveChanges(token: String?, since: Long, email: String?) {
        sp.edit().putString("drive_changes_token", token).putLong("drive_changes_since", since)
            .putString("drive_changes_email", email).apply()
    }

    /** Pacotes que aparecem no "Abrir com..." (vazio = todos os apps que abrem o tipo). */
    /** Fotos abrem no visualizador do próprio app (desligado: app externo, como antes). */
    var internalViewer: Boolean
        get() = sp.getBoolean("internal_viewer", true)
        set(v) = sp.edit().putBoolean("internal_viewer", v).apply()

    /** Como salvar a digitalização: 0 = PDF, 1 = imagens JPG, 2 = os dois. */
    var scanFormat: Int
        get() = sp.getInt("scan_format", 0)
        set(v) = sp.edit().putInt("scan_format", v).apply()

    /** Vídeos no player do app (falso: app externo, como antes). */
    var internalPlayer: Boolean
        get() = sp.getBoolean("internal_player", true)
        set(v) = sp.edit().putBoolean("internal_player", v).apply()

    /** Músicas no player do app (falso: app externo, como antes). */
    var internalAudio: Boolean
        get() = sp.getBoolean("internal_audio", true)
        set(v) = sp.edit().putBoolean("internal_audio", v).apply()

    /**
     * Player de áudio: depois de tocar, renomeia o arquivo pelas tags no formato
     * "Artista - Música (observações, part. convidados)".
     */
    var audioRenameByTags: Boolean
        get() = sp.getBoolean("audio_rename_tags", true)
        set(v) = sp.edit().putBoolean("audio_rename_tags", v).apply()

    /** Página de músicas: fotos, capas e textos de fontes públicas (Deezer, Wikipédia). */
    var musicWeb: Boolean
        get() = sp.getBoolean("music_web", true)
        set(v) = sp.edit().putBoolean("music_web", v).apply()

    /** Index Music: uma playlist automática para cada subpasta das pastas de leitura. */
    var musicFolderPlaylists: Boolean
        get() = sp.getBoolean("music_folder_playlists", false)
        set(v) = sp.edit().putBoolean("music_folder_playlists", v).apply()

    /** Player de áudio: Player.REPEAT_MODE_OFF / _ONE / _ALL e modo aleatório. */
    var audioRepeat: Int
        get() = sp.getInt("audio_repeat", 0)
        set(v) = sp.edit().putInt("audio_repeat", v).apply()
    var audioShuffle: Boolean
        get() = sp.getBoolean("audio_shuffle", false)
        set(v) = sp.edit().putBoolean("audio_shuffle", v).apply()

    /** Segundos que dois toques avançam (direita) e voltam (esquerda) no player. */
    var seekForwardSec: Int
        get() = sp.getInt("seek_forward", 10)
        set(v) = sp.edit().putInt("seek_forward", v).apply()
    var seekBackSec: Int
        get() = sp.getInt("seek_back", 10)
        set(v) = sp.edit().putInt("seek_back", v).apply()

    /** Segundos segurando o cadeado para desbloquear o player bloqueado. */
    var videoUnlockSec: Int
        get() = sp.getInt("video_unlock_sec", 5)
        set(v) = sp.edit().putInt("video_unlock_sec", v).apply()

    /** Vídeo continua tocando com o app minimizado ou a tela desligada (falso: pausa ao sair da tela). */
    var videoBackground: Boolean
        get() = sp.getBoolean("video_background", true)
        set(v) = sp.edit().putBoolean("video_background", v).apply()

    /** PDFs, Office, LibreOffice e textos no leitor do app (falso: app externo, como antes). */
    var internalDocs: Boolean
        get() = sp.getBoolean("internal_docs", true)
        set(v) = sp.edit().putBoolean("internal_docs", v).apply()

    /**
     * Pastas virtuais "Recentes" e "Recentes do Drive" adicionadas pelo usuário (Adicionar pasta).
     * Nada vem de fábrica. Quem atualiza de uma versão anterior mantém as que já via (a antiga
     * opção "Mostrar a pasta Recentes" com a permissão ou a conta já liberadas).
     */
    var recentAdded: Boolean
        get() = if (sp.contains("recent_added")) sp.getBoolean("recent_added", false)
        else (sp.getBoolean("show_recent", true) && Roots.hasAllFiles()).also { recentAdded = it }
        set(v) = sp.edit().putBoolean("recent_added", v).apply()

    var driveRecentAdded: Boolean
        get() = if (sp.contains("drive_recent_added")) sp.getBoolean("drive_recent_added", false)
        else (sp.getBoolean("show_recent", true) && driveConnected).also { driveRecentAdded = it }
        set(v) = sp.edit().putBoolean("drive_recent_added", v).apply()

    /** Filtro da pasta Recentes: tipo ([RecentSource.ALL]...) e período em dias. */
    var recentType: Int
        get() = sp.getInt("recent_type", 0)
        set(v) = sp.edit().putInt("recent_type", v).apply()
    var recentDays: Int
        get() = sp.getInt("recent_days", 30)
        set(v) = sp.edit().putInt("recent_days", v).apply()

    /**
     * Pasta aberta ao iniciar o app: raiz ([Roots.RECENT_ID] = Recentes; 0 = nenhuma, abre a
     * lista de pastas) e, para uma subpasta, os ids e nomes do caminho desde a raiz.
     */
    var startRoot: Long
        get() = sp.getLong("start_root", 0L)
        set(v) = sp.edit().putLong("start_root", v).apply()
    var startIds: List<String>
        get() = sp.getString("start_ids", null)?.split(SEP)?.filter { it.isNotEmpty() } ?: emptyList()
        set(v) = sp.edit().putString("start_ids", v.joinToString(SEP)).apply()
    var startNames: List<String>
        get() = sp.getString("start_names", null)?.split(SEP)?.filter { it.isNotEmpty() } ?: emptyList()
        set(v) = sp.edit().putString("start_names", v.joinToString(SEP)).apply()

    fun setStart(root: Long, ids: List<String> = emptyList(), names: List<String> = emptyList()) {
        sp.edit().putLong("start_root", root)
            .putString("start_ids", ids.joinToString(SEP))
            .putString("start_names", names.joinToString(SEP))
            .apply()
    }

    /**
     * Pasta da galeria (Configurações): raiz e caminho desde a raiz (ids e nomes). 0 = não
     * definida; enquanto não houver, o atalho "Galeria" do ícone do app não existe.
     */
    val galleryRoot: Long get() = sp.getLong("gallery_root", 0L)
    val galleryIds: List<String>
        get() = sp.getString("gallery_ids", null)?.split(SEP)?.filter { it.isNotEmpty() } ?: emptyList()
    val galleryNames: List<String>
        get() = sp.getString("gallery_names", null)?.split(SEP)?.filter { it.isNotEmpty() } ?: emptyList()

    fun setGallery(root: Long, ids: List<String> = emptyList(), names: List<String> = emptyList()) {
        sp.edit().putLong("gallery_root", root)
            .putString("gallery_ids", ids.joinToString(SEP))
            .putString("gallery_names", names.joinToString(SEP))
            .apply()
    }

    /** Visualizadores de imagem do "Abrir com..." (vazio = todos). */
    var openWithImageApps: Set<String>
        get() = sp.getStringSet("open_with_image_apps", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("open_with_image_apps", HashSet(v)).apply()

    /** Apps da lista "Compartilhar" (vazio = todos). */
    var shareApps: Set<String>
        get() = sp.getStringSet("share_apps", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("share_apps", HashSet(v)).apply()

    var openWithApps: Set<String>
        get() = sp.getStringSet("open_with_apps", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("open_with_apps", HashSet(v)).apply()

    /** Como abrir arquivos do Drive: [OPEN_STREAM], [OPEN_DOWNLOAD] ou [OPEN_DRIVE]. */
    var driveOpenMode: Int
        get() = sp.getInt("drive_open_mode", OPEN_STREAM)
        set(v) = sp.edit().putInt("drive_open_mode", v).apply()

    // ---- Seleção aleatória (fase 9) ----

    /** Quantos arquivos sortear (5, 10, 20, 50, 100 ou outro valor de 1 a [RandomPick.MAX]). */
    var randomCount: Int
        get() = sp.getInt("random_count", 10).coerceIn(1, RandomPick.MAX)
        set(v) = sp.edit().putInt("random_count", v.coerceIn(1, RandomPick.MAX)).apply()

    /** [RandomPick.BOTH], [RandomPick.PHOTOS] ou [RandomPick.VIDEOS]. */
    var randomType: Int
        get() = sp.getInt("random_type", RandomPick.BOTH)
        set(v) = sp.edit().putInt("random_type", v).apply()

    /** Na navegação: sortear também entre os arquivos das subpastas (pelo índice). */
    var randomSubfolders: Boolean
        get() = sp.getBoolean("random_subfolders", false)
        set(v) = sp.edit().putBoolean("random_subfolders", v).apply()

    /** Drive offline: só baixa em rede sem cobrança por uso (Wi-Fi). */
    var driveOfflineWifiOnly: Boolean
        get() = sp.getBoolean("drive_offline_wifi", false)
        set(v) = sp.edit().putBoolean("drive_offline_wifi", v).apply()

    /** Última sincronização completa do Drive offline. */
    /** Marcações offline pausadas no gerenciador de downloads (não baixam até retomar). */
    var driveOfflinePaused: Set<String>
        get() = sp.getStringSet("drive_offline_paused", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("drive_offline_paused", HashSet(v)).apply()

    /**
     * Toda pasta pública já escolhida para o offline do Drive: nunca é apagada, nem quando fica
     * vazia depois de desmarcar (a limpeza de subpastas vazias para nela).
     */
    var driveOfflineDests: Set<String>
        get() = sp.getStringSet("drive_offline_dests", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("drive_offline_dests", HashSet(v)).apply()

    var driveOfflineSyncedAt: Long
        get() = sp.getLong("drive_offline_synced", 0L)
        set(v) = sp.edit().putLong("drive_offline_synced", v).apply()

    /** Padrão global; cada pasta pode ter o seu (AppDb.folderSort). */
    fun defaultSort() = SortSpec(sortBy, sortAsc, foldersFirst)

    companion object {
        const val OPEN_STREAM = 0
        const val OPEN_DOWNLOAD = 1
        const val OPEN_DRIVE = 2

        /** Separador dos caminhos da pasta inicial (não aparece em ids nem em nomes). */
        private const val SEP = "\u001F"

        @Volatile private var instance: Prefs? = null

        fun get(ctx: Context): Prefs = instance ?: synchronized(this) {
            instance ?: Prefs(
                ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE),
            ).also { instance = it }
        }
    }
}

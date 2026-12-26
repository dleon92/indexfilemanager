# Index File Manager

> **Computador novo ou clone novo?** Comece por [Retomar o projeto em outro computador](#-retomar-o-projeto-em-outro-computador).

Gerenciador de arquivos Android ultraleve, focado em fotos e vídeos (pastas locais e Google Drive).

> Estado: **todas as fases concluídas** — fase 13 (Polimento e entrega) aprovada em 11/11/2026
> com a v0.13.1; versão atual v0.33.0 (`dist/index-v0.33.0-fase13.apk`, destaques: pastas bloqueadas mais práticas (bloquear com um toque, uma só autenticação, a do aparelho ou a do app, seção oculta que aparece com três deslizes para cima na tela inicial) e câmera secreta (câmera própria com foto, vídeo, rajada e flash, que grava direto numa pasta interna sempre bloqueada, sem passar pela galeria, com atalho próprio na tela inicial e na gaveta); também painel "Este aparelho" na tela inicial, gerenciador de atividades dentro do gerenciador de arquivos, excluir na pesquisa e no sorteio, localizar arquivos duplicados e parecidos (inclusive no Drive e em pastas bloqueadas), barra da pasta com três botões, Drive offline em pasta pública, apresentação na primeira abertura e editor de fotos em paisagem; v0.32.0: editor de áudio no Index Music: linha do tempo com zoom e ajuste fino, cortes no começo, no fim e no meio pela posição do seletor, volume, estilos, fades, normalizar, velocidade e tom, filtro de ruído, eco, reverb, remover silêncio, editar tags, prévia (2× ao segurar o play), desfazer/refazer e salvar em MP3 por cima ou em outra pasta, sem regravar o som quando só há cortes; registro de diagnóstico sempre ligado; vídeo de atalho do Drive volta a tocar direto; v0.31.0: editor de fotos no Index Photo: recortar, girar, endireitar, espelhar, ajustes de cor, inverter cores, desenhar, texto, formas, borrar/pixelar, com textos e formas ajustáveis depois de colocados, desfazer/refazer e salvar por cima ou como outro arquivo mantendo os dados da foto; módulos renomeados para Index Music, Index Cinema, Index Photo, Index Documents e Index Web (antes iVibes, iCinema, iPhoto, iDocuments e iWeb); iVibes: player de música com playlists, gêneros, capas e artistas de fontes públicas, segundo plano e tela de bloqueio; gerenciador de downloads com links, torrents e a atividade do próprio Index (miniaturas, offline, envios) com velocidade; Drive offline com pausa, retomada e pastas parcialmente offline; pasta de galeria no atalho do ícone; iCinema: girar a tela, sincronizar a legenda em tempo real, buscar legenda no OpenSubtitles e legenda ligada sozinha, quadro do vídeo como miniatura; configurações organizadas por módulo; tela de erro em vez de fechar; Android 10 ou anterior sem o seletor de pastas do sistema, como centrais multimídia: "Adicionar pasta local" usa o seletor próprio pelo caminho com a permissão de armazenamento comum, em vez de fechar, e o IndexWeb liga com essa mesma permissão; atalhos de teclado como no Explorador do Windows no app e no IndexWeb: setas pela grade, seleção com Shift/Ctrl, digitar o nome, copiar/recortar/colar, propriedades e modos de exibição; PDF com senha no leitor do app, com a opção de lembrar a senha cifrada no aparelho; Drive guardado de vez: miniaturas num arquivo permanente próprio, pastas abrem da cópia salva com o registro de mudanças do Drive e continuam navegáveis sem rede; IndexWeb baixa pela página com janela de progresso própria de cada layout e salva no fim; abre arquivos em nova aba, avisa antes de sair no meio de uma transferência, explica as falhas com "Tentar de novo" e pergunta se desliga ao fim do envio; senha salva no navegador, instalar como app e Locais na coluna de pastas; botões flutuantes Recentes, Downloads e IndexWeb (liga/desliga); IndexWeb: arquivos pelo navegador do computador, do celular ou do tablet, com 6 layouts à escolha; atalhos no ícone do app e de pastas na tela inicial; digitalizar documentos; player de vídeo; "Salvar no Index" no compartilhar; Recentes do Drive; leitor de documentos: PDF, Word (docx e
> doc) com formatação, aberto também por outros apps, Excel, PowerPoint, LibreOffice, texto, Markdown, CSV, RTF). A fase 4 (senha) foi absorvida pelas fases
> 6 (bloqueio do app) e 8 (pastas protegidas). Planejamento e histórico das decisões em `contexto.txt`.

**O que faz**: pastas locais (qualquer uma, inclusive Download) e do Google Drive numa grade de miniaturas que abre em
~0,15 s; pesquisa instantânea por índice local; streaming de vídeos do Drive para qualquer
player; visualizador de fotos próprio; edição (criar, renomear, copiar, mover, apagar, entre
local e Drive); bloqueio do app e pastas protegidas cifradas; seleção aleatória; pré-carga de
miniaturas; leitor de documentos (PDF, Office, LibreOffice, texto); 20 temas; tablet com dois
painéis, teclado e mouse.

## 🔁 Retomar o projeto em outro computador

> **Instruções para o Claude.** Se você está lendo isto num clone novo (por exemplo, não existe a pasta
> `signing/` ou o arquivo `local.properties`), **não compile nem instale nada ainda**. Primeiro confira
> o que falta e oriente o usuário, em português, um passo de cada vez. Se tudo já estiver no lugar,
> diga isso numa linha e siga com o que ele pediu.

**1. Conferir (só leitura):** `signing/index.keystore` e `signing/keystore.properties`; `local.properties`;
JDK 17 (`java -version`); Android SDK; `adb`; se já há memória do Claude para este projeto.

**2. Pedir ao usuário a pasta de backup.** Ele a guardou no Google Drive dele; peça o caminho (ou os arquivos).
Não procure no computador ou no Drive sem ele indicar. O que esperar nela:

| Item | Para quê | Se faltar |
|---|---|---|
| `signing/` (`index.keystore`, `keystore.properties`, `LEIA-ME.txt`) | Assinar o app | **Pare e avise** (ver abaixo) |
| `app-release.apk` (o nome pode ter a data) | Último APK, para instalar ou comparar a assinatura | Compile um novo |
| Pasta `memory/` do Claude (talvez não exista) | Preferências, pendências e dados dos aparelhos | Siga com este README e o `contexto.txt`; pergunte só o necessário |

**3. Restaurar a chave.** Copie `signing/` para a raiz do projeto e confira que o git a ignora
(`git check-ignore signing`). O SHA-1 tem que ser
`B5:19:2C:C8:90:87:4C:06:28:72:FE:D9:F3:1A:A7:C7:D4:67:60:58`
(`keytool -list -v -keystore signing/index.keystore`; as senhas estão em `keystore.properties`).

> **Sem a chave certa, não instale por cima.** O build sem `signing/` não dá erro: ele assina com a chave
> de debug do computador novo. Esse APK não atualiza o Index instalado, e o Drive não conecta.
> **Nunca desinstale o app para contornar isso**: apaga as configurações e o registro das pastas
> bloqueadas. Explique ao usuário e espere a decisão dele.

**4. Preparar o ambiente** (pergunte antes de instalar programas): JDK 17; Android SDK com
`platforms;android-37.0`, `build-tools;37.0.0` e `platform-tools`; e `local.properties` na raiz com
`sdk.dir=<caminho do SDK>` (no Windows, `sdk.dir=C\:\\Android`).

**5. Compilar e conferir.** Windows: `gradlew.bat assembleRelease`; Linux/macOS: `sh gradlew assembleRelease`.
Confira a assinatura com `apksigner verify --print-certs` (o SHA-1 acima) antes de instalar.

**6. Reconectar os aparelhos.** O computador novo precisa ser autorizado de novo: cabo USB (aceitar o aviso no
aparelho) ou Depuração sem fio → "Parear com código". Instale com `adb install -r`, que mantém os dados.

**7. Restaurar a memória**, se houver: leia os arquivos da pasta `memory/` e grave-os na memória deste projeto.
Endereços IP e portas antigos provavelmente mudaram.

**8. Terminar** com um resumo curto: o que está pronto, o que falta e as pendências (em
"Próximas etapas" e no `contexto.txt`). Não comece nenhuma pendência sem o usuário pedir.

**Regras de trabalho deste projeto:**
- Responder em português. O repositório é **público**: nada de chaves, senhas, IPs, dados pessoais ou nomes de arquivos do usuário.
- `signing/` e `dist/` nunca vão para o git, e a chave nunca é compartilhada.
- Perguntar antes de instalar em aparelho, de desinstalar e de adicionar permissão ao app. Nunca digitar PIN ou senha.
- Commit, push e versão nova só quando o usuário pedir. Dependência nova precisa de justificativa neste README.
- Dizer com clareza o que foi testado em aparelho e o que só compilou.

## Compilar

Requisitos: JDK 17, Android SDK com `platforms;android-37.0` e `build-tools;37.0.0`
(`local.properties` com `sdk.dir=...`).

```
gradlew.bat assembleRelease
```

APK em `app/build/outputs/apk/release/app-release.apk`, assinado pela chave em `signing/`
(`index.keystore` + `keystore.properties`; desde a v0.13.6 é uma cópia da chave de debug desta
máquina, SHA-1 `B5:19:2C:…:60:58`, a mesma cadastrada no OAuth do Drive). **Guarde uma cópia de
`signing/` fora deste PC**: sem ela não dá para atualizar o app instalado. Sem `signing/`, o
release cai na chave de debug. Snapshots de cada fase ficam em `dist/`.

## Estrutura

```
app/src/main/java/app/index/files/
  IndexApp.kt        aplica o modo claro/escuro salvo antes de qualquer Activity (sem "piscar")
  Bg.kt              pool de 2 threads + Handler da main (sem coroutines)
  ui/                MainActivity (única) + Fragments: Home, ManageFolders, Browser, Search, Settings,
                     DrivePicker, LocalPicker, Protected. PullRefresh (puxar para atualizar). FlingBooster + FastScroller + ScrollLabels (rolagem rápida),
                     GridZoom (pinça), DragSelect, Keys, FileOpener, OpenWith (listas próprias de apps),
                     Share, FileEdit (Clip "Colar aqui", OpRunner com progresso), Auth (bloqueio), Themes
  ui/viewer/         ViewerFragment, ZoomImageView (zoom normalizado), ViewerLoader (base + recorte por região)
  ui/doc/            DocViewerFragment (leitor), DocKind, DocRender; PdfView (PdfRenderer com zoom);
                     TextDocs (txt, md, csv, rtf), Zip + Ooxml (xlsx/pptx), Docx (Word com formatação), Odf (odt/ods/odp),
                     Ole2 + Legacy (doc/xls/ppt), Sheet (tabela de planilha), Html (montagem e escape)
  data/FileOps.kt    criar pasta, renomear, apagar, copiar/mover (local ↔ Drive), enviar
  data/              AppDb (SQLite puro), Roots, LocalSource (SAF), FsSource (caminho), RecentSource (Recentes), VaultSource, ListingCache, Indexer,
                     Search, Sorting, RandomPick, Protection, Prefs
  data/drive/        DriveAuth (AuthorizationClient), DriveApi (REST v3 via HttpURLConnection + org.json),
                     DriveSource, DriveStreamProvider + StreamService (streaming)
  security/          AppLock, Vault (cofre AES-GCM no Keystore), Crypto, AppReset
  thumbs/            ThumbnailManager (memória+disco+filas), DiskStore (WebP, LRU), VaultThumbs, Preload, Decode
```

## Permissões

| Permissão | Por quê |
|---|---|
| `INTERNET` | Google Drive (listagem, miniaturas, streaming, edição). |
| `ACCESS_NETWORK_STATE` | Pré-carga "só no Wi-Fi". |
| `FOREGROUND_SERVICE` + `_MEDIA_PLAYBACK` | Mantém o streaming do Drive vivo enquanto o player (ou o app que recebeu um compartilhamento) lê. |
| `FOREGROUND_SERVICE_DATA_SYNC` | Cópias/movimentações longas em segundo plano. |
| `USE_BIOMETRIC` | Desbloqueio por digital/rosto. |
| `WAKE_LOCK` | IndexWeb (v0.20.0): mantém CPU e Wi-Fi acordados com a tela apagada, só enquanto o acesso pelo computador estiver ligado. |
| `ACCESS_LOCAL_NETWORK` | IndexWeb (v0.20.0): no Android 17, sem ela o sistema derruba as conexões da rede local (o PC não alcança o celular). Pedida ao ligar o IndexWeb. |
| `POST_NOTIFICATIONS` | v0.22.0: no Android 13+ sem ela nenhuma notificação aparece (IndexWeb com o botão Desligar, streaming do Drive, cópias). Pedida uma vez ao ligar o IndexWeb; recusar não impede de ligar. |
| `CHANGE_WIFI_MULTICAST_STATE` | IndexWeb (v0.20.0): endereço fixo `index.local` (mDNS); o Wi-Fi só entrega multicast com a trava. Só com o IndexWeb ligado. |
| `REQUEST_INSTALL_PACKAGES` | Instalar APKs abertos no Index (depois da v0.33.0). O Android só deixa depois que o usuário libera "Instalar apps desconhecidos" para o Index; o Index explica e abre essa tela na primeira instalação. |
| `MANAGE_EXTERNAL_STORAGE` | "Acesso a todos os arquivos" (Android 11+), ativado pelo usuário: adicionar pastas que o seletor do sistema recusa (Download inteira, raiz do armazenamento, raiz do cartão). |

Acesso amplo só se o usuário ativar: "Adicionar pasta local" (Android 11+) explica e abre a tela
do Android; recusada, cai no seletor do sistema (SAF). Pastas adicionadas antes continuam via SAF.
Android/data e Android/obb seguem inacessíveis (bloqueio do próprio Android). `<queries>`
(VIEW, SEND, SEND_MULTIPLE) declara quais apps o "Abrir com…" e o "Compartilhar" listam; não é
permissão.

## Decisões de leveza

- Três dependências só (tabela em "Dependências"); sem coroutines, Compose, Room, Glide/Coil,
  OkHttp, Retrofit, navegação ou preferências do AndroidX. R8 + encolhimento de recursos.
- Activity única com Fragments simples; giro de tela sem recriar a Activity.
- Drive por REST puro (`HttpURLConnection` + `org.json`), sem a biblioteca do Drive.
- Miniaturas: memória (≤ 32 MB) → disco WebP → geração, filas LIFO canceláveis; RGB_565.
- Visualizador: só 3 fotos na memória, na resolução da tela; nitidez do zoom por região.

- Listagem local com **uma única query** `DocumentsContract.buildChildDocumentsUriUsingTree`
  e projeção de 5 colunas; sem `DocumentFile`.
- Chave de ordenação (nome sem acento, minúsculo) calculada uma vez por item; caminho rápido
  para nomes ASCII. Ordem natural própria (`NaturalOrder`), sem `Collator`.
- Trocar ordenação reordena a lista em memória (não reconsulta o SAF). Recarregar a mesma
  pasta usa `DiffUtil` calculado em segundo plano; trocar de pasta substitui direto.
- Um único adapter e um único `GridLayoutManager` (lista = 1 coluna); células com 2 níveis
  de layout; `setHasFixedSize`; pool de views ampliado para a grade.
- Configurações com layout próprio (sem `androidx.preference`), ícones 100% vetoriais,
  só recursos em português (`localeFilters`).

## Achado de desempenho (fase 1)

Pasta com 5.006 itens no SM-S911B (Android 17):

| Etapa | Tempo |
|---|---|
| Query ao `ExternalStorageProvider` (sistema) | **~4,4 s** |
| Leitura do cursor + normalização + ordenação (app) | ~20 ms |
| Rolagem (fling) | 99% dos frames ≤ 14 ms; 0,25% janky |

O custo está no provedor do sistema, que consulta cada arquivo individualmente pelo FUSE;
nenhuma projeção ou opção de query reduz isso.

**Solução adotada: cache de listagem no SQLite** (tabelas `files` e `folders_cached`, que
serão o índice de busca da fase 3). Ao abrir uma pasta:

1. a listagem em cache é exibida imediatamente;
2. o SAF é consultado em segundo plano; o resultado é comparado com `DiffUtil` e só é
   aplicado/regravado se algo mudou.

| Abertura da pasta de 5.006 itens | Tempo até exibir |
|---|---|
| Primeira visita (sem cache) | ~4,5 s (indicador de carregamento) |
| Visitas seguintes | **19–22 ms** |
| Após reiniciar o app | **41 ms** |

O cache guarda também arquivos ocultos (o filtro é aplicado na exibição) e é apagado ao
remover ou readicionar a pasta.

## Miniaturas (fase 2)

- **Memória:** `LruCache` por bytes (1/8 do heap Java, **com teto de 32 MB**), bitmaps em
  RGB_565 quando opacos. *Desvio aprovado da especificação:* o teto existe porque cada bitmap
  vivo também mantém uma textura equivalente na GPU; com 1/8 (64 MB no S23) o custo dobra.
- **Disco:** `cacheDir/thumbs` ou `filesDir/thumbs` (configurável), um WebP q75 por arquivo,
  lado maior 256 px. Chave = FNV-1a 64 de `origem|id|data_mod|tamanho` (arquivo alterado ⇒
  chave nova ⇒ regeneração automática). Arquivo de 0 byte marca "sem miniatura possível".
  Limite configurável com remoção LRU (data de modificação atualizada nas leituras).
- **Geração:** fotos via `ImageDecoder` com `setTargetSize` (API 28+; aplica EXIF e suporta
  HEIC) ou `BitmapFactory` + `inSampleSize` + EXIF (API 26–27). Vídeos via
  `ContentResolver.loadThumbnail` (API 29+) com fallback para `MediaMetadataRetriever`.
  *Desvio da especificação:* para fotos não uso `loadThumbnail`, porque no
  `ExternalStorageProvider` ele tende a devolver a miniatura EXIF (~160 px), borrada numa
  célula de ~360 px.
- **Filas:** pools LIFO (disco: 2 threads; geração: 2 threads, baixa prioridade); pedido
  cancelado ao reciclar a view; pré-geração opcional numa thread de prioridade mínima.
- **Selo de vídeo** desenhado no `onDraw` da própria ImageView (sem layout extra).

Medições na pasta DCIM/Camera (910 fotos e vídeos), SM-S911B:

| Situação | Resultado |
|---|---|
| Geração (cache vazio) | foto ~90 ms, vídeo ~180 ms (2 em paralelo); 1ª tela completa em ~0,6 s |
| Reabrir na mesma sessão | 0 leituras: tudo da memória, no mesmo frame |
| Reabrir após reiniciar o app | leitura do disco 1,9 ms em média (máx. 7 ms), 0 regenerações |
| Fling pela pasta inteira gerando | 0,04% frames janky, p99 14 ms; 895 pedidos, só 234 gerados (resto cancelado) |
| Fling com tudo em cache | 0,04% janky, p99 14 ms |
| RAM (PSS) | 51 MB na tela inicial; 78 MB na 1ª tela da pasta; ~218 MB após rolar as 910; 37 MB em segundo plano |

Composição da RAM após rolar a pasta inteira (com teto de 32 MB, `dumpsys meminfo`/`gfxinfo`):

| Parte | Tamanho | Controlável pelo app? |
|---|---|---|
| Bitmaps das thumbs (`Bitmap (malloced)`) | 32,7 MB | Sim: é o teto do LruCache (antes ~60 MB) |
| Texturas da GPU desses bitmaps (HWUI) | 32,6 MB (381 entradas; 47 MB do cache GPU purgeável) | Indiretamente, pelo teto acima |
| Buffers da janela (4 × 1080×2340, 120 Hz) | ~40 MB | Não: custo do sistema para qualquer app em tela cheia |
| Demais pools do driver gráfico (GL/EGL/Gfx) | restante de "Graphics" | Não; liberados ao ir para segundo plano |

Com o teto de 32 MB a rolagem seguiu fluida (0,08% janky, p99 14 ms).

## Índice e pesquisa (fase 3)

- **Tabela única** `files` (raiz, doc_id, pasta-pai, caminho relativo, nome, nome normalizado,
  mime, tamanho, data, é_pasta) serve ao cache de navegação e à busca. A origem vem de
  `roots.source`; o `doc_id` é o id remoto no Drive (fase 5).
- **Indexador** (`Indexer`): thread única de prioridade mínima, sem WorkManager. Roda 1,5 s
  após abrir o app, ao adicionar/readicionar uma pasta e em "Reindexar". Percorre em largura;
  **incremental** pela data de modificação de cada pasta (se não mudou, os filhos vêm do
  índice). Pastas que sumiram são removidas do índice (`prune`). Atualiza a contagem de itens.
- **Busca:** `LIKE '%termo%'` sobre `name_norm` (sem acento, minúsculo), escopo pasta atual
  (prefixo de `parent_path`) ou todas, filtro Fotos/Vídeos por mime, ocultos respeitados.
  O SQL ordena e limita a 5.000; a ordem exata (natural, extensão) é refeita em memória com o
  mesmo comparador da navegação. Debounce de 250 ms.
- Resultados em grade ou lista com caminho relativo; toque longo → "Abrir" / "Ir para a pasta"
  (o caminho de ids é reconstruído subindo pelo índice).
- Remover uma pasta apaga suas linhas de `files`; a busca também faz JOIN com `roots`.

Medições (21 mil arquivos em 11 pastas, SM-S911B):

| Operação | Tempo |
|---|---|
| Primeira indexação (20.004 arquivos, 10 pastas) | 14,6 s em segundo plano (custo do SAF) |
| Reindexação incremental sem mudanças | 73 ms (0 consultas ao SAF) |
| Busca, termo raro (1–11 resultados) | 8–17 ms |
| Busca, termo comum (5.000+ resultados, truncado) | 27–36 ms |
| Filtros Fotos / Vídeos (Camera) | 13 / 12 ms (781 + 129 = 910 ✓) |

## Rolagem rápida (fase 5)

- **Fling acelerado** (`FlingBooster`): flings seguidos na mesma direção (intervalo < 0,9 s)
  multiplicam a distância natural 1× → 1,5× → 2× → 4× → 6× → 8× (suavizada na v0.10.2; antes
  1 → 1,8 → 3 → 5 → 8). Um fling isolado é idêntico ao do sistema.
- **Barra arrastável** (`FastScroller`): aparece ao rolar listas com mais de ~4 telas; tocar/arrastar
  na faixa da direita pula direto para a posição, com balão mostrando a letra/mês/tamanho/tipo conforme a ordenação.

Medido na pasta de 5.006 itens (posição alcançada a partir do topo):

| Gesto | Itens percorridos |
|---|---|
| 1 fling | 81 |
| 2 flings seguidos | 214 |
| 3 flings seguidos | 376 |
| 4 flings seguidos | 615 |
| 5 flings seguidos | 1.049 (2,6× o que 5 flings normais dariam) |
| Barra: arrastar até o fim / topo | instantâneo (arquivo1 / topo) |

## Google Drive (fase 5)

- Login só com `AuthorizationClient` (play-services-auth), escopo `drive.readonly`. Sem Credential Manager:
  o e-mail vem da própria API (`about`), o que dispensa `androidx.credentials` + `googleid`.
- Token em memória (~45 min); 401 ⇒ `clearToken` + nova autorização silenciosa; 403 de cota / 429 / 5xx ⇒
  backoff exponencial com jitter (até 6 tentativas).
- `DriveSource` implementa o mesmo `FileSource` da pasta local: cache de listagem, índice/busca, ordenação,
  miniaturas e rolagem são os mesmos. Miniaturas vêm do `thumbnailLink` do Drive (`=s256`), sem baixar o
  arquivo, e vão para o mesmo cache WebP. Atalhos do Drive abrem o alvo (com proteção contra ciclos).
- Abrir (configurável): **transmitir** (padrão), baixar para `cache/drive_open` (24 h, via `FileProvider`)
  ou abrir no Google Drive. Documentos Google sempre abrem no Drive.
- Indexação: o Drive não tem data de pasta confiável, então é relistado inteiro, no máximo a cada 12 h na
  abertura do app (sempre ao adicionar ou em "Reindexar"). Com falha de rede não há poda do índice.
- Sem rede: a pasta continua navegável pelo cache, com aviso. Desconectar revoga o acesso e apaga o índice do Drive.

### Streaming para outros apps (VLC, player nativo…)

- `DriveStreamProvider` entrega um `content://` cujo descritor tem acesso aleatório
  (`StorageManager.openProxyFileDescriptor`, API 26+). Nada é gravado em disco.
- **Leitura em blocos com download antecipado (v0.5.3):** blocos de 128 KB num cache em memória de até
  32 MB por arquivo aberto (só durante o streaming). Até 3 "faixas" baixam em segundo plano, cada uma numa
  conexão sequencial (`Range: bytes=N-`), mantendo 8 MB à frente da última leitura da sua região; um salto do
  player reposiciona a faixa usada há mais tempo. Blocos já no cache não são baixados de novo.
  Motivo: o player nativo da Samsung lê áudio e vídeo em pontos alternados e relê trechos; servido sob demanda
  numa só conexão, cada alternância virava uma requisição (~45 em 50 s) e o vídeo congelava a cada ~5 s.
- Faixas, conexões **e o cache** liberados após 20 s sem leituras (vídeo pausado; o VLC segura o descritor até o
  processo dele morrer) e recriados na próxima leitura (~1 s).
- Ao sair da tela (`onTrimMemory` UI_HIDDEN) o app solta as miniaturas da RAM (ficam no disco). Medido com vídeo
  pausado no player nativo: **51–56 MB de PSS** (antes ~120 MB + até 32 MB de cache do streaming); retomada sem erro.
- **Serviço em primeiro plano** (`StreamService`, tipo `mediaPlayback`) iniciado no toque do arquivo: sem ele o
  Android 17 põe o processo em cache ~20 s depois que o player assume a tela e corta a rede
  (`UnknownHostException`, medido). Fica ativo **enquanto algum player estiver com um stream aberto** (pausas
  longas funcionam); para 15 s depois que o último stream é fechado, pelo botão "Parar" da notificação ou, por
  segurança, após 2 h sem leituras. O VLC só fecha o arquivo quando o processo dele termina.
  Exige `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (concedidas na instalação, sem pedido) —
  exceção aprovada à regra "só INTERNET".

Medido no VLC (SM-S911B, Wi-Fi):

| Caso | Resultado |
|---|---|
| Vídeo de 15 s (2,7 MB) | abre e toca em < 1 s (buffer de 1,75 s pronto em 859 ms), até o fim |
| Vídeo de 4,5 GB / 48 min, índice MP4 de 6,7 MB | começa em ~3,5 s; 2 min tocando + 2 saltos sem erro; 8 requisições, 155 MB lidos |
| Mesmo vídeo **sem** o serviço | erro de E/S ~25 s após o início (rede cortada) |
| Pausa de 6 min e retomada (2 testes) | serviço ativo o tempo todo, processo em primeiro plano, sem erro ao retomar |
| VLC fechado pelos recentes | o processo do VLC continua vivo segurando o arquivo; o serviço só para quando ele morre (15 s depois, medido) ou pelo teto de 2 h |

Player nativo da Samsung (vídeo de 1 GB):

| Versão | Resultado |
|---|---|
| v0.5.1 (sob demanda, 1 conexão) | áudio liso, imagem congela ~5 s a cada poucos quadros; 41 requisições em 47 s |
| v0.5.2 (cache + 4 conexões) | melhor, ainda com travadas; 12 requisições, 67 MB baixados para 25 MB lidos |
| v0.5.3 (download antecipado) | liso; 3 requisições, 20 esperas somando 3,2 s (início e saltos) |

### Configurar o OAuth (uma vez)

1. Em <https://console.cloud.google.com> crie um projeto e ative a **Google Drive API**.
2. **Tela de consentimento OAuth**: tipo "Externo", status "Em teste", adicione sua conta em "Usuários de teste"
   e o escopo `.../auth/drive` (leitura e edição desde a fase 7; escopo restrito: para publicar
   é preciso verificação do Google).
3. **Credenciais → Criar ID do cliente OAuth → Android**: pacote `app.index.files` e o SHA-1 da chave que assina o APK.
   Chave de debug desta máquina (também assina o release enquanto não houver `signing/`):
   `B5:19:2C:C8:90:87:4C:06:28:72:FE:D9:F3:1A:A7:C7:D4:67:60:58`
   (`keytool -list -v -keystore %USERPROFILE%\.android\debug.keystore -alias androiddebugkey -storepass android`).
4. Não há arquivo de configuração no app: o Google associa pacote + SHA-1 ao cliente. Pode levar alguns minutos para valer.

## Bloqueio do app (fase 6)

- Configurações → Segurança. Dois métodos: **bloqueio do celular** (PIN/padrão/senha/biometria
  do aparelho via `BiometricPrompt` com `DEVICE_CREDENTIAL`; `KeyguardManager` em API 26–28) ou
  **senha própria** (PIN 4–8 dígitos ou senha 4–64 caracteres) com biometria opcional.
- Só o hash fica salvo: PBKDF2WithHmacSHA256, 120 mil iterações, salt aleatório de 16 bytes,
  comparação em tempo constante (`MessageDigest.isEqual`), em SharedPreferences `lock`.
- Após 5 erros, cada novo erro impõe **5 min** de espera (persistida; vale mesmo fechando o app).
- Estado "desbloqueado" só na memória: processo novo começa bloqueado. Rebloqueio
  imediatamente / 30 s / 1 min / 5 min após sair. Seletor de pastas, login Google e a tela de
  senha do aparelho não contam como saída.
- `FLAG_SECURE` ligado por padrão (apps recentes em branco, sem captura de tela).
- Se o bloqueio de tela do celular for removido, o app exige criar uma senha própria.
- "Esqueci a senha → Redefinir app" apaga configurações, índice, miniaturas, pastas e login do
  Drive (nunca os arquivos) e reinicia.
- Permissão nova: `USE_BIOMETRIC` (normal, concedida na instalação; não dá acesso a dados biométricos).

## Edição de arquivos (fase 7)

- Toque longo (ou ⋮ → Selecionar) entra no modo de seleção: Renomear, Copiar, Mover, Apagar,
  Selecionar tudo. Copiar/Mover guardam os itens e mostram "Colar aqui" em qualquer pasta.
  ⋮ → Nova pasta / Enviar arquivos para cá (seletor do sistema, vários arquivos).
- Contrato único em `FileSource` (createFolder, rename, delete, moveWithin, copyWithin,
  openRead, write); `FileOps` faz o resto igual para SAF e Drive, com cópia recursiva de pastas.
- Mesma raiz local: `DocumentsContract.moveDocument` (sem copiar bytes); entre Drives: PATCH de
  parents e `files.copy` no servidor. Entre origens: stream de 256 KB (upload retomável num PUT
  só no Drive). Arquivo pela metade é apagado em falha ou cancelamento.
- Apagar: local é definitivo (SAF não tem lixeira; o aviso diz isso); Drive vai para a lixeira.
- Nomes repetidos viram "nome (1).ext". Pasta para dentro dela mesma é recusada.
- Atalhos do Drive: renomear/mover/apagar é recusado (mexeria no original em outra pasta).
- Depois de cada operação: listagens das pastas mexidas regravadas no cache, descendentes de
  pastas apagadas/movidas removidos do índice, pastas novas indexadas (`Indexer.startSubtree`),
  thumbs antigas apagadas.
- Permissões: SAF de leitura **e escrita** (pastas antigas: readicionar uma vez, índice mantido);
  Drive passa a usar o escopo `drive` (reconectar uma vez).
- Segundo plano (v0.7.1): `TransferService` (serviço em primeiro plano tipo dataSync) ativo só
  durante a operação; cópias e envios continuam com o app fora da tela ou a tela apagada.
  Notificação sem nomes de arquivos (só "Item x de n" e botão Cancelar). Android 15+: limite de
  6 h/dia do tipo dataSync (`onTimeout` cancela a operação). Sem `POST_NOTIFICATIONS`, no Android
  13+ a notificação só aparece no gerenciador de tarefas. A janela de progresso é escondida
  enquanto o app está bloqueado.

## Pastas protegidas (fase 8)

- Ocultas só dentro do Index: nada muda nos arquivos (sem `.nomedia`, sem renomear). Proteger
  por seleção (⋮ → Proteger pasta) ou em Gerenciar pastas; acesso por ⋮ → Pastas protegidas.
- Cofre `files/vault/vault.bin`: JSON cifrado com AES-256-GCM (IV de 12 bytes + texto cifrado).
  A chave mestra fica no AndroidKeyStore (`index_vault`); dentro do cofre vai uma chave de dados
  aleatória, as entradas (raiz, ids e nomes do caminho, método) e a senha da lista, se houver.
- Abrir a lista: senha do app se o bloqueio estiver ativo, senão o bloqueio do celular, senão uma
  senha própria das pastas protegidas. Cada pasta: senha do app, bloqueio do celular ou senha
  própria (PBKDF2). Celular sem bloqueio → pasta passa a pedir
  senha própria.
- Ocultação: filtro no cache de listagem, no indexador (walk, raiz, subárvore), em `Roots.all`,
  na listagem do navegador e no seletor do Drive; contagens refeitas sem ela. Readicionar a
  pasta-raiz protegida é ignorado em silêncio.
- Índice próprio por pasta (`files/vault/<id>/index.bin`, cifrado; só em memória enquanto aberta)
  com busca dentro dela. Miniaturas cifradas em `files/vault/<id>/t/` (`VaultThumbs`).
- Sessão só em memória: tranca ao fechar a lista ou após o tempo fora do app (0/1/5/15 min,
  padrão 5). FLAG_SECURE sempre que alguma pasta protegida estiver aberta.
- Renomear/mover pasta local que contém pasta protegida atualiza o id dela (`Vault.remap`);
  copiar uma pasta que contém pasta protegida é recusado.
- Apagar pela listagem comum uma pasta que contém uma protegida é recusado (v0.13.6), com o mesmo
  erro genérico da cópia (`Vault.containsProtected`, pela origem e, no aparelho, pelo caminho).
  Até a v0.13.5 a protegida era apagada junto.

## Seleção aleatória (fase 9)

- Botão de dado na navegação e na pesquisa: toque sorteia, toque longo abre o painel
  (quantidade 5/10/20/50/100 ou 1–1000, tipo fotos/vídeos/ambos, subpastas na navegação). Os
  valores ficam como padrão (`Prefs.random*`, também em Configurações → Seleção aleatória).
- `RandomPick`: origem filtrada pelo tipo e sem ids repetidos; Fisher–Yates parcial com
  `SecureRandom` (sem repetição; origem menor que N → todos, embaralhados).
- Navegação: origem = itens visíveis da pasta (mesmos filtros da listagem); com subpastas,
  mais `ListingCache.filesUnder` / `VaultIndex.filesUnder` (pula ocultos e pastas protegidas).
- Pesquisa: origem = resultados com os filtros ativos; se cortados em 5.000, a consulta é refeita
  sem o corte (`SearchQuery.limit`) só para o sorteio.
- A seleção sorteada substitui a lista: barra "N aleatórios de M" com "Sortear de novo" e
  "Lista completa" (ou voltar, que restaura a rolagem); ordenação e grade/lista valem para ela;
  sobrevive à ida a outra tela. Sem edição enquanto ativa (itens podem vir de subpastas).

## Pré-carga de miniaturas (fase 10)

- Só sob pedido: ⋮ → Carregar todas as miniaturas (pasta, pesquisa ou seleção sorteada).
  Substitui a antiga opção "pré-gerar miniaturas ao abrir a pasta".
- `thumbs/Preload`: 3 tarefas em paralelo, do item visível para fora; gera/baixa no disco o que
  falta (nunca os originais) e carrega na RAM (RGB_565, 256 px) até o orçamento.
- Orçamento: 1/4 de `ActivityManager.memoryClass` (máx. 1/3 do heap; sem largeHeap). Durante a
  sessão o LruCache comum só ganha esse teto (`resize`), então a RAM nunca passa dele; ao
  liberar volta ao teto normal (32 MB) e o excedente sai. Se não coube tudo, ao parar a rolagem
  carrega do disco a janela de ~3 telas acima e abaixo.
- Progresso "1.240 / 5.000 (54 MB)" com Cancelar; raio na barra superior enquanto há RAM extra
  (toque: situação, Parar/Liberar). Aviso antes de começar se o que falta não cabe no limite do
  cache em disco (estimativa de 16 KB por miniatura).
- Liberação da RAM (o disco fica): sair da lista sem voltar (1 min), app em segundo plano
  (2 min), sem interação (5 min) — configuráveis em 1/2/5/10 min; `onTrimMemory` por falta de
  memória libera na hora. Trancar pasta protegida também libera.
- Drive "só via Wi-Fi" (padrão ligado): miniaturas do Drive puladas em dados móveis (contadas no
  aviso final). Permissão nova: `ACCESS_NETWORK_STATE` (normal; só lê o tipo de conexão).

## Temas (fase 11)

- 20 temas só de cores (sem imagens): claros Papel, Areia, Céu, Menta, Lavanda, Pêssego, Nuvem,
  Limão, Rosa Antigo, Ártico; escuros OLED Puro, Grafite, Meia-Noite, Floresta, Vinho, Âmbar,
  Ametista, Oceano, Café, Neon. Cada um é um estilo `Theme.Index.<id>` que define os atributos
  `idx*` (fundo, superfície, barra superior, barra de navegação, texto, texto secundário,
  destaque, texto sobre destaque, seleção, aviso). `Theme.Index.Base` liga os atributos do
  sistema a eles; `@color/bg`, `@color/text` etc. são seletores em `res/color/` que apontam para
  `?attr/idx*`, então layouts e vetores existentes seguem o tema sem mudanças.
- Contraste WCAG AA (≥ 4,5:1) conferido por script em todos os pares: texto/fundo, texto/
  superfície, texto/barra, secundário/fundo e superfície, destaque/fundo e superfície,
  texto sobre destaque, aviso/fundo e superfície. Pior caso: 4,56:1 (destaque do Areia).
- Claro e escuro escolhidos à parte (Configurações → Aparência → Tema claro / Tema escuro), em
  grade com prévia desenhada (`ThemeUi.Preview`: barra, grade com item selecionado, botão,
  barra de navegação). Modo: seguir o sistema, sempre claro, sempre escuro ou por horário
  (padrão escuro das 19:00 às 07:00; reavaliado ao abrir e na virada, com o app na tela).
- Sem "piscar": o estilo é aplicado antes de `super.onCreate`; no Android 12+ o modo vai para
  `UiModeManager.setApplicationNightMode` (o sistema já abre a janela no claro/escuro certo);
  antes disso, `AppCompatDelegate`. A janela de abertura usa Papel/Grafite.
- Edge-to-edge em todas as versões: a toolbar cresce sob a barra de status (cor da barra
  superior) e o fundo atrás da barra de navegação/teclado usa a cor da barra de navegação.
- "Preto real" virou o tema OLED Puro (quem usava começa nele).

## Seleção por arraste (v0.11.1)

- Navegador (grade e lista): toque longo num item e, sem soltar, arrastar desenha uma área
  retangular; todos os itens que ela toca entram na seleção. Começando num item que ficou
  desmarcado, a área desmarca. Ao encolher a área, os itens voltam ao estado anterior.
- Perto da borda de cima/baixo (~72 dp) a lista rola sozinha, mais rápido quanto mais perto; a
  área fica presa ao ponto inicial e acompanha a rolagem.
- `ui/DragSelect` (ItemDecoration + OnItemTouchListener): células de tamanho único, então a área
  vira um bloco linhas × colunas calculado por posição (itens fora da tela também entram); a cada
  movimento só a união do bloco antigo com o novo é revisitada. Sem dependências novas.
- Fora da seleção aleatória (sem edição) e da pesquisa (sem modo de seleção).

## Tablet, teclado, mouse e pinça (fase 12)

- **Colunas pela largura**: a preferência é o tamanho mínimo da miniatura (`Prefs.thumbDp`,
  em Configurações → Tamanho mínimo das miniaturas); colunas = largura da lista ÷ tamanho.
  `ui/GridZoom` recalcula a cada mudança de largura/altura da lista (girar, multi-janela,
  painel lateral) mantendo o item do topo no lugar. Quem usava "N colunas" começa no
  equivalente (3 colunas → 112 dp).
- **Pinça** (também Ctrl + roda do mouse, Ctrl + `+`/`−` e ⋮ → Miniaturas maiores/menores):
  degraus lista com detalhes → 64, 80, 96, 112, 128, 160, 200, 256, 320, 400, 560 dp →
  uma por tela. Degraus que não mudam as colunas na largura atual são pulados; o item sob os
  dedos fica parado. "Uma por tela": coluna única com altura limitada à tela e a imagem
  inteira (`FIT_CENTER`).
- **Miniaturas por largura da célula**: 256 px; 384 px acima de ~420 px de célula; 768 px
  acima de ~700 px (coluna única). Chave com sufixo por tamanho; apagar/mover limpa todos.
- **Dois painéis** com janela ≥ 840 dp (Tab S7+ nas duas orientações; S23 nunca): pastas
  fixas à esquerda (`HomeFragment.newPane`, 26% da largura, 260–360 dp), conteúdo à direita;
  escolher uma pasta à esquerda substitui o que está aberto. Sem layouts por qualificador:
  a Activity trata giro/redimensionamento sem recriar, então o painel é ligado em código.
- **Teclado**: setas navegam pelos itens (contorno de foco), Enter abre, Backspace/Esc
  voltam, Ctrl+F pesquisa (na pasta atual), Ctrl+A seleciona tudo, Delete apaga a seleção,
  F2 renomeia. **Mouse**: clique direito num item abre o menu de ações (Abrir, Renomear,
  Copiar, Mover, Apagar, Proteger); roda com Ctrl muda o tamanho.

- **Seleção no sorteio e na pesquisa** (v0.12.2): toque longo e arraste também no resultado do
  sorteio e na pesquisa. Sem edição ali (itens de várias pastas): "Abrir com…", "Selecionar
  tudo" e, na pesquisa, "Ir para a pasta". Na pesquisa o toque longo seleciona; as ações do
  item ficam no clique direito do mouse.
- **"Abrir com…"** (v0.12.3), com um arquivo selecionado: lista própria de apps (`ui/OpenWith`,
  `queryIntentActivities`), que não lê o arquivo — a janela do sistema lia o streaming do Drive
  inteiro antes de aparecer. O app escolhido recebe o mesmo Intent da abertura normal.
  Configurações → Abrir com… → Players da lista limita a lista aos players marcados (vazio =
  todos; se nenhum marcado abre o tipo, mostra todos). Manifesto: `<queries>` para VIEW de
  vídeo/imagem/áudio/arquivos (visibilidade de pacotes do Android 11+; não é permissão).

## Visualizador de fotos, compartilhar e listas de apps (v0.12.4)

- **Visualizador interno** (`ui/viewer`): tocar numa foto (pasta, sorteio, pesquisa) abre em
  tela cheia; vídeos seguem abrindo como antes. Configurações → Navegação → "Abrir fotos no
  visualizador do Index" (ligado por padrão). Páginas num `RecyclerView` com `PagerSnapHelper`,
  só fotos da lista, na ordem dela; barra (nome, "3 / 120", Compartilhar, Abrir com…) e setas
  laterais somem com um toque, junto com as barras do sistema. Teclado: setas/PgUp/PgDn/
  Home/End; Esc/Backspace fecha. Roda do mouse dá zoom. Ao fechar, a grade rola até a foto.
- **Zoom mantido entre fotos**: o estado do `ZoomImageView` é normalizado (zoom 1 = foto
  inteira; centro em fração da imagem), então vale para qualquer resolução e para a próxima
  foto — ela abre com o mesmo zoom na mesma região. As vizinhas já recebem o estado.
- **Leve** (`ViewerLoader`): miniatura da grade na hora (se estiver na RAM, `cachedAny`), depois
  a base com lado ≈ tela em RGB_565 (Drive: miniatura `=sN` até 1,5× a tela, sem baixar o
  original). Só 3 bases na memória (atual e vizinhas); tudo liberado ao fechar. Com zoom além
  da base, arquivos locais ganham um **recorte nítido** só da área visível
  (`BitmapRegionDecoder`, amostragem pela escala, rotação EXIF mapeada; espelhamentos sem
  recorte). `FileSource.openFd` dá o descritor (local; Drive não tem).
- **Compartilhar** (barra de seleção na pasta/sorteio/pesquisa, clique direito e visualizador):
  um ou vários arquivos (pastas não). Lista própria de apps, aberta na hora; locais vão com a
  Uri do SAF, do Drive com o mesmo link de streaming dos players (`FileSource.shareUri`;
  quem recebe lê direto, sem download prévio; o serviço de streaming se encerra sozinho se
  nada abrir). Manifesto: `<queries>` para SEND e SEND_MULTIPLE.
- **Listas de apps** em Configurações: "Players de vídeo da lista" (vídeo e áudio),
  "Visualizadores de imagem da lista" (fotos) e "Apps da lista de compartilhar". Vazio = todos;
  se nenhum marcado serve, mostra todos; "Mostrar todos os apps" no fim. Outros tipos no
  "Abrir com…" mostram todos os apps.
- **Configurações em todas as telas**: último item do menu ⋮ (menos na própria tela).

## Polimento (fase 13)

- **Pasta protegida órfã**: apagar uma pasta que continha uma pasta protegida deixava a entrada
  no cofre. Agora apagar (ou mover por cópia) tira do cofre as proteções dela e de dentro dela,
  com o índice e as miniaturas cifradas (`Vault.forgetDeleted`, `Protection.onFolderDeleted`).
  Entradas órfãs antigas saem com "Remover proteção" na lista.
- **Acessibilidade**: todos os botões de imagem têm descrição; itens selecionados são
  anunciados como "Selecionado" pelo TalkBack; fotos do visualizador são lidas pelo nome.
  Estados vazios com texto e ação (pasta vazia, sem pastas, sem resultados, Drive vazio).

- **Ícone (v0.13.2)**: "fichário com abas" na paleta "noite roxa" (fundo `#1B1830`, ficha
  clara, abas âmbar/verde/rosa), escolhido entre 5 propostas e 3 variações escuras. Adaptativo e
  100% vetorial, com camada monocromática para os ícones temáticos do Android 13+.
- **Configurações reorganizadas (v0.13.2)**, do uso diário ao raro: Aparência · Navegação
  (Exibição, Ordenação padrão, Arquivos e fotos) · Abrir e compartilhar (as 3 listas de apps) ·
  Seleção aleatória · Google Drive · Miniaturas · Pré-carga · Segurança · Dados do app
  ("Redefinir app" sozinho no fim, em cor de aviso) · Sobre (versão instalada). Seções separadas por linhas finas.
- **Pastas bloqueadas (v0.13.3)**: o seletor do sistema recusa a Download inteira e as raízes
  do armazenamento desde o Android 11. "Adicionar pasta local" agora abre um seletor próprio
  (`LocalPickerFragment`: volumes → pastas, mesmo layout do seletor do Drive) e a pasta é lida pelo
  caminho (`FsSource`, `java.io.File`; raiz com `source = file`). Ids são caminhos absolutos, então
  cofre, índice, busca e cópia/movimentação funcionam igual. Outros apps recebem Uri do FileProvider
  (`external-path`). Miniaturas: `ImageDecoder` pelo caminho; vídeo com `ThumbnailUtils`.
  Permissão revogada: a pasta aparece indisponível e "Readicionar" pede de novo.
  Testado no S23: Download com 394 itens, seletor, miniatura, visualizador e compartilhar.
- **Pastas sempre em dia (v0.13.4)**:
  - **Puxar para atualizar**: com a lista no topo, arrastar para baixo traz um círculo; soltando
    além do limite a pasta é consultada de novo (`PullRefresh`, sem biblioteca: um
    `OnItemTouchListener` que cede à pinça e ao arraste de seleção).
  - **Volta ao app**: a pasta aberta é consultada de novo (onStart) e o índice incremental roda
    outra vez se o app ficou mais de 10 s fora; só o que mudou é aplicado (DiffUtil).
  - **Aviso de atualizando**: o mesmo círculo gira quando a consulta passa de 400 ms com a lista
    do cache na tela (Câmera com 925 fotos: 1–4 s pelo SAF).
  - **Índice e subpastas**: a data de uma subpasta vinha da listagem guardada da pasta de cima,
    que não muda quando só a subpasta muda; arquivos novos em subpastas ficavam fora da busca e das
    contagens. Agora, com a pasta de cima reaproveitada, a data atual da subpasta é lida
    (`FileSource.folderMtime`: uma consulta de uma coluna no SAF; `lastModified` no caminho).
  - Testado no S23 com uma pasta temporária: volta pelos recentes, puxada, subpasta no índice.
- **Pasta inicial e Recentes (v0.13.5)**:
  - **Pasta inicial**: Configurações › Navegação › "Ao abrir o app" escolhe o que abre com o app
    (lista de pastas, Recentes ou uma pasta raiz). Subpastas pelo ⋮ da pasta ("Definir como pasta
    inicial"). Pasta removida, indisponível ou protegida: abre a lista; subpasta apagada: abre a raiz
    e ela passa a ser a inicial.
  - **Recentes**: pasta virtual (`RecentSource`, raiz -10 fora do banco) no topo da lista, com os
    arquivos adicionados ou modificados nos últimos 30 dias em todo o aparelho (MediaStore, até 500,
    mais novos primeiro). Fora: pastas protegidas, ocultas e Android/data e obb. Abrir, compartilhar,
    renomear, mover e apagar funcionam; criar pasta, enviar, colar e buscar ficam ocultos. Precisa do
    acesso a todos os arquivos (API 30+); chave "Mostrar a pasta Recentes" para esconder.
  - Testado no Tab S7+: Recentes, pasta inicial em Recentes, raiz, subpasta e subpasta apagada.
- **Segurança de dados (v0.13.6)**: chave de assinatura copiada para `signing/` (ver "Compilar") e
  apagar uma pasta com protegida dentro passou a ser recusado. Testado no S23: apagar arquivo em
  pasta adicionada pelo caminho (Download); apagar pasta com protegida dentro (recusado, nada
  apagado); a mesma pasta sem a proteção (apagada); arquivo de pasta protegida fora de Recentes
  (presente na MediaStore com data de hoje, ausente da lista).
- **Filtros na Recentes (v0.13.7)**: botão de funil (só em Recentes) com tipo — todos, fotos,
  vídeos, áudio, documentos (tipo do Android + PDF, texto e Office pelo mime) ou APKs — e período
  (7, 30 ou 90 dias). Feito na consulta à MediaStore (`MEDIA_TYPE`/`MIME_TYPE`), salvo nas
  preferências; a linha da lista de pastas mostra o filtro ("Fotos · últimos 7 dias"). Testado no
  Tab S7+: APKs (5 na lista = 5 na MediaStore), fotos em 7 dias (só imagens), documentos (só PDF e
  HTML) e a descrição no painel lateral. v0.13.8: linha divisória entre os dois grupos do menu
  (`MenuCompat.setGroupDividerEnabled`).

### Relatório de desempenho (S23, Android 17, v0.13)

| Medida | Resultado |
|---|---|
| Abertura a frio (`am start -S -W`, 6×, logo após instalar) | 128–275 ms; mediana ~166 ms. As 2 primeiras incluem a compilação pós-instalação; estável ~130–160 ms |
| Memória na tela inicial (PSS) | 77 MB no total: Java 8,5 MB, nativa 12 MB, gráficos 45 MB (texturas da GPU) |
| Rolagem (pasta Camera, ~900 fotos, modo lista; 30 arrastes rápidos, `gfxinfo`) | 3.817 quadros, 0,34% atrasados (13); mediana 7 ms, p90/p95 13 ms, p99 14 ms; nenhum upload lento de bitmap, 1 quadro lento na thread de UI |
| Memória (v0.13 → v0.13.1), mesmo roteiro: abrir Camera, 30 arrastes | ver tabela abaixo |

**Pico de memória reduzido (v0.13.1).** Miniaturas que saíam do cache (teto de 32 MB) seguiam
vivas até o GC rodar, com a cópia delas na GPU: o heap nativo chegava a 77 MB e o `Gfx dev` a
77 MB. Agora cada uma é liberada (`recycle`) ao sair do cache — na hora, se não está em
nenhuma célula, ou quando a última célula que a mostra troca de imagem (contagem por view,
com referências fracas). Isso também solta a textura no driver.

| Momento (PSS, KB) | v0.13 total | v0.13 nativa | v0.13 Gfx dev | v0.13.1 total | v0.13.1 nativa | v0.13.1 Gfx dev |
|---|---|---|---|---|---|---|
| Camera aberta | 86.485 | 14.648 | 2.420 | 88.915 | 15.588 | 2.304 |
| Logo após rolar | 324.945 | 77.148 | 77.012 | **227.477** | **48.716** | **43.916** |
| Parado 15 s | 278.126 | 49.756 | 77.012 | **207.390** | 49.088 | **43.916** |
| Segundo plano 8 s | 193.252 | 49.812 | 57.164 | **125.748** | **15.692** | **40.480** |

O resto dos gráficos é do sistema: ~40 MB de buffers da tela (`EGL mtrack`, fixo) e o cache de
texturas do HWUI/driver (`GL mtrack` ~54 MB), que o Android solta sozinho quando precisa.
Rolagem igual depois da mudança (3.863 quadros, 0,49% atrasados, p99 14 ms).
| Teto da memória de miniaturas | 32 MB (1/8 do heap, com teto) |
| Visualizador | 3 fotos base (≈ 5 MB cada em RGB_565 na tela do S23) + 1 recorte |

### Relatório de tamanho do APK (v0.13: 962.857 bytes, 940 KB)

| Parte | No APK | Descompactado |
|---|---|---|
| Código (`classes.dex`, R8) | 626 KB | 1,26 MB — ~142 KB são do Play Services Auth |
| Recursos (`res/`, 347 arquivos, todos vetoriais/XML) | 149 KB | 264 KB |
| `resources.arsc` (só português) | 142 KB | 142 KB |
| Outros + assinatura | 5 KB | 14 KB |

De 529 KB (fase 0) a 940 KB em 13 fases: Drive (+142 KB de Play Services), bloqueio e
cofre, edição, temas e visualizador. Sem bibliotecas nativas (`lib/` vazio).

## Leitor de documentos (v0.14.0)

Abre dentro do app, só para ler: PDF, `.docx`/`.doc`, `.xlsx`/`.xls`, `.pptx`/`.ppt`,
`.odt`/`.ods`/`.odp`, `.rtf`, `.txt` e afins (json, xml, log, código), `.md`, `.csv`/`.tsv` e
`.html`. Chave em Configurações → Navegação → Arquivos ("Abrir documentos no leitor do Index"); desligada,
volta a abrir no app externo. Barra com Compartilhar e Abrir com.

- **Sem dependências novas.** PDF pelo `PdfRenderer` do Android numa RecyclerView própria
  (`PdfView`): páginas renderizadas sob demanda numa thread só, cache LRU de bitmaps (≤ 1/5 do
  heap), pinça, toque duplo (2,5×) e arraste, re-render nítido ao parar o zoom. Os demais
  formatos são convertidos em HTML simples e mostrados num WebView com JavaScript, rede, arquivos
  e navegação desligados (`loadDataWithBaseURL("about:blank")`, todo texto escapado).
- **Office e LibreOffice novos** são ZIP de XML: lidos na memória (`ZipInputStream`, sem cópia em
  disco — importa para as pastas protegidas) com `XmlPullParser`. Word: títulos, negrito/itálico/
  sublinhado, listas e tabelas. Excel/Calc: todas as abas, strings compartilhadas, datas pelo
  formato da célula, números com vírgula. PowerPoint/Impress: slides na ordem, título em destaque.
- **Office 97–2003** (`.doc`, `.xls`, `.ppt`): leitor próprio do contêiner OLE2 e dos formatos
  binários — tabela de peças do Word (texto e tabelas), registros BIFF8 do Excel (SST, números,
  RK, fórmulas com resultado, datas) e átomos de texto do PowerPoint por slide.
- **Limites** para ficar rápido e não estourar memória: texto até 4 MB, binários até 64 MB, 5.000
  linhas e 200 colunas por planilha, HTML final até 6 milhões de caracteres (aviso de "cortado").
  Arquivo com senha mostra a mensagem certa, sem travar.
- Testado no Tab S7+ com 16 arquivos gerados no Word, Excel e PowerPoint (e escritos à mão): todos
  abrem; tabelas do `.doc` e do `.rtf` como tabela, datas e decimais certos, página HTML com fundo
  branco, PDF com contador de páginas.
- **Correção (mesmo dia):** páginas de PDF ficavam em branco. A lista pré-carrega a próxima página
  e guarda as que saem da tela; quando voltam, não passam de novo pelo `onBindViewHolder`, e a
  imagem pronta só ia para as páginas já na tela. Agora os holders ligados ficam num conjunto e
  `onViewAttachedToWindow` confere a imagem. Testado com um PDF de 20 páginas (tablet) e no S23.
- **Word com formatação (v0.14.1).** `Docx` lê `styles.xml` (estilos com herança `basedOn` e os
  padrões do documento), `numbering.xml` (listas numeradas 1./a./i., marcadores, recuo por nível,
  início redefinido) e as imagens de `word/media/` (PNG, JPEG, GIF, BMP, WebP embutidos como
  `data:`; até 4 MB cada e 10 MB no total; EMF/WMF viram "[imagem]"). Aplica tamanho, cor, realce,
  família (serifa/sem serifa/monoespaçada), negrito, itálico, sublinhado, tachado, sobrescrito,
  maiúsculas e texto oculto; alinhamento, recuos, espaçamento antes/depois, entrelinha e
  sombreamento; tabelas com células mescladas na horizontal e sombreadas; caixas de texto. Ignora
  revisões apagadas e formatação antiga de revisão. O texto normal do documento vira 16 px e o
  resto é proporcional. Mostrado como folha branca com as cores do documento (não segue o tema
  escuro). Cores e fontes são validadas antes de entrar no CSS. `.doc` (97–2003) segue só texto.
  Testado no Tab S7+ com documento gerado no Word (título, títulos coloridos, cores, tamanhos,
  alinhamentos, recuo, listas, tabela sombreada e imagem).
- **v0.14.2.** `DocActivity`: o Index aparece no "Abrir com" de outros apps para os formatos do
  leitor (PDF, Office, LibreOffice, RTF, texto, Markdown, CSV, HTML); tela só do documento, sem o
  resto do app; voltar retorna a quem chamou. `UriSource` lê o arquivo recebido (só leitura).
  `DocFmt`: `.doc` 97–2003 com formatação (folha de estilos STSH, FKPs de CHPX/PAPX, listas
  PlfLst/PlfLfo, tabelas por marca de célula/linha); sem sombreamento de tabela e sem imagens
  ("[imagem]"); se algo falhar, cai no modo só texto. Testado no Tab S7+ (abertura externa de
  .docx e .doc; .doc convertido pelo Word e o de teste antigo).

## Recentes do Drive e pastas Recentes adicionadas (v0.15.0)

- **Recentes do Drive**: pasta virtual (`DriveRecentSource`, raiz -11 fora do banco) com os
  arquivos criados ou modificados no Drive no período, mais novos primeiro (até 500; pastas e
  atalhos de fora). Mesmos filtros da Recentes do aparelho (tipo e 7/30/90 dias, compartilhados);
  em Documentos entram também Documentos, Planilhas e Apresentações Google. Abrir, miniaturas,
  compartilhar, renomear, mover e apagar como nas pastas do Drive.
- Arquivos dentro de pastas protegidas do Drive ficam de fora: o app lista uma vez as subpastas
  das protegidas (guardado por 10 min) e compara com as pastas pai de cada arquivo.
- **Nada vem de fábrica**: as duas Recentes são adicionadas como as outras pastas ("Adicionar pasta
  de" e o "+" de Gerenciar pastas), pedem a permissão ou o login se faltar e saem pelo ⋮ "Remover".
  A chave "Mostrar a pasta Recentes" saiu; quem atualiza mantém as que já via.
- **Posição da lista**: ao voltar de uma imagem, de outro app ou do processo recriado, a pasta
  continua onde estava (e as pastas de cima também).
- Testado no S23.

## Salvar no Index (v0.16.0)

- O Index aparece no menu de compartilhar do Android como **Salvar no Index**, para um ou vários
  arquivos de qualquer tipo (SEND/SEND_MULTIPLE na `MainActivity`).
- Abre a lista de pastas (com o bloqueio do app, se ligado); em qualquer pasta do aparelho ou do
  Drive aparece a barra "N arquivos para salvar" com **Salvar aqui** e **Cancelar** (a mesma barra
  do colar). Salvar usa a cópia de "Enviar arquivos" (`FileOps.upload`): nomes repetidos ganham
  outro nome, nada é sobrescrito. Ao terminar, volta para o app que compartilhou; com erro, mostra o
  motivo e deixa escolher outra pasta. Cancelar ou voltar também retorna ao app de origem.
- Recentes não recebe arquivos (a barra não aparece). Compartilhamento só de texto: avisa e fecha.
- Testado no S23.

## Player de vídeo (v0.17.0)

- `ui/video/VideoFragment` (Media3/ExoPlayer, no `viewer_host` como o visualizador de fotos).
  Arquivo local pelo caminho, SAF pela Uri do documento, Drive pelo link de streaming do app.
- **Gestos**: toque mostra/esconde os controles (somem em 3 s); dois toques à direita/esquerda
  avançam/voltam (10 s por padrão, 5 a 60 s nas Configurações; toques seguidos somam); segurar
  acelera para 2x até soltar. Teclado: espaço, setas, J/K/L, Esc.
- **Linha do tempo com ajuste fino** (`FineSeekBar`): tocar pula; arrastando, quanto mais o dedo sobe
  acima da barra, mais devagar a posição anda (1, 1/2, 1/4, 1/8, 1/16), com busca do quadro exato e
  tempo com décimos.
- **Trilhas**: escolha de áudio (com idioma, canais e codec) e de legenda (com "Desligada").
  Legendas embutidas (SRT, ASS/SSA, VTT, TTML, PGS, VobSub, CC) e externas com o mesmo nome do
  vídeo (`Filme.srt`, `Filme.pt-BR.srt`; .srt/.vtt/.ass/.ssa/.ttml).
- **Formatos**: contêineres MP4/M4V/MOV, MKV, WebM, AVI, FLV, TS/M2TS, 3GP, OGG; vídeo H.264,
  H.265, VP8, VP9, AV1, MPEG-4 Part 2 (pelos decodificadores do aparelho, com fallback para o de
  software); áudio AAC, MP3, Opus, Vorbis, FLAC, PCM, AC-3/E-AC-3. Sem DTS/TrueHD/WMA. Formato não
  suportado: aviso com "Abrir em outro app".
- **Para outro app direto**: WMV/ASF (sem leitor nem decodificador no Android; só com FFmpeg ou
  libVLC, de 3 a 30 MB) e GIF (o visualizador mostraria parado; também sai da sequência de fotos).
- Pausa ao sair da tela, ao bloquear e ao desconectar o fone. Chave "Abrir vídeos no player do
  Index" (ligada). Vídeos da pesquisa também abrem no player.
- APK: +525 KB (1.047 KB para 1.572 KB). Testado no S23.

## Digitalizar documentos (v0.18.0)

- Menu da pasta, "Digitalizar documento": abre o scanner do Google Play services (ML Kit,
  modo completo): bordas e corte automáticos, filtros, limpeza de sombras e manchas, flash, várias
  páginas e importar da galeria. A câmera é dele: o Index não pede permissão de câmera.
- Ao voltar, pergunta como salvar (lembra a escolha): PDF com todas as páginas, imagens JPG (uma
  por página) ou os dois, na pasta aberta (do aparelho ou do Drive), com nomes
  "Digitalização AAAA-MM-DD HH.MM.SS" (" - página N" nas imagens). Usa `FileOps.upload` com nomes.
- R8: regra para manter os `ComponentRegistrar` (criados por reflexão a partir do manifesto); sem
  ela o scanner caía com NullPointerException ao abrir.
- O flash é da tela do Google: liga/desliga, sem intensidade. Ajuste de intensidade exigiria tela de
  câmera própria (Camera2, `FLASH_STRENGTH_LEVEL`, Android 15+).
- APK: +107 KB (1.572 KB para 1.679 KB). Testado no S23.

## Atalhos no ícone e na tela inicial (v0.19.0)

- Segurando o ícone do app: **Recentes**, **Digitalizar** e (v0.20.0) **IndexWeb**
  (`res/xml/shortcuts.xml`, ações próprias tratadas no `onCreate` e depois do desbloqueio).
  Digitalizar reaproveita o fluxo do "Salvar no Index": escolhe a pasta e volta.
- Gerenciar pastas, menu de cada pasta: "Adicionar atalho à tela inicial" (atalho fixado,
  `ShortcutManagerCompat.requestPinShortcut`); abre a pasta por cima da lista. Pasta removida do
  Index: o atalho é desativado com aviso.
- Saiu o botão de alternar grade/lista da barra: a troca é só pela pinça.

## IndexWeb: acesso pelo computador (v0.20.0)

- Menu ⋮ (ou atalho do ícone) → IndexWeb → Ligar. O navegador do PC, na mesma rede, abre
  `http://index.local:8080` (nome fixo, mDNS próprio em `web/MdnsResponder.kt`) ou o endereço com
  números. Só endereços de rede local aparecem (Wi-Fi, roteador do celular, cabo/USB; fora dados
  móveis, VPN, Wi-Fi Direct).
- Servidor HTTP/1.1 próprio (`web/WebServer.kt`, sem biblioteca): keep-alive, Range (vídeo com
  avanço), zip em fluxo, envio por PUT com arquivo temporário. Página única em
  `assets/web/index.html` (modelo 1 escolhido pelo usuário): árvore de pastas, volumes com uso,
  bateria e aparelho, lista ou miniaturas (P/M/G, fotos com EXIF e vídeos), seleção múltipla,
  baixar vários (.zip ou separados), enviar vários ou pasta inteira (3 ao mesmo tempo, arrastar e
  soltar), nova pasta, renomear, mover, copiar, apagar, pesquisa e visualização.
- Segurança: senha definida no app (PBKDF2; 5 erros = 5 min de espera), sessão por cookie
  HttpOnly/SameSite=Strict, cabeçalho próprio em toda ação, Host só IP/localhost/index.local
  (contra DNS rebinding), caminhos presos ao volume, pastas protegidas invisíveis e bloqueadas,
  SVG/HTML nunca abertos inline. Sem criptografia: só redes de confiança (aviso na tela).
- Serviço em primeiro plano (dataSync) com WifiLock e WakeLock; desliga após 30 min sem uso.
- Android 17: a permissão de rede local é obrigatória (sem ela as conexões do PC expiravam).
- Configurações reorganizadas em categorias (Aparência, Navegação e arquivos, Abrir e compartilhar,
  Miniaturas, Google Drive, Segurança, IndexWeb, Dados e sobre); menu da pasta com submenus
  "Adicionar" (nova pasta, enviar, digitalizar) e "Tamanho das miniaturas".
- Compilação: cache de configuração e compilação paralela no `gradle.properties`.
- Testado no S23 (página, nome index.local, Wi-Fi e roteador do celular).

### Página no celular e no tablet (v0.21.0)

- Só CSS e um pouco de JS em `assets/web/index.html`; no computador nada muda.
- Até 1100 px: barra lateral mais estreita. Até 760 px: pastas, armazenamento e aparelho numa
  gaveta (botão ☰), caminho numa linha que rola, busca na largura toda, botões numa faixa que rola,
  lista só com nome e tamanho, painel de envio, visualização e diálogos ajustados à tela.
- Tela de toque: um toque abre, segurar seleciona; com seleção ativa o toque marca/desmarca e a
  barra mostra só as ações da seleção e "✕ Limpar". Alvos maiores, caixas de seleção sempre
  visíveis nas miniaturas, deslizar troca de arquivo na visualização (exceto PDF e texto).
- Testado no navegador em tamanho de celular e tablet; instalado no S23 e no Tab S7+.

### Layouts, aparelho na entrada e desligar de verdade (v0.22.0)

- Seis layouts, escolhidos em "Layout" (ou ⋯ › Trocar layout) e salvos em cada navegador:
  Clássico (o de antes), Galeria (fotos e vídeos por data, filtros por tipo), Colunas (uma
  coluna por pasta e detalhes à direita), Painel duplo (A e B, F5 copia e F6 move para o outro),
  Painel inicial (armazenamento, arquivos por tipo e recentes de todo o aparelho) e Lista com
  comandos (ações na linha, caminho editável). Ctrl+K abre os comandos em qualquer um.
- Novas rotas: `/api/hello` (nome e modelo do aparelho, sem login, para a tela de senha),
  `/api/stats` (contagem e tamanho por tipo e 24 fotos/vídeos recentes, pelo MediaStore, 30 s em
  cache) e `/api/kind` (até 1000 arquivos de um tipo). Pastas protegidas e ocultas ficam de fora.
- Tela de senha mostra o nome do aparelho (o das configurações do Android) e o modelo.
- Desligar fecha todas as conexões abertas, não só a porta: antes, um navegador já conectado
  seguia respondendo por até 60 s e transferências continuavam. Testado no Tab S7+: a conexão
  caiu na hora e uma nova foi recusada. A página mostra "Sem conexão" (confere a cada 20 s).
- Permissão de notificação (Android 13+), que faltava: sem ela a notificação do IndexWeb, com o
  botão Desligar, nunca aparecia.
- Testado no navegador em computador e celular; instalado no S23 e no Tab S7+.

## Botões flutuantes (v0.23.0)

- Três botões no canto de baixo da lista de pastas e de dentro das pastas: Recentes, Downloads
  e IndexWeb. Ficam 52 dp longe da borda direita, fora da faixa da rolagem rápida. Somem na
  seleção, com a barra de colar aberta, nas pastas protegidas e nas outras telas. As listas
  ganharam 88 dp de espaço no fim para o último item não ficar atrás deles.
- Ícones próprios: relógio com seta voltando (Recentes), seta descendo para a bandeja
  (Downloads) e computador com sinal de Wi-Fi (IndexWeb). Desligado: botão claro e sinal
  cortado por um traço; ligado: botão cheio na cor do tema e sinal aceso.
- Recentes abre a pasta Recentes do aparelho (como o atalho do ícone).
- Downloads abre a pasta Download; se não estiver na lista de pastas, adiciona e avisa (pede
  "Acesso a todos os arquivos" se faltar). Protegida: avisa e não abre.
- IndexWeb é uma chave: tocar liga ou desliga; se faltar senha ou permissão, abre a tela do
  IndexWeb, que pede o que falta e liga. Segurar abre a tela do IndexWeb.
- Testado no Tab S7+ (chave ligou e desligou o servidor; segurar abriu a tela); instalado no S23.

### Senha salva, instalar como app e Locais (v0.24.0)

- Tela de senha com "Salvar senha neste navegador": o cookie passa a durar 90 dias e vale
  depois de religar o IndexWeb. O celular guarda só o SHA-256 do token (preferências
  `web_remember`); Sair apaga aquele, trocar a senha no app apaga todos, redefinir o app também.
- "Instalar como app": `/manifest.webmanifest` e `/icon-192.png`/`/icon-512.png` (o ícone do app
  desenhado em PNG), sem login. No primeiro login a página pergunta se quer instalar; depois fica
  em ⋯, no menu lateral e no Ctrl+K. Em `http` da rede local o navegador não oferece o botão de
  instalar sozinho, então a página mostra os passos do menu de cada navegador (Chrome, Edge,
  Firefox, Android, Samsung Internet, iPhone/iPad). Aberta pelo IP, sugere instalar por
  `index.local`.
- A seção "Armazenamento" da coluna de pastas virou "Locais": Recentes (300 arquivos mais novos
  do aparelho, pelo MediaStore, `/api/kind?k=recent`), DCIM/Camera, Downloads, Memória interna e
  Cartão SD (com espaço livre). A árvore continua embaixo.
- Testado no navegador; no Tab S7+, manifesto e ícone respondem sem login e o resto pede login.
  Instalado no S23 e no Tab S7+.

### Nova aba, aviso ao sair, falhas explicadas e desligar ao fim (v0.25.0)

- EF10: abrir um arquivo leva a uma nova aba do navegador (`window.open`, `noopener`); o que o
  navegador não mostra é baixado. Sai o visualizador dentro da página.
- EF12: com envio, cópia, movimentação ou exclusão em andamento, o navegador pede confirmação
  ao fechar, recarregar ou voltar (`beforeunload`); Sair e Desligar também confirmam. O
  desligamento por inatividade já não ocorria durante transferências.
- EF13: o painel de envio mostra "Enviados X de Y", o motivo de cada falha (sem espaço, conexão
  perdida, nome inválido, sessão expirada) e "Tentar de novo (n)" só com os que falharam.
  `/api/transfer` e `/api/delete` devolvem `why` (motivo por item); a página lista os que falharam
  e tenta de novo só esses.
- EF14 (em parte): envio concluído sem falhas pergunta "Nada" ou "Desligar o IndexWeb" (dá para
  não perguntar mais). `POST /api/shutdown` (com login) responde e para o serviço; também em ⋯ e
  no Ctrl+K. Desligar o computador precisa de um programa auxiliar no PC e ficou para depois.
- Testado no navegador com servidor de teste; instalado no Tab S7+.

### Downloads pela página com janela de progresso (v0.26.0)

- Baixar no IndexWeb não entrega mais direto ao navegador: a página busca o arquivo (`fetch`),
  mostra nome, miniatura, barra, MB/s e tempo restante numa janela própria e, completo, salva de
  uma vez (Blob + `a download`). Os blocos vão para Blobs de 32 MB, que o navegador pode guardar
  em disco. Dois por vez; o resto em fila. Pastas e vários itens vão em .zip pelo mesmo caminho.
- Cancelar por arquivo ou tudo; falha mostra o motivo e "Tentar de novo", que continua de onde
  parou com `Range` (o .zip recomeça). "Salvar de novo" no que terminou.
- Limite de 4 GB no computador e 1 GB em celular/tablet; acima disso baixa direto pelo navegador
  e a janela avisa. (Gravar direto no disco exigiria https.)
- Envios e downloads dividem a mesma janela, com visual de cada layout: cartão (Clássico), vidro
  escuro com miniaturas (Galeria), faixa embaixo com cartões lado a lado (Colunas), caixa de
  terminal (Painel duplo), anel de porcentagem (Painel inicial) e barra estreita no centro (Lista
  com comandos).
- O aviso ao sair da página e a pergunta "Nada / Desligar o IndexWeb" passam a valer também para
  downloads.
- Testado no navegador com servidor de teste; instalado no S23.

## Drive guardado de vez (v0.27.0)

- **Miniaturas do Drive permanentes:** ficam em `files/thumbs_drive` (o sistema não apaga), com
  limite próprio (padrão 2 GB; 1 GB, 2 GB, 5 GB ou ilimitado em Configurações → Miniaturas). As
  miniaturas locais não as empurram para fora. Saem só quando o arquivo muda ou some (registro de
  mudanças), quando o limite enche, ao limpar o cache ou ao desconectar a conta.
- **Menos consultas:** pasta do Drive listada há menos de 10 min abre só da cópia salva. Depois
  disso, uma única consulta ao registro de mudanças do Drive (`changes`, token guardado por conta)
  diz quais pastas mudaram na conta inteira; só essas são listadas de novo. Toda pasta é relistada
  depois de 24 h. Puxar para atualizar sempre lista de novo.
- **Sem rede:** pastas já abertas continuam navegáveis com lista e miniaturas; o aviso "Sem
  conexão" aparece no máximo a cada 2 min e as miniaturas que falharam pela rede voltam a ser
  tentadas depois de 1 min.

## PDF com senha (v0.28.0)

- O leitor pede a senha ao abrir um PDF protegido (aviso de senha incorreta e nova tentativa) e
  abre pelo renderizador do Android (`PdfRenderer` + `LoadParams`): Android 15 ou mais novo, ou
  Android 11+ com a extensão S 13. Antes disso, aviso com "Abrir com…".
- "Lembrar a senha neste aparelho": cifrada com a chave-mestra do Android Keystore (AES-256-GCM),
  guardada sob um hash da origem e do id do arquivo (o nome do PDF não fica salvo). Senha lembrada
  que não serve mais é esquecida e o app pergunta de novo.
- Configurações → Segurança → "Senhas de PDF lembradas": quantas estão salvas e esquecer todas.

## Atalhos de teclado como no Explorador (v0.29.0)

No app (teclado físico) e no IndexWeb, em todos os layouts:

- **Setas:** ← → um item, ↑ ↓ uma linha da grade (um item na lista); Home/End; Page Up/Down.
  Sozinhas marcam o item em foco; Shift+setas seleciona a faixa; Ctrl+setas só move o foco
  (contorno à parte); Ctrl+Espaço marca/desmarca. Digitar letras pula para o nome (repetir a
  letra percorre). Enter abre; ao subir, o foco fica na pasta de onde se saiu.
- **Ações:** Ctrl+C / Ctrl+X / Ctrl+V (copiar, recortar e colar na pasta aberta), Ctrl+Shift+N
  (nova pasta), Alt+↑ (pasta acima), Alt+← / Alt+→ (voltar e avançar), Alt+Enter (propriedades),
  Shift+F10 ou tecla Menu (menu do item), F5 (atualizar; no app força consultar o Drive),
  Ctrl+F / Ctrl+E (pesquisa), Ctrl+Shift+1…6 (modo de exibição). Sem seleção, Delete, F2 e
  Ctrl+C/X valem para o item em foco.
- **App:** Ctrl+Shift+C copia o caminho.
- **IndexWeb:** Alt+←/→ são o voltar/avançar do navegador; no layout Colunas, ← sobe e → entra
  na pasta. O Chrome reserva Ctrl+Shift+N e Ctrl+Shift+C: nova pasta e "Copiar caminho" ficam
  na paleta (Ctrl+K) e no menu do item, junto com Colar e Propriedades.

## Android 10 sem seletor de pastas, como centrais multimídia (v0.29.1)

- Em aparelhos com Android 10 ou anterior que não têm o seletor de pastas do sistema (DocumentsUI),
  "Adicionar pasta local" usa o seletor próprio pelo caminho, com a permissão de armazenamento
  comum (`READ`/`WRITE_EXTERNAL_STORAGE` até o SDK 29 e `requestLegacyExternalStorage`).
- O IndexWeb liga no Android 10 com essa permissão (antes exigia o "Acesso a todos os arquivos",
  que só existe a partir do Android 11). Testado numa central multimídia de carro com Android 10.

## iVibes, downloads, legendas e configurações por módulo (v0.30.0)

- **iVibes (músicas):** página inicial com carrosséis (tocadas recentemente, artistas, álbuns, mais
  tocadas, gêneros, adicionadas recentemente, parecidos), páginas de artista e álbum, playlists e
  playlists automáticas por gênero, fila, aleatório e repetir. Toca em segundo plano com notificação,
  tela de bloqueio, fones/Bluetooth e central do carro (Media3 Session). "Abrir com" de outros apps
  abre só o player. Capas que faltam, fotos de artistas, populares e parecidos vêm do Deezer e o
  resumo da Wikipedia, enviando só nomes de artista/álbum/faixa com User-Agent genérico (desligável).
  Botão "Atualizar início" lê só o que mudou nas pastas e avisa quantas músicas entraram.
- **Gerenciador de downloads:** links http(s), torrents e links magnet (libtorrent), pausa, retomada,
  destino escolhido e velocidade de download e envio. Mostra também o que o próprio Index baixa:
  miniaturas, capas, arquivos do Drive para abrir, streaming e envios (marcados como cache e somem ao
  terminar), e as pastas do Drive mantidas offline, com pausa e retomada por pasta (download
  retomável por Range). Pasta offline incompleta ou interrompida ganha o selo de "parcialmente offline".
- **Pasta de galeria:** nas Configurações; uma vez definida, o atalho "Galeria" aparece no toque longo
  do ícone do app (atalho dinâmico; some ao limpar).
- **iCinema (vídeo):** botão de girar a tela (chave vertical/horizontal travada, só enquanto o vídeo ou
  a foto está aberto, sempre no mesmo ponto físico da tela); sincronia da legenda em tempo real
  (±0,1 s/±0,5 s, renderizador de texto com a posição deslocada); legenda em português, senão inglês,
  liga sozinha; "Buscar legenda" no toque longo do vídeo e no menu de legenda do player, pelo
  OpenSubtitles.com com a chave do próprio usuário (tutorial nas Configurações); a escolhida é salva
  como `Nome.pt-BR.srt` ao lado do vídeo. A busca envia o nome do vídeo e, se ele estiver no aparelho,
  o hash do OpenSubtitles (tamanho + 64 KB do começo e do fim), só quando o usuário pede.
  "Usar este quadro como miniatura" guarda a escolha em `filesDir/thumbs_custom` (fora do cache que
  "Limpar miniaturas" apaga); pastas protegidas não têm a opção.
- **Configurações por módulo:** Gerenciador de arquivos, iCinema, iVibes, iPhoto, iDocuments e iWeb,
  além de Aparência, Miniaturas, Drive, Segurança e Dados.
- **Erros:** falhas inesperadas abrem uma tela de erro com o relatório em vez de fechar o app.

## Editor de fotos e nomes dos módulos (v0.31.0)

- **Editor do Index Photo:** botão de lápis no visualizador. Recortar (livre, original, 1:1, 4:3, 3:4,
  16:9, 9:16), girar 90°, endireitar (±45°, corta as bordas vazias), espelhar, ajustes (brilho,
  contraste, saturação, vermelho, verde, azul, com prévia), inverter cores, desenhar, texto, formas
  (retângulo, quadrado, círculo, oval, linha, seta, estrela; contorno ou preenchidas) e borrar/pixelar
  uma área. Textos e formas continuam ajustáveis depois de colocados: tocar seleciona, arrastar move,
  as alças redimensionam (no texto, o tamanho da letra; na linha/seta, as pontas), cor e tamanho mudam o
  item, e há Excluir/Editar texto. Eles entram na foto ao salvar ou antes de girar, recortar ou mudar
  cores. Desfazer/refazer por histórico de passos (desfazer refaz a partir do original).
- **Salvar:** por cima (local: grava ao lado com nome temporário e troca; Drive: nova versão do mesmo
  arquivo, com a anterior no histórico do Drive) ou como outro arquivo na mesma pasta (Recentes: a pasta
  vem do próprio arquivo). JPEG/PNG/WebP mantêm o formato; HEIC, BMP e outros só como cópia em JPEG. Os
  dados EXIF (data, câmera, GPS) são copiados do original, com a orientação já aplicada. Fotos acima de
  16 MP (ou do limite de memória do aparelho) abrem reduzidas, e o "salvar por cima" avisa.
- **Nomes:** Index Music (músicas), Index Cinema (vídeo), Index Photo (fotos), Index Documents
  (documentos) e Index Web (acesso pelo computador) nas Configurações e nos atalhos.

## Editor de áudio e registro de diagnóstico (v0.32.0)

- **Registro de diagnóstico:** sempre ligado. O logcat do próprio processo (só do Index) vai para
  `Android/data/app.index.files/files/logs/app.log` com rodízio (5 × 512 KB), com uma linha de sessão
  (versão, Android, aparelho); cada erro tratado pelo aviso de erro, e o fatal, vai também para
  `erros.log` (até 512 KB). Fica no aparelho; em Configurações › Sobre, "Registro de diagnóstico"
  junta tudo num .zip e abre o compartilhar (avisa que pode conter nomes de arquivos).
- **Vídeo de atalho do Drive:** atalho tem tamanho 0 na listagem; o tamanho real é buscado antes de
  abrir, e o vídeo volta a tocar direto em vez de baixar para o cache.

### Editor de áudio

- **Onde:** botão de lápis no topo do player do Index Music (e "Editar áudio" no menu ⋮), para
  músicas das pastas do app (não para áudio aberto por outro app nem de pasta oculta). A música
  pausa ao abrir.
- **Linha do tempo:** forma de onda do arquivo inteiro. As alças âmbar cortam o começo e o fim;
  tocar escolhe um ponto; "Cortar antes/depois daqui" e "Remover trecho: início/fim" cortam na posição do seletor (dá para marcar tocando) (bordas vermelhas ajustáveis,
  tocar no corte seleciona e "Desfazer corte" remove). As emendas ganham uma rampa de 6 ms para
  não estalar.
- **Som:** volume de −12 a +12 dB; estilos (Original, Jazz, Heavy metal, Bossa nova, Rádio com
  agudos destacados, Graves reforçados, Voz/podcast, Acústico, Eletrônico) feitos com filtros de
  prateleira e de pico (fórmulas RBJ) e uma redução prévia para os reforços não estourarem; fade in e
  fade out de até 10 s; normalizar (mede o pico numa primeira leitura e leva a −1 dBFS, até +20 dB).
  Um limitador suave segura o que passar de 0,9.
- **Velocidade e tom:** velocidade de 0,5× a 2× sem mudar o tom e tom de −6 a +6 semitons sem mudar a
  velocidade, com o SonicAudioProcessor do Media3 (o mesmo do player; nenhuma biblioteca nova).
- **Filtro de ruído:** subtração espectral (STFT de 1024 pontos, janela raiz de Hann, salto de 512) com o
  ruído de cada faixa estimado pelo mínimo da energia nos últimos ~3 s; leve ou forte. Tira chiado e
  zumbido constantes; o forte pode abafar notas longas em música.
- **Remover silêncio:** a leitura da forma de onda guarda o pico de cada 10 ms; o limiar acompanha o
  chiado de fundo (entre −60 e −40 dBFS). Tira o silêncio das pontas e, se pedido, encurta pausas de
  mais de 1,5 s (fica 0,25 s de cada lado). Vira cortes comuns na linha do tempo (dá para desfazer).
- **Tags:** título, artista, álbum, artista do álbum, faixa, ano e gênero. Num MP3, os outros quadros
  da tag (capa, letra, comentários) ficam; só tags e cortes continuam sem regravar o som.
- **Ajuste fino:** arrastando na linha do tempo, afastar o dedo para cima ou para baixo deixa o
  movimento 2 a 64 vezes mais lento (como no player de vídeo); tempos com décimos de segundo.
- **Eco e reverb:** eco com atraso de 50 a 1000 ms e intensidade (atraso com realimentação); reverb de
  sala (4 filtros pente com amortecimento e 2 passa-tudo, como o Freeverb; o canal direito com atrasos
  um pouco diferentes) com quantidade e tamanho da sala. Entram na prévia, na medição do normalizar e
  no histórico.
- **Segurar o play:** toca em 2× enquanto o dedo estiver no botão; ao soltar, volta ao normal (ou para,
  se não estava tocando).
- **Zoom:** pinça com dois dedos (arrastar com dois dedos anda pela música) ou botões − e +, até 2 s
  na largura toda; com zoom, o desenho usa o pico de cada 10 ms, uma faixa no alto mostra a parte à
  vista e a janela acompanha a prévia. O ajuste fino fica proporcional ao zoom.
- **Desfazer/refazer:** cada passo (cortes, alças ao soltar, silêncio, volume, estilo, fades,
  normalizar, velocidade, tom, ruído, tags e "Recomeçar") entra num histórico de até 200 passos;
  Ctrl+Z / Ctrl+Y no teclado.
- **Salvar como:** pede o nome e a pasta (a mesma do original, ou "Trocar pasta…" com o seletor de
  pastas do Index, só as graváveis).
- **Prévia:** "Tocar" toca do ponto escolhido já com cortes e efeitos (AudioTrack); mudar um ajuste
  recomeça a prévia na hora.
- **Salvar:** sempre em MP3. Em MP3 só com cortes, o arquivo é cortado quadro a quadro, sem
  regravar o som (sem perda), com as tags ID3 e o quadro Xing/LAME refeito. Com efeitos (ou de
  outro formato) o som é decodificado (MediaCodec), processado e codificado de novo a 192, 256 ou
  320 kbps conforme o original, levando as tags (de um MP3, a tag inteira; de outros formatos,
  título, artista, álbum, faixa, ano, gênero e capa). Por cima (Drive: nova versão do mesmo arquivo;
  outro formato vira `.mp3` com o mesmo nome) ou como outro arquivo (`_editado.mp3`). A fila do
  player passa a tocar o arquivo novo e a biblioteca é varrida de novo.

## Drive offline em pasta pública (v0.33.0)

Ao manter uma pasta (ou a raiz) do Drive offline, o Index pergunta onde guardar a cópia:

- **Pasta privada:** só o Index enxerga (como antes: `filesDir/drive_offline/<id>/<nome>`).
- **Pasta pública:** outros apps também enxergam. Escolhe-se uma pasta do armazenamento interno
  (seletor do sistema quando existe; sem ele, como nas centrais multimídia, o seletor do Index, com
  "Nova pasta"). Recusadas: a raiz do armazenamento, a pasta `Android/`, o cartão SD (no Android 10 o
  modo legado não grava nele) e pastas que contenham ou estejam dentro do destino de outra marcação.
  Gravação pelo caminho: Android 10 com `requestLegacyExternalStorage` + `WRITE_EXTERNAL_STORAGE`,
  Android 11+ com `MANAGE_EXTERNAL_STORAGE` (sem a permissão, a opção aparece desativada, com o
  motivo e o atalho para conceder).

Na pasta pública:

- As subpastas do Drive são mantidas, com o nome real dos arquivos; repetidos na mesma pasta ganham
  " (2)", " (3)" (quem já tem nome o mantém) e um arquivo que não é do Index nunca é sobrescrito.
- Renomeado ou movido no Drive: a cópia é movida, sem baixar de novo.
- O download parcial fica oculto na pasta de destino (`.nome.<data>.part`) e só ganha o nome real no
  fim; a continuação por Range segue igual.
- A sincronização continua só do Drive para o aparelho. Cópia apagada ou alterada por fora (tamanho ou
  data do arquivo diferente da gravada) é baixada de novo.
- Apagar (saiu do Drive, desmarcada ou "Remover tudo"): só os arquivos que o Index baixou e registrou,
  e só se ainda forem os gravados por ele. Arquivos colocados por fora e a pasta escolhida nunca são
  apagados; subpastas só saem se ficarem realmente vazias.
- Cada arquivo baixado, movido ou apagado é avisado ao índice de mídia (`MediaScannerConnection`, em
  lote; os apagados também saem pelo caminho), para outros apps verem na hora.

"Onde guardar…" (menu da pasta e da marcação no gerenciador de atividades) troca uma marcação entre
privada e pública ou de pasta pública. As cópias já baixadas são movidas: no mesmo sistema de arquivos
por `renameTo`; entre a área privada e o armazenamento compartilhado (Android 10), copiadas para uma
parte oculta e o original apagado só no fim, na fila da sincronização, com o andamento no gerenciador
de downloads, retomável e respeitando a pausa.

**Nos dois sentidos (opcional, por pasta pública):** com "Sincronizar nos dois sentidos" ligado, cada
sincronização percorre a pasta pública antes de baixar:

- arquivo novo colocado por fora sobe para a pasta correspondente no Drive (subpastas novas são
  criadas lá); se já houver no Drive um arquivo com o mesmo nome e tamanho ainda sem cópia, ele é
  adotado em vez de enviado de novo;
- cópia do Index alterada por fora (tamanho ou data diferente da gravada) com o Drive sem mudança vira
  nova versão do mesmo arquivo no Drive (o Drive guarda a anterior);
- alterada dos dois lados: a do aparelho ganha " (conflito)" no nome e sobe como outro arquivo, e a do
  Drive volta a ser baixada no nome original;
- renomeado ou movido por fora (um arquivo desconhecido com o mesmo tamanho e data de uma cópia que
  sumiu, e só um): renomeia/move o arquivo no Drive, sem enviar de novo;
- apagado por fora: vai para a lixeira do Drive (30 dias para recuperar, nunca exclusão definitiva);
  subpasta apagada por fora (que tinha cópias do Index) também. Pasta pública indisponível
  (armazenamento não montado, sem permissão): nada é apagado;
- o Drive mudou desde a última sincronização: a versão dele ganha (apagado ou renomeado aqui, o arquivo
  do Drive volta a ser baixado), e nada se perde;
- ignora arquivos e pastas ocultos e arquivos mexidos há menos de 1 minuto (ainda sendo copiados);
  respeita o "só Wi-Fi" e a pausa da pasta; o envio aparece no gerenciador de atividades.

Banco v16: `drive_pins.upload` (desligado nas marcações de antes). Banco v15: `drive_pins.mode` e `drive_pins.dest` (as marcações de antes ficam privadas);
`drive_offline.local_path` (caminho de cada cópia; vazio = o lugar de antes, pelo id) e
`drive_offline.local_mtime` (data do arquivo gravado, para saber se foi mudado por fora). As pastas
públicas já usadas ficam guardadas nas preferências e nunca são apagadas pela limpeza. O
`external-path` do FileProvider (já existente) cobre o `shareUri` das cópias públicas.

O antigo "Gerenciador de downloads" passa a se chamar **Gerenciador de atividades** (mostra também
envios ao Drive, o offline e o cache em andamento, não só downloads).

### Apresentação e módulos (v0.33.0)

Na primeira abertura depois de **instalado** (`firstInstallTime == lastUpdateTime`; quem atualiza
não vê) o Index abre a `IntroActivity`:

1. **Permissões**: acesso aos arquivos (Android 11+: "Acesso a todos os arquivos"; até o 10:
   leitura/gravação), notificações (Android 13+) e internet (automática). Cada uma mostra
   "Conceder" ou "Concedida"; dá para seguir sem conceder.
2. **"O Index é mais que um gerenciador de arquivos"**: cada módulo (`IndexModules.ALL`) com o que
   faz, **Atalho na tela inicial** (`requestPinShortcut`, a tela inicial confirma) e **gaveta de
   apps** (liga/desliga o `activity-alias` do módulo, sem fechar o app).

**Configurações por app:** cada app mostra só as opções dele e, no fim, **Outros apps** (os demais,
com Abrir, Atalho na tela inicial, ícone na gaveta e Configurações deles). O gerenciador de arquivos
lista Aparência, Arquivos, Miniaturas, Drive, IndexWeb, Segurança e Dados; Index Music, Cinema,
Photo e Documents mostram a seção deles (engrenagem no topo da página inicial, em `SettingsActivity`,
na tarefa do app); os editores e o Gerenciador de atividades (menu ⋮ → Outros apps) só têm "Outros
apps". As configurações do gerenciador abrem sempre no próprio Index (`ACTION_SETTINGS`). Os ícones da gaveta passaram para
`activity-alias` (`app.index.files.launcher.*`): Cinema, Music, Editor de fotos e Editor de filmes
vêm ligados (como antes); Player de fotos, Documentos, Editor de músicas (janela nova,
`AudioEditWindow`) e Gerenciador de atividades vêm desligados. Player de fotos, Documentos e Editor
de músicas ganharam página inicial (escolher arquivo); o atalho do Gerenciador de atividades abre o
Index direto no gerenciador.

### Tela inicial com "Este aparelho" (v0.33.0)

A tela inicial do gerenciador e "Gerenciar pastas" mostravam a mesma lista. Agora a tela inicial abre com um
painel **Este aparelho**: nome do aparelho, armazenamento interno e cartões SD/USB (usado, total e livre; a barra fica
laranja acima de 90%), memória, bateria (carga, se está carregando, temperatura) e quantas pastas e itens estão
liberados. Abaixo vem "Minhas pastas". No tablet com painel lateral, o painel aparece à direita, no lugar onde antes
só havia a dica "Escolha uma pasta". Só números do sistema; nenhum nome de arquivo. Atualiza ao voltar para o app.
"Gerenciar pastas" e o painel lateral continuam só com a lista.

### Pastas bloqueadas mais práticas (v0.33.0)

"Pastas protegidas" virou **Pastas bloqueadas**, com menos passos:
- **Bloquear num toque**: toque e segure a pasta → cadeado na barra (ou Gerenciar pastas → ⋮ → Bloquear pasta). Sem
  explicação nem escolha de método: some do Index na hora e um aviso diz onde abrir. Só se o celular não tiver bloqueio
  de tela (nem o app) a primeira vez pede para criar a senha da lista.
- **Uma autenticação só**: a digital/rosto/bloqueio do celular (ou a senha do app, se o bloqueio do app estiver ligado)
  abre a lista e todas as pastas, até rebloquear (sair da lista ou o tempo fora do app). Pastas antigas com senha
  própria passam a seguir a mesma regra; "Trocar senha" saiu.
- **Atalho secreto na tela inicial**: três arrastos para cima seguidos (cada um subindo pelo menos ~1 cm, até 1,5 s entre eles; conta pela distância, não pela velocidade ao soltar) revelam o cartão "Pastas
  bloqueadas" logo abaixo de "Este aparelho", com vibração. Ele some de novo ao sair da tela ou do app. O item do menu ⋮
  saiu; Configurações → Segurança continua como caminho alternativo.
- Continuam ocultas como antes (listagem, busca, contagens, miniaturas, IndexWeb), com índice e miniaturas cifrados.

### Gerenciador de atividades dentro do gerenciador de arquivos (v0.33.0)

O Gerenciador de atividades deixou de ser tratado como um app à parte: saiu da apresentação e de "Outros apps", e o
menu dele perdeu "Outros apps". As configurações dele, antes um diálogo de lista, viraram a categoria **Gerenciador
de atividades** nas Configurações do gerenciador de arquivos, no padrão das outras: seção Downloads (ao mesmo tempo,
partes por arquivo, pasta padrão, ao concluir) e seção Atalho (ícone na gaveta de apps e adicionar à tela inicial).
O ⋮ → Configurações do gerenciador abre direto essa categoria. Atalhos e ícone já criados continuam funcionando.

### Excluir na pesquisa e no sorteio; arquivos duplicados (v0.33.0)

- **Excluir na pesquisa e no sorteio**: a seleção da pesquisa ganhou a lixeira, e o sorteio (inclusive com
  subpastas) deixou de ser só leitura para excluir. Cada item é apagado na pasta dele (`FileOps.deleteScattered`,
  agrupado por raiz e pasta; `ScatterDelete` confirma e checa a permissão de escrita). A lista tira só o que saiu de
  fato. `ListingCache.filesUnder` e `VaultIndex.filesUnder` passaram a preencher raiz, pasta e caminho de cada item.
- **Arquivos duplicados**: botão ao lado do sorteio na navegação. Pergunta "nesta pasta e subpastas" ou "em todas as
  pastas". `Duplicates` parte do índice: agrupa por tamanho, compara os primeiros 64 KB (aparelho) e confirma com o MD5
  do arquivo inteiro; no Drive o MD5 vem da API, sem baixar, então celular e Drive também se comparam. O mesmo arquivo
  visto por duas raízes conta uma vez (apagar a "cópia" apagaria o único). Pastas bloqueadas ficam de fora.
- Tela de duplicados: grupos (os que mais liberam espaço primeiro) com miniatura, pasta e data de cada cópia. A mais
  antiga vem como **FICA**, as outras marcadas como **SERÁ EXCLUÍDO**. Tocar abre o arquivo para conferir; a caixa (ou
  toque longo) marca/desmarca; nunca deixa marcar todas as cópias de um grupo. "Excluir N" apaga em lote; ⋮ tem
  "Marcar todas menos uma" e "Desmarcar tudo". A busca continua ao girar a tela.
- **Parecidos** (v0.33.0): a janela do botão pergunta onde (esta pasta ou todas) e o quê (idênticos ou parecidos).
  Nos parecidos basta um critério: **nome** (sem extensão, acentos, marcas de cópia como "(1)", "- Cópia", "copy",
  "_2" e pontuação: igual, ou até 15% de letras diferentes, mesmo tipo; nomes que diferem só nos números, como a
  sequência da câmera, não contam), **duração** de vídeo/áudio de 10 s ou mais com até 1 s de diferença
  (MediaMetadataRetriever no aparelho; no Drive, a duração que o próprio Drive informa, até 300 vídeos) ou **tamanho**
  com até 1% de diferença a partir de 1 MB, mesmo tipo e extensão (fotos: só junto com a data, até 1 dia, ou o nome).
  Tamanho e duração comparam contra o primeiro do grupo, sem encadear. O cabeçalho diz por que o grupo se formou e
  cada linha mostra tamanho e duração. Nada vem marcado: abra e confira antes de excluir.
- O botão passou a ficar sempre na barra (no Drive ele não aparecia).
- **Dentro das pastas bloqueadas** também: "nesta pasta" ou "em toda a pasta bloqueada" (as outras pastas ficam de
  fora). Lê pelo índice cifrado e pelo `VaultSource` dela, exclui pela mesma via, e a tela segura o desbloqueio enquanto
  existe (sai junto ao trancar). Logo depois de abrir a pasta bloqueada, o índice dela ainda pode estar sendo montado.

### Barra da pasta com três botões (v0.33.0)

Na exibição de pastas a barra ficou só com **Pesquisar**, **Ordenar** e **⋮** (em Recentes também o filtro, que só existe
lá). O ⋮ tem, nesta ordem: **Novo** (pasta, enviar arquivos, digitalizar), **Sortear** (abre o painel do sorteio com o
botão Sortear; "Sortear de novo" continua na faixa do sorteio), **Localizar duplicados**, **Carregar miniaturas**,
**Gerenciador de atividades** e **Configurações**. Saiu "Tamanho das miniaturas" (maiores/menores): a pinça, Ctrl + roda
e Ctrl +/− continuam mudando o tamanho e alternando entre grade e lista. Na pesquisa o ⋮ fica com Sortear e Carregar
miniaturas. "Mais opções" chegou a existir e saiu: selecionar segue pelo toque longo; manter uma pasta do Drive offline,
pela seleção da pasta (na pasta de cima); onde guardar e baixar de novo, pelo Gerenciador de atividades; músicas, pelo
Index Music. "Definir como pasta inicial" (subpasta) e "Tocar músicas da pasta" ficaram sem atalho no ⋮.

### Câmera secreta (v0.33.0)

Atalho "Câmera" (ícone de câmera comum, sem a marca do Index) que abre a **câmera própria do Index** (CameraX); cada foto
ou vídeo vai direto para a **pasta bloqueada interna "Câmera secreta"**, sem passar pela galeria. Começou com a câmera
do sistema (`ACTION_IMAGE_CAPTURE`), mas ela mostrava "Confirmar / Repetir" a cada foto e abria num modo só (foto ou
vídeo), sem como mudar isso de fora; por isso a câmera própria.

- Tela: visualização em tela inteira, Foto | Vídeo embaixo, disparador (branco em foto, vermelho em vídeo, quadrado
  durante a gravação com cronômetro em cima), trocar câmera (frente/trás), flash desligado/automático/ligado (em vídeo,
  lanterna), pinça para zoom, toque para focar e botões de volume para disparar. Sem confirmação: cada disparo já guarda.
- Fotos em sequência: o disparo é imediato (`CAPTURE_MODE_ZERO_SHUTTER_LAG`, que cai para o de menor espera onde o
  aparelho não suporta) e a próxima foto não espera a anterior ser gravada (até 3 em andamento). Segurar o disparador
  (ou o volume) faz rajada, cerca de 4 fotos por segundo. Sem clarão na tela: vibra e o disparador encolhe.
- Os arquivos são gravados com ".part" no fim e só perdem o sufixo quando estão completos, então `flush` (um de cada
  vez) nunca leva uma foto ou um vídeo pela metade.
- Grava num arquivo privado (`files/secretcam/`) e `SecretCamera.flush` leva para a pasta bloqueada em segundo plano; se
  não der para guardar, o arquivo espera e vai na próxima abertura. Sair da tela durante um vídeo encerra e guarda.
- Não mostra nada do que foi gravado e não pede o bloqueio do app (só grava); fica fora dos recentes e com FLAG_SECURE.
- Permissões novas: câmera e microfone (som dos vídeos), pedidas só ao abrir a câmera secreta. Sem o microfone o vídeo
  sai mudo; sem a câmera aparece "Permitir" (na segunda recusa, abre as configurações do app).
- Configurações → Segurança: ícone na gaveta (vem desligado) e adicionar à tela inicial. Não há escolha de destino.
- **Pasta interna, sempre:** tudo vai para "Câmera secreta", uma pasta no armazenamento privado do Index
  (`files/secret_camera/`, invisível para a galeria e outros apps, sem precisar de "Acesso a todos os arquivos"). Ela é
  criada já bloqueada (`VaultEntry.fixed`, `SecretCamera.ensureInternal`) e não pode ser desbloqueada: o item
  "Desbloquear" não aparece e `Vault.unprotect`/`Protection.unprotect` recusam. Atenção: o conteúdo some se o app for desinstalado ou os dados forem apagados
  (o backup do Android está desligado); para guardar fora, copie os arquivos pelo Index.

### Editor de fotos em paisagem (v0.33.0)

Como o editor de vídeo, o editor de fotos gira a tela para paisagem enquanto está aberto (volta ao
fechar): a foto à esquerda e, à direita, um painel com fechar/desfazer/refazer/salvar no topo e as
ferramentas em seções que abrem e fecham (Recortar e endireitar, Girar, Espelhar, Cores, Desenhar
e anotar, Ocultar), em grade de dois botões. Os controles da ferramenta ativa (proporções, sliders,
cores) aparecem dentro da seção dela; as seções recolhidas ficam lembradas enquanto o app está aberto.

**Itens ajustáveis como no editor de vídeo:** borrar/pixelar virou uma área (`EdObj.ObscureObj`)
que se move, estica e gira como as formas, com "Foto inteira" para cobrir tudo; tipo e intensidade
mudam a área selecionada. Formas (exceto linha e seta, que têm as pontas), textos e áreas ganharam
giro (`rot`, bolinha em cima, encaixa em 0°/90°/180°), cantos para esticar livremente, o quadradinho
âmbar fora do canto de baixo à direita para o tamanho sem distorcer (texto: os cantos já mantêm a
proporção) e o ✕ para excluir. "Trazer para frente" e "Enviar para trás" trocam a ordem das camadas;
a área borrada esconde o que está embaixo dela, inclusive textos e formas (`EditOp.drawObjects`
desenha em camada, na tela e ao gravar). "Borrar ou pixelar" fica na seção Desenhar e anotar, junto
das formas (a seção Ocultar saiu). Como no editor de vídeo, Retângulo e Círculo também fazem
quadrado e círculo perfeitos: ao desenhar ou esticar pelos cantos, perto de largura = altura o ímã
encaixa em 1:1 (aviso "1:1" em âmbar e um toque de vibração); as opções Quadrado e Oval saíram.

No editor de vídeo, os itens sobrepostos selecionados também têm "Trazer para frente" e "Enviar para
trás": o item passa por cima (ou por baixo) do vizinho visível naquele momento; a ordem da lista
`overlays` é a de desenho na prévia e na exportação.

### Drive offline em pastas bloqueadas (depois da v0.33.0)

Dentro de uma pasta bloqueada do Drive, "Manter offline" (seleção e pasta aberta) volta a aparecer,
sem perguntar o destino: a cópia fica sempre na pasta privada do Index (`filesDir/drive_offline/`),
nunca numa pasta pública, e não passa pelo índice de mídia (galeria). A marcação (`drive_pins`,
coluna `vault` da v17 do banco) guarda só o id da pasta protegida, sem nome nem caminho; a listagem
dessas pastas não vai para o cache comum (fica no índice cifrado, `VaultIndex`, feito ao navegar) e as
cópias se chamam só `arquivo.<ext>` no disco. O progresso não mostra nomes; no gerenciador de
downloads essas marcações só aparecem com a seção bloqueada aberta ("Pasta bloqueada (só no
Index)", com o nome da pasta protegida quando é ela mesma) e sem "Onde fica". Desprotegida ou
apagada a pasta, a próxima sincronização tira a marcação e as cópias. Uma pasta que já estava offline
fora do bloqueio e depois foi bloqueada deixa de ser sincronizada (as cópias saem); marque-a de novo
de dentro da seção bloqueada. Como nas pastas bloqueadas do aparelho, só o índice e as miniaturas são
cifrados; os arquivos ficam no armazenamento privado do app.

### Instalar APK (depois da v0.33.0)

Tocar num `.apk` (pasta, Drive, pasta bloqueada, pesquisa, downloads, duplicados) abre o instalador
do Index (`ui/ApkInstaller.kt`) em vez de mandar para outro app: copia o arquivo para
`cache/apk_install/` (o Drive baixa, com Cancelar), lê o pacote (`getPackageArchiveInfo`) e mostra
ícone, nome, pacote, versão, tamanho e se é instalação nova, atualização, mesma versão ou versão mais
antiga. Instalar/Atualizar cria uma sessão do `PackageInstaller` (`PACKAGE_SOURCE_LOCAL_FILE` no
Android 13+) e o Android mostra a confirmação final; o resultado volta pelo receiver
`ApkInstaller$Result` (instalado, cancelado, assinatura diferente, incompatível, sem espaço,
bloqueado, inválido). A cópia temporária é apagada ao instalar ou cancelar. Sem "Instalar apps
desconhecidos" liberado, o Index explica e abre a tela do Android; a janela do APK fica aberta para
tocar Instalar de novo na volta. "Abrir com…" continua oferecendo os outros apps. Pacotes divididos
(`.apks`, `.xapk`) ainda não.

### Ordenação por data e filtro por tipo (depois da v0.33.0)

- **Padrão do gerenciador:** data de modificação, mais recentes primeiro (`Prefs.sortBy`/`sortAsc`).
  Quem já usava o app passa uma vez para esse padrão (marca `sort_default_date`); depois vale o
  que escolher em Configurações. Escolher "Data de modificação" (no menu da pasta ou como padrão)
  já põe em ordem decrescente; "Nome" e "Tipo" voltam para A→Z; "Tamanho" mantém a direção.
- **Filtrar por tipo** (menu de ordenação da pasta): lista as extensões dos arquivos da pasta,
  com quantos de cada (os mais comuns primeiro), para marcar quais mostrar. Com o filtro ligado,
  as pastas somem da lista e uma barra mostra "Só JPG, PNG" com Mudar e Limpar. Vale só para a
  pasta em que foi escolhido: ao abrir outra, some. A cópia salva da pasta continua completa.
- **Configurações:** "Dados e sobre" virou "Sobre" e fica sempre por último, depois de "Outros apps".

### Créditos no "Sobre" (depois da v0.33.0)

O "Sobre" mostra "Index File Manager", "Desenvolvido por Jivago Delleon Göergen" e a versão
instalada, em todos os apps: no gerenciador (Configurações > Sobre), nas configurações do
Index Music, Cinema, Photo e Documents (por último, depois de "Outros apps", com o registro de
diagnóstico) e na página dos editores (`AboutCredits`). Tocar nos créditos abre o menu "Entrar em
contato", que cria um e-mail novo no app de e-mail padrão (`ACTION_SENDTO`, assunto com a versão).

### Projetar na TV: Chromecast e DLNA (depois da v0.33.0)

Botão "Projetar na TV" na barra de cima do player (`ui/video/cast/`). Uma lista só (`CastPicker`)
mostra, enquanto procura (~9 s, com "Procurar de novo"), os Chromecasts (Google Cast, pela
MediaRouter) e as TVs DLNA/UPnP (SSDP M-SEARCH por AVTransport, código próprio em `Dlna`); uma TV
com Chromecast integrado que também responde no DLNA aparece uma vez só. No Android 17+ pede antes
a permissão de rede local (`ACCESS_LOCAL_NETWORK`, já declarada para o IndexWeb).

- **Servidor da projeção** (`CastServer`): HTTP mínimo na rede local, ligado só enquanto projeta.
  Cada arquivo tem um endereço com código aleatório de 128 bits; aceita Range (a TV pula para
  qualquer ponto), responde aos cabeçalhos DLNA (`transferMode`, `contentFeatures` com OP=01) e
  CORS (legenda no Chromecast). Lê o arquivo direto, do Drive pelo descritor com acesso aleatório
  e de pasta bloqueada como no player. O `StreamService` fica em primeiro plano (texto "Projetando
  vídeo na TV") para o Android não cortar a rede com a tela apagada.
- **Controle remoto** (`res/layout/video_remote.xml`): o vídeo começa na TV no ponto em que estava
  e o aparelho vira um controle, com fundo preto puro (no AMOLED esses pixels ficam apagados),
  vetores em cinza discreto e brilho da janela no mínimo; a tela fica acesa enquanto projeta. Tem
  tocar/pausar, voltar/avançar (os segundos dos dois toques), vídeo anterior/próximo, linha do
  tempo, lista de reprodução (os vídeos da pasta, na ordem da tela), legenda, trilha de áudio,
  volume da TV (os botões de volume do aparelho também mandam nela) e parar. Voltar pergunta se
  para; parar devolve o vídeo para cá no mesmo ponto, parado. Fechar o player também para.
  O teclado (espaço, setas) continua mandando na TV.
- **Trilha de áudio:** só quando a TV informa as trilhas (Chromecast, conforme o formato); no DLNA
  não há como trocar.
- **Volume:** Chromecast pelo volume da sessão; DLNA pelo RenderingControl (de 2 em 2), quando a
  TV oferece.
- **Legenda:** as que estão ao lado do vídeo com o mesmo nome (SRT ou VTT; liga a primeira,
  português antes), escolhidas no controle. Chromecast recebe WebVTT (SRT convertido na hora) e
  troca na hora; no DLNA só as TVs Samsung (`CaptionInfo.sec` e `sec:CaptionInfoEx` com o SRT), e
  trocar recomeça o vídeo no mesmo ponto. Legendas embutidas no arquivo e ajuste de sincronia não vão.
- **Formatos:** quem decodifica é a TV (MP4/H.264 funciona em todas; MKV, HEVC e áudio AC-3/DTS
  dependem do modelo). Se ela recusar, aparece o aviso e o vídeo volta para cá.
- **Privacidade:** em pasta bloqueada o nome do vídeo não vai para a TV; a notificação não mostra
  nome nenhum.

### Bloquear o player de vídeo e trocar de vídeo deslizando (depois da v0.33.0)

Botão de cadeado entre o tempo atual e a duração, embaixo da linha do tempo. Bloqueado, o player só
toca: os controles somem e não voltam com toque, os gestos e as teclas não fazem nada (o volume
continua com o sistema) e Voltar não fecha. A exceção: dois toques rápidos em qualquer lugar pausam
ou continuam. Tocar mostra no canto superior direito um cadeado âmbar pequeno (40 dp no celular,
56 dp no tablet; `ui/video/LockRing.kt`) que fica girando na horizontal, como uma moeda, enquanto
espera; segurar o dedo em qualquer lugar da tela enche o anel em volta como um relógio e, ao dar a
volta completa, desbloqueia e mostra os controles. Soltar antes (ou um segundo dedo) zera. O tempo da
volta fica em Configurações > Vídeo ("Tempo segurando a tela para desbloquear o player": 2, 3, 5,
8, 10 ou 15 s; padrão 5). O anel e o giro usam um relógio próprio, não animação do Android, para não
terminar na hora com as animações desligadas.

Desbloqueado, deslizar para a esquerda vai para o próximo vídeo da pasta e para a direita volta ao
anterior, na ordem da tela, sem fechar o player (só os vídeos que tocam aqui; legendas com o mesmo
nome e o ajuste de sincronia começam de novo). Sem a pasta (aberto pela pesquisa ou por outro app)
não há para onde ir.

### Barra do player com 4 botões e projeção sem internet (depois da v0.33.0)

A barra de cima do player ficou com 4 botões: **Projetar**; **Editar** (menu: editor de vídeo, usar o quadro como
miniatura, voltar à miniatura automática); **Áudio e legenda** (menu com as duas; com só uma delas disponível abre
direto); **Configurações** do Index Cinema (pausa o vídeo e abre as configurações do app, sem passar pelo gerenciador).

Projeção num Wi-Fi sem internet: o Android passa a usar os dados móveis como rede padrão, e a busca de TVs, os
comandos e o endereço entregue à TV saíam pela rede errada. Agora tudo da projeção fica preso ao Wi-Fi (ou cabo)
(`cast/Lan.kt`: socket da busca com `Network.bindSocket`, HTTP com `Network.openConnection`, IP da rede local). DLNA
funciona inteiro sem internet; o Chromecast não: a TV baixa da internet o app receptor do Google antes de tocar.

### Menos dados no streaming e brilho/volume deslizando (depois da v0.33.0)

- **Buffer de 20 s**: o player busca no máximo 20 s à frente (`DefaultLoadControl` 15–20 s; antes o padrão de ~50 s),
  então fechar o vídeo no meio não desperdiça minutos já baixados.
- **Cache do streaming** (`VideoCache`): vídeos do Drive passam por um `SimpleCache` em `cache/video_stream` (até 2 GB,
  os mais antigos saem primeiro; o Android também apaga se faltar espaço). Voltar, pular para trás ou assistir de novo
  não baixa outra vez. A chave é id + tamanho + data do arquivo (o endereço do streaming muda a cada vez); arquivos do
  aparelho não passam pelo cache.
- **Cópia local primeiro**: além da cópia offline (que o player já usava), um vídeo do Drive já baixado para abrir
  (`cache/drive_open`, igual ao do Drive) toca dessa cópia, sem rede.
- **Brilho e volume**: deslizar para cima/baixo na metade esquerda muda o brilho (só no player; ao sair volta ao do
  sistema) e na direita o volume de mídia, com o valor no meio da tela. Meia tela de altura vai de 0 a 100%. Começar
  perto das bordas de cima e de baixo fica para os gestos do sistema; com o player bloqueado ou projetando, não vale.

### Vídeo em segundo plano (depois da v0.33.0)

O player de vídeo continua tocando com o app minimizado ou a tela desligada (`VideoBgService`, serviço em primeiro
plano de reprodução de mídia, iniciado quando o vídeo começa a tocar com a tela à vista, como o Android exige).
Fora da tela a faixa de imagem fica desligada (só som e legenda, para poupar bateria) e volta no próximo quadro-chave
ao reabrir. A notificação não mostra o nome do vídeo: só "Vídeo tocando/pausado", com Pausar/Continuar e Parar, e
tocar nela volta para o player. CPU e Wi-Fi ficam acordados (vídeos do Drive). Em Configurações → Vídeo, "Ao
minimizar ou desligar a tela": Continuar tocando (padrão) ou Pausar o vídeo (o comportamento antigo). Projetando
na TV, quem segura o app é o serviço da projeção.

### Criar e editar textos (.txt e .md) (depois da v0.33.0)

Editor de texto puro (`ui/doc/TextEditorFragment.kt`), aberto por cima do leitor de documentos pelo botão de lápis
(ou Ctrl+E) em textos e Markdown (.txt, .md e os outros textos que o leitor mostra, como .log, .json, .xml). Barra com
desfazer/refazer (digitação seguida vira um passo; até 500), pré-visualizar (só Markdown, mesmo visual do leitor) e
salvar (grava por cima e continua no editor; o leitor mostra o texto novo). Sair com alterações pergunta: Salvar,
Descartar ou Continuar editando. Teclado: Ctrl+S, Ctrl+Z, Ctrl+Y/Ctrl+Shift+Z, Ctrl+P (pré-visualizar), Esc.
Guarda a codificação do arquivo (UTF-8, UTF-8 com BOM, UTF-16, Windows-1252) e as quebras de linha (LF ou CRLF);
se o texto novo não couber no Windows-1252, salva em UTF-8 e avisa. Formatos de código usam letra de largura fixa
e sem corretor. Até 2 MB. Arquivo aberto de outro app ("Abrir com") só é salvo se esse app deu permissão de escrita.
Em .md, uma barra de formatação fica acima do teclado: negrito, itálico, riscado, título (toques seguidos mudam o
nível: # → ## → ### → sem), lista, lista numerada, tarefa, citação, código (em linha ou bloco ``` com várias linhas
selecionadas) e linha divisória. Com seleção, põe ou tira os símbolos em volta; sem seleção, põe o par com o cursor
no meio (tocar de novo antes do fechamento passa por cima dele). Cada toque é um passo no desfazer. Ctrl+B e Ctrl+I.
No gerenciador, menu ⋮ → Novo → "Arquivo de texto (.txt)" ou "Nota Markdown (.md)": pergunta o nome, cria o
arquivo vazio na pasta (aparelho, Drive ou pasta bloqueada) e já abre no editor com o teclado.

### Tela cheia de edição no editor de vídeo (depois da v0.33.0)

Novo botão na barra de cima do editor de vídeo (ao lado da tela cheia), tecla E, ou o botão no canto da prévia em tela cheia. A prévia ocupa quase a tela toda e continua editável: mover, redimensionar e recortar objetos, e os botões ✕ ⏱ ⏭ deles. Embaixo ficam a linha do tempo com as faixas dos efeitos e os controles (sair, desfazer, refazer, tocar, quadro a quadro, zoom). Dois botões mostram ou escondem a linha do tempo (prévia ainda maior) e a coluna de ferramentas ao lado; a escolha é lembrada enquanto o editor está aberto. Esc, E ou Voltar saem. As próprias views do editor são levadas para a tela cheia e devolvidas ao sair (VideoEditorFragment.enterEditFull).

### Miniaturas ao arrastar a linha do tempo do player (depois da v0.33.0)

Ao arrastar a linha do tempo do Index Cinema, um balão acima da bolinha mostra a miniatura mais próxima já pronta e o tempo. As miniaturas são geradas por subdivisão em potências de 2 (ui/video/ScrubThumbs.kt):
- quando o vídeo fica pronto para tocar (não antes, para não atrasar o início), carrega 16 pontos igualmente espaçados se o vídeo está no aparelho (ou tem cópia local) e 8 se vem do Drive por streaming, na ordem 0, 1/2, 1/4, 3/4… (o vídeo fica coberto por igual desde a primeira);
- com o dedo na linha do tempo, refina só perto dele: em cada nível seguinte (o dobro de pontos) gera o ponto mais próximo do dedo e os dois vizinhos; os pontos anteriores continuam valendo;
- para de dividir onde não adianta: se os dois pontos prontos em volta vieram do mesmo quadro-chave (mesma imagem), e nunca abaixo de 1 s entre pontos;
- pausa enquanto o player está carregando (a internet fica para o vídeo), exceto com o dedo na linha do tempo;
- usa o quadro-chave mais perto de cada ponto (MediaMetadataRetriever, OPTION_CLOSEST_SYNC), 256 px no lado maior, guardado como JPEG.
O que foi gerado fica em cacheDir/scrub (um arquivo por vídeo, até 64 MB no total, os vistos há mais tempo saem primeiro) e volta ao reabrir o vídeo; "Limpar miniaturas" nas Configurações apaga também essas. Em pasta bloqueada, ficam só na memória.

### Index no seletor de arquivos do Android (depois da v0.33.0)

O Android não deixa trocar o seletor de pastas do sistema; o Index entra de duas formas:

- **Local no menu lateral ☰ do seletor** (`data/IndexDocs.kt`, DocumentsProvider): outros apps recebem um arquivo ou uma pasta inteira do Index, do aparelho ou do Drive. No aparelho dá para criar, editar, renomear e apagar; Drive é só leitura (e documentos Google não abrem). Desliga em Configurações → "Aparecer no seletor de arquivos do Android".
- **Tela própria para escolher arquivos** (`ui/PickFileActivity.kt`, ACTION_GET_CONTENT): filtra pelo tipo pedido, aceita escolha múltipla e entrega só leitura. Não vale para pastas.
- Pastas bloqueadas nunca aparecem, nem para quem recebeu a pasta de cima. O id do documento leva o caminho desde a raiz e cada passo é conferido, então quem recebeu uma pasta não alcança nada fora dela.
- Com o bloqueio do app ligado, os dois pedem a autenticação (no seletor do sistema ela vale 5 min). Apps que já receberam acesso continuam lendo o que receberam.
- Nenhuma permissão nova.

## Próximas etapas (planejadas)

- **Lixeira local**: excluir no aparelho manda para uma lixeira do Index (restaurar, esvaziar, apagar sozinho após um
  prazo), com chave em Configurações para desativar e voltar à exclusão definitiva. Detalhes em `contexto.txt`.
- **Câmera secreta, modo Pacote**: terceiro modo (Foto | Pacote | Vídeo) em que um clique gera várias versões da mesma
  foto com o mesmo nome e um sufixo (`20261208_020220_default`, `_hdr`, `_night`…), para processar depois. Itens
  ligados em Configurações (os que o aparelho não suporta aparecem desligados): normal, HDR e noturno do fabricante
  (CameraX Extensions, +`camera-extensions`), RAW (DNG), bracketing de exposição (−2/0/+2 EV), pilha de quadros
  (empilhar contra ruído), bracketing de foco e Ultra HDR. Mais lento (3–5 s com noturno) e pesado (>30 MB por clique
  com RAW e bracketing); o modo Foto continua rápido. Depois, talvez juntar os pacotes no Index Photo. Aguardando os
  testes da câmera atual. Detalhes em `contexto.txt`.
- **Colar numa janela**: copiar ou recortar abre por cima uma nova janela do Index, um pouco deslocada para baixo, onde
  se navega até a pasta de destino; tocar fora cancela e volta à pasta de origem. Ao escolher, a janela fecha e a pasta
  de origem mostra o progresso. Detalhes em `contexto.txt`.
- **Modo de exibição pelo menu**: opção "Exibição" no menu ⋮ da pasta (miniaturas extragrandes, grandes, médias,
  pequenas, lista e detalhes), para aparelhos sem multitoque, onde a pinça não funciona.
- **Vídeo em janela flutuante (Picture in Picture)**: ao minimizar, o vídeo continua numa janelinha por cima dos
  outros apps. Exige preparar a janela que mostra o player (o gerenciador também abre vídeos) para entrar e sair do
  modo, esconder os controles nele e tratar a proporção; ficou para depois do segundo plano.

## Dependências

| Dependência | Motivo |
|---|---|
| `androidx.appcompat:appcompat` 1.7.1 | Tema DayNight e `AppCompatDelegate.setDefaultNightMode` em API 26+. Traz `fragment`, `activity` e `core` transitivamente (Activity única com Fragments, seletor SAF via Activity Result). |
| `androidx.recyclerview:recyclerview` 1.4.0 | Grade/lista com reciclagem de views e `DiffUtil` (exigidos pela especificação). |
| `com.google.android.gms:play-services-auth` 22.0.0 | OAuth do Drive (`AuthorizationClient`). +142 KB no APK após R8. |
| `com.google.android.gms:play-services-mlkit-document-scanner` 16.0.0 | Digitalizar documentos (v0.18.0): tela, bordas, filtros e PDF vêm do Play services; cliente fino, +107 KB. |
| `androidx.media3:media3-exoplayer` e `media3-ui` 1.8.0 | Player de vídeo (v0.17.0): MKV/AVI/FLV, legendas embutidas e externas, troca de trilha, o que o `MediaPlayer` do Android não cobre. Da `media3-ui` só `SubtitleView` e `AspectRatioFrameLayout` (controles próprios). +525 KB após R8. |
| `androidx.media3:media3-session` 1.8.0 | iVibes (v0.30.0): tocar em segundo plano com a notificação de mídia, tela de bloqueio, botões de fone/Bluetooth e central do carro. É a forma suportada de expor o player ao sistema; mesma versão do player de vídeo. |
| `de.sciss:jump3r` 1.0.5 | Editor de áudio: salvar em MP3. O Android decodifica MP3, mas não tem codificador; o jump3r é a LAME portada para Java puro (LGPL v2.1+, sem nativas). A classe pronta dele usa `javax.sound` (ausente no Android), então os módulos de codificação são ligados à mão em `Mp3Encoder`. +122 KB no APK após R8. |
| `androidx.camera:camera-camera2`, `-lifecycle`, `-video`, `-view` 1.7.0 | Câmera secreta própria (v0.33.0): a câmera do sistema, chamada por outro app, mostra "Confirmar / Repetir" a cada foto e não troca entre foto e vídeo. O CameraX é a biblioteca oficial que resolve as diferenças entre câmeras dos fabricantes (Camera2 direto seria muito código e frágil); o `-view` traz a visualização com zoom e foco por toque. |
| `androidx.media3:media3-transformer` e `media3-effect` 1.8.0 | Editor de vídeo: exportar com cortes, efeitos e itens sobrepostos (`VideoExport`, `Render`) e efeitos na GPU (`LensEffect`, `PreviewFx`). O Android só tem `MediaCodec`/`MediaMuxer` crus; o Transformer é o caminho oficial para recodificar com efeitos, e é da mesma versão do player. |
| `org.libtorrent4j:libtorrent4j` 2.1.0-39 (+ nativas arm64 e arm) | Gerenciador de downloads (v0.30.0): torrents e links magnet. Não há implementação de BitTorrent no Android; a libtorrent (C++) é a referência. É a maior parte do salto do APK (de ~1,7 MB para ~13,7 MB), por causa das bibliotecas nativas das duas arquiteturas. |
| `com.google.android.gms:play-services-cast-framework` 22.1.0 | Projetar vídeo (depois da v0.33.0) em Chromecast, Google TV e TVs com Chromecast integrado. O protocolo Cast exige a autenticação do aparelho feita pelo Google Play services: não há como falar com um Chromecast sem o SDK oficial. Usa o receptor padrão do Google (sem registro) e traz a `androidx.mediarouter` (descoberta). A notificação e a sessão de mídia do SDK ficam desligadas (mostrariam o nome do vídeo). Sem Play services (centrais multimídia), só o DLNA, que é código próprio. +~280 KB no APK após R8. |

Nenhuma outra (v0.19.0 a v0.29.1 não trouxeram nenhuma, a v0.30.0 só as duas acima, a v0.31.0 nenhuma,
pois o editor de fotos usa só o Canvas do Android, e o editor de áudio só o jump3r: o servidor do
IndexWeb e o mDNS são próprios, e o OpenSubtitles é chamado pela API REST com `HttpURLConnection`); o Media3
Transformer/Effect veio com o editor de vídeo e a v0.33.0 traz o CameraX. Kotlin vem embutido no AGP 9.

## Histórico do APK release

| Versão | Tamanho | Abertura a frio (SM-S911B, Android 17) |
|---|---|---|
| v0.1-fase0 | 541.896 bytes (529 KB) | 110–151 ms, mediana ~123 ms (8× `am start -S -W`) |
| v0.2-fase1 | 656.600 bytes (641 KB) | — |
| v0.3-fase2 | 666.568 bytes (651 KB) | — |
| v0.4-fase3 | 679.685 bytes (664 KB) | — |
| v0.5-fase5 | 821.766 bytes (803 KB) | 113–138 ms (5× após force-stop) |
| v0.5.1-fase5 (streaming) | 826.166 bytes (807 KB) | — |
| v0.5.3-fase5 (download antecipado no streaming) | 828.030 bytes (809 KB) | — |
| v0.5.4-fase5 (libera memória na pausa e em segundo plano) | 828.066 bytes (809 KB) | — |
| v0.6-fase6 (bloqueio do app) | 847.734 bytes (828 KB) | — |
| v0.7-fase7 (edição de arquivos) | 869.310 bytes (849 KB) | — |
| v0.7.1-fase7 (transferências em segundo plano) | 870.878 bytes (850 KB) | — |
| v0.8-fase8 (pastas protegidas) | 892.814 bytes (872 KB) | — |
| v0.9-fase9 (seleção aleatória) | 903.415 bytes (882 KB) | — |
| v0.10-fase10 (pré-carga de miniaturas) | 914.063 bytes (893 KB) | — |
| v0.10.1-fase10 (MB na RAM no contador) | 914.271 bytes (893 KB) | — |
| v0.10.2-fase10 (aceleração da rolagem mais suave) | 914.259 bytes (893 KB) | — |
| v0.11-fase11 (temas) | 928.240 bytes (906 KB) | — |
| v0.11.1-fase11 (seleção por arraste) | 930.132 bytes (908 KB) | — |
| v0.12-fase12 (tablet, teclado e mouse) | 934.264 bytes (912 KB) | — |
| v0.12.1-fase12 (pinça: da lista a uma por tela) | 934.956 bytes (913 KB) | — |
| v0.12.2-fase12 (seleção no sorteio/pesquisa, Abrir com) | 937.521 bytes (916 KB) | — |
| v0.12.3-fase12 (lista própria do Abrir com, players) | 940.557 bytes (918 KB) | — |
| v0.12.4-fase12 (visualizador de fotos, compartilhar, listas de apps) | 962.017 bytes (939 KB) | — |
| v0.13-fase13 (polimento, relatórios) | 962.857 bytes (940 KB) | 128–275 ms, mediana ~166 ms (6×, logo após instalar) |
| v0.13.1-fase13 (miniaturas liberadas ao sair do cache) | 963.089 bytes (941 KB) | — |
| v0.13.2-fase13 (ícone novo, configurações reorganizadas, seção Sobre) | 965.205 bytes (943 KB) | — |
| v0.13.3-fase13 (pastas bloqueadas: Download, raízes) | 969.853 bytes (947 KB) | — |
| v0.13.4-fase13 (puxar para atualizar, pastas em dia) | 972.373 bytes (950 KB) | — |
| v0.13.5-fase13 (pasta inicial, Recentes) | 978.325 bytes (955 KB) | — |
| v0.13.6-fase13 (chave no projeto, apagar recusa pasta com protegida) | 978.665 bytes (956 KB) | — |
| v0.13.7-fase13 (filtros na Recentes) | 981.493 bytes (958 KB) | — |
| v0.13.8-fase13 (divisória no filtro da Recentes) | 981.837 bytes (959 KB) | — |
| v0.14.0-fase13 (leitor de documentos) | 1.021.089 bytes (997 KB) | — |
| v0.14.1-fase13 (Word com formatação) | 1.031.941 bytes (1.008 KB) | — |
| v0.14.2-fase13 (abrir de outros apps, .doc formatado) | 1.042.265 bytes (1.018 KB) | — |
| v0.14.3-fase13 (sem nome do autor no Sobre) | 1.042.165 bytes (1.018 KB) | — |
| v0.15.0-fase13 (Recentes do Drive, Recentes adicionadas, posição da lista) | 1.045.357 bytes (1.021 KB) | — |
| v0.16.0-fase13 (Salvar no Index pelo compartilhar) | 1.046.909 bytes (1.022 KB) | — |
| v0.17.0-fase13 (player de vídeo com Media3) | 1.572.249 bytes (1.535 KB) | — |
| v0.18.0-fase13 (digitalizar documentos) | 1.679.353 bytes (1.640 KB) | — |
| v0.19.0-fase13 (atalhos no ícone e de pastas; sem snapshot próprio, entregue com a v0.20.0) | 1.686.881 bytes (1.647 KB) | — |
| v0.20.0-fase13 (IndexWeb, configurações em categorias) | 1.723.816 bytes (1.683 KB) | — |
| v0.21.0-fase13 (IndexWeb no celular e no tablet) | 1.725.084 bytes (1.684 KB) | — |
| v0.22.0-fase13 (IndexWeb com 6 layouts, desligar fecha conexões) | 1.742.872 bytes (1.702 KB) | — |
| v0.23.0-fase13 (botões flutuantes Recentes, Downloads e IndexWeb) | 1.749.404 bytes (1.708 KB) | — |
| v0.24.0-fase13 (IndexWeb: senha salva, instalar como app, Locais) | 1.752.336 bytes (1.711 KB) | — |
| v0.25.0-fase13 (IndexWeb: nova aba, aviso ao sair, falhas explicadas, desligar ao fim) | 1.753.576 bytes (1.712 KB) | — |
| v0.26.0-fase13 (IndexWeb: downloads pela página com janela de progresso por layout) | 1.757.108 bytes (1.716 KB) | — |
| v0.27.0-fase13 (Drive: miniaturas permanentes, registro de mudanças e navegação sem rede) | 1.759.988 bytes (1.719 KB) | — |
| v0.28.0-fase13 (PDF com senha, com a opção de lembrar a senha) | 1.763.156 bytes (1.722 KB) | — |
| v0.29.0-fase13 (atalhos de teclado como no Explorador, no app e no IndexWeb) | 1.769.508 bytes (1.728 KB) | — |
| v0.29.1-fase13 (Android 10 sem seletor de pastas: pastas pelo caminho e IndexWeb) | 1.770.584 bytes (1.729 KB) | — |
| v0.30.0-fase13 (iVibes, gerenciador de downloads com torrent, offline com pausa, legendas e configurações por módulo) | 14.086.596 bytes (13.756 KB) | — |
| v0.31.0-fase13 (editor de fotos no Index Photo e módulos renomeados para Index …) | 14.118.216 bytes (13.787 KB) | — |
| v0.32.0-fase13 (editor de áudio no Index Music e registro de diagnóstico) | 14.258.328 bytes (13.924 KB) | — |
| v0.33.0-fase13 (pastas bloqueadas mais práticas e câmera secreta) | 15.392.407 bytes (15.032 KB) | — |

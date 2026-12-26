# Remove as checagens de nulidade geradas pelo Kotlin (código menor e mais rápido).
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
    public static void checkExpressionValueIsNotNull(...);
    public static void checkParameterIsNotNull(...);
    public static void checkReturnedValueIsNotNull(...);
    public static void checkFieldIsNotNull(...);
}

# ML Kit (digitalizador): os registradores de componentes são criados por reflexão a partir do
# manifesto. Sem isto o R8 tira o construtor e o getComponents, e o scanner cai com
# NullPointerException ao abrir (SharedPrefManager ausente).
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
    public java.util.List getComponents();
}

# libtorrent4j (gerenciador de downloads): a ponte SWIG chama as classes Java pelo nome, de C++.
-keep class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**


# jump3r (codificador MP3 do editor de áudio): LameEncoder e o player de exemplo usam javax.sound,
# que não existe no Android e não é chamado pelo app.
-dontwarn javax.sound.**

# Media3 (editor de vídeo): o ExoPlayer cria o processador de efeitos da prévia por reflexão
# (setVideoEffects e o ExperimentalFrameExtractor). A regra do próprio Media3 não guarda o
# construtor vazio do Builder; sem ele a prévia com efeitos falha (NoSuchMethodException).
-keep class androidx.media3.effect.DefaultVideoFrameProcessor$Factory$Builder {
    <init>();
    *** build();
    *** setEnableReplayableCache(boolean);
}
-keep class androidx.media3.effect.SingleInputVideoGraph$Factory {
    <init>(androidx.media3.common.VideoFrameProcessor$Factory);
}

# Projetar na TV: o Google Cast instancia as opções pelo nome escrito no manifesto (meta-data).
-keep class app.index.files.ui.video.cast.CastOptionsProvider { <init>(); }

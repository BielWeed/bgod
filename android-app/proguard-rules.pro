# Regras cirurgicas do R8 (release com isMinifyEnabled = true e isShrinkResources = true).
# Preserva nomes de arquivo e numeros de linha para stack traces de producao.
-keepattributes SourceFile,LineNumberTable

# Room: mantem AppDatabase e a implementacao gerada AppDatabase_Impl carregados por reflexao.
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep class com.barberflow.app.data.AppDatabase_Impl {
    <init>();
}

# ViewModel: mantem construtor publico sem argumentos para seguranca de bibliotecas/ViewModels.
-keep class * extends androidx.lifecycle.ViewModel {
    public <init>();
}

# Enums persistidos por .name / valueOf / entries (banco Room, SharedPreferences, SavedState, Intent e hash de conversa).
-keep enum com.barberflow.app.conversation.Step {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.conversation.ConversationMode {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.messaging.RobotAlertKind {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.messaging.OperationalIdentitySource {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.ui.shell.MainTab {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.ui.shell.InstallItem {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.ui.shell.BarbeariaSection {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.agenda.AgendaViewMode {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.agenda.RemarcarSheetStep {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.instalacao.TelaAjustePasso2 {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.contatos.FiltroContatos {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.contatos.TipoEscolha {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.ui.FeedbackKind {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.FinishOnboardingOrigin {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}
-keep enum com.barberflow.app.clientesconversas.FiltroClientes {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
    public static kotlin.enums.EnumEntries getEntries();
}

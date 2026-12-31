package com.barberflow.app

// Sem Android: o computador compila este mesmo arquivo.

enum class BackupValidationError(val userMessage: String) {
    FILE_TOO_LARGE("Arquivo grande demais para restaurar (limite de 25 MB)."),
    TOO_MANY_RECORDS("Esta cópia passa do limite de 60 mil registros e não pode ser restaurada nesta versão."),
    NOT_BARBER_FLOW("Arquivo não é uma cópia do Barber Flow."),
    NEWER_APP_VERSION("Esta cópia foi feita numa versão mais nova do app."),
    OLDER_UNSUPPORTED_VERSION("Esta cópia é de uma versão antiga demais e não pode ser restaurada."),
    CORRUPTED_DATA("Arquivo de cópia inválido ou corrompido. Nada foi alterado."),
    READ_FAILED("Não foi possível ler o arquivo escolhido. Nada foi alterado."),
    OUT_OF_MEMORY("Faltou memória no celular para restaurar esta cópia. Feche outros apps e tente novamente. Nada foi alterado."),
}

class BackupValidationException(
    val error: BackupValidationError,
    detail: String = error.userMessage,
    cause: Throwable? = null,
) : IllegalArgumentException(detail, cause) {
    val userMessage: String get() = error.userMessage
}

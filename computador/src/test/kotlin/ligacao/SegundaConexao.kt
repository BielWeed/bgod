package ligacao

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File

/**
 * Uma conexão do TESTE com um banco que o programa pode estar gravando. Crua, ela não espera ninguém e falha na hora com
 * "database is locked"; com o tempo de espera ela aguarda a vez, como as conexões do programa.
 */
fun <T> segundaConexao(banco: File, usar: (SQLiteConnection) -> T): T =
    BundledSQLiteDriver().open(banco.path).use { conexao ->
        conexao.prepare("PRAGMA busy_timeout = 10000").use { it.step() }
        usar(conexao)
    }

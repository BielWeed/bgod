package com.barberflow.app.contatos

import android.content.ContentResolver
import android.database.Cursor
import android.provider.ContactsContract.CommonDataKinds.Phone
import com.barberflow.app.barbearia.phoneComparisonKey
import java.text.Collator
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Máximo de contatos que a lista mostra. Passou disso, [LeituraContatos.Lidos.truncado] avisa. */
internal const val TETO_CONTATOS = 5000

/** Um número de um contato, como o celular o guarda. */
internal data class NumeroContato(
    /** Como o dono vê o número nos contatos (com máscara). É este que a lista mostra. */
    val numero: String,
    /** O mesmo número no formato internacional, quando o celular sabe. */
    val numeroNormalizado: String?,
    /** `Phone.TYPE_*` (celular, trabalho, outro, personalizado...). */
    val tipo: Int,
    /** O nome que o dono deu ao tipo, só quando o tipo é personalizado. */
    val rotulo: String?,
)

/** Uma pessoa dos contatos do celular, já com os números sem repetição. */
internal data class ContatoCelular(
    val contactId: Long,
    /**
     * Identidade da pessoa nos contatos (`LOOKUP_KEY`; sem ela, "id:" + o número do contato). Serve de semente do
     * marcador de bloqueio e de chave da escolha na tela.
     */
    val chave: String,
    /** O nome como o WhatsApp o mostra (sem marcas invisíveis). Sem nome nos contatos, vale o primeiro número. */
    val nome: String,
    /** Pelo menos um. Dois números do mesmo telefone (máscara, +55, 9º dígito) contam como um só. */
    val numeros: List<NumeroContato>,
)

internal sealed interface LeituraContatos {
    /** [truncado]: havia mais de [TETO_CONTATOS] contatos; ficam os primeiros pelo nome. */
    data class Lidos(val contatos: List<ContatoCelular>, val truncado: Boolean) : LeituraContatos

    /** O celular negou a leitura dos contatos (a permissão não foi dada ou foi tirada). */
    object SemPermissao : LeituraContatos

    /** Os contatos não puderam ser lidos por outro motivo (o celular não respondeu). */
    object Falhou : LeituraContatos
}

internal interface ContatosFonte {
    suspend fun ler(): LeituraContatos
}

private val LOCALE_PT_BR: Locale = Locale.forLanguageTag("pt-BR")

private val PROJECAO = arrayOf(
    Phone.CONTACT_ID,
    Phone.LOOKUP_KEY,
    Phone.DISPLAY_NAME_PRIMARY,
    Phone.NUMBER,
    Phone.NORMALIZED_NUMBER,
    Phone.TYPE,
    Phone.LABEL,
)

private class PessoaEmLeitura(val contactId: Long, val chave: String, var nome: String) {
    val numeros = ArrayList<NumeroContato>()
    val chavesDeNumero = HashSet<String>()
}

/**
 * Lê os contatos do celular. SÓ LEITURA: uma consulta em `Phone.CONTENT_URI`, fora da thread principal. Nada é gravado
 * nos contatos, nada vai para fora do aparelho e nada é anotado em registro nenhum (nome e telefone são do cliente).
 */
internal class AndroidContatosFonte(
    private val resolver: ContentResolver,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ContatosFonte {
    override suspend fun ler(): LeituraContatos = withContext(io) {
        try {
            lerContatos()
        } catch (_: SecurityException) {
            LeituraContatos.SemPermissao
        } catch (cancelado: CancellationException) {
            throw cancelado
        } catch (_: RuntimeException) {
            LeituraContatos.Falhou
        }
    }

    private fun lerContatos(): LeituraContatos {
        val pessoas = LinkedHashMap<Long, PessoaEmLeitura>()
        val cursor = resolver.query(Phone.CONTENT_URI, PROJECAO, null, null, null) ?: return LeituraContatos.Falhou
        cursor.use { acumular(it, pessoas) }
        val todos = pessoas.values.mapNotNull { pessoa ->
            if (pessoa.numeros.isEmpty()) return@mapNotNull null
            val nome = contactDisplayName(pessoa.nome).ifEmpty { pessoa.numeros.first().numero }
            ContatoCelular(pessoa.contactId, pessoa.chave, nome, pessoa.numeros.toList())
        }
        val ordenados = todos.sortedWith(porNome())
        return LeituraContatos.Lidos(ordenados.take(TETO_CONTATOS), truncado = ordenados.size > TETO_CONTATOS)
    }

    private fun acumular(cursor: Cursor, pessoas: MutableMap<Long, PessoaEmLeitura>) {
        val iId = cursor.getColumnIndexOrThrow(Phone.CONTACT_ID)
        val iChave = cursor.getColumnIndexOrThrow(Phone.LOOKUP_KEY)
        val iNome = cursor.getColumnIndexOrThrow(Phone.DISPLAY_NAME_PRIMARY)
        val iNumero = cursor.getColumnIndexOrThrow(Phone.NUMBER)
        val iNormalizado = cursor.getColumnIndexOrThrow(Phone.NORMALIZED_NUMBER)
        val iTipo = cursor.getColumnIndexOrThrow(Phone.TYPE)
        val iRotulo = cursor.getColumnIndexOrThrow(Phone.LABEL)
        while (cursor.moveToNext()) {
            if (cursor.isNull(iId)) continue
            val id = cursor.getLong(iId)
            val pessoa = pessoas.getOrPut(id) {
                val chave = cursor.getString(iChave)?.trim().orEmpty().ifEmpty { "id:$id" }
                PessoaEmLeitura(id, chave, cursor.getString(iNome).orEmpty())
            }
            if (pessoa.nome.isBlank()) pessoa.nome = cursor.getString(iNome).orEmpty()
            val numero = cursor.getString(iNumero)?.trim().orEmpty().ifEmpty { cursor.getString(iNormalizado)?.trim().orEmpty() }
            // Número que o app não consegue comparar (sem dígitos, +55 quebrado) não serve para reconhecer nem guardar.
            val comparacao = phoneComparisonKey(numero)
            if (comparacao.isEmpty() || !pessoa.chavesDeNumero.add(comparacao)) continue
            pessoa.numeros += NumeroContato(
                numero = numero,
                numeroNormalizado = cursor.getString(iNormalizado)?.trim()?.takeIf { it.isNotEmpty() },
                tipo = if (cursor.isNull(iTipo)) Phone.TYPE_OTHER else cursor.getInt(iTipo),
                rotulo = cursor.getString(iRotulo)?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
    }

    /** Nome pelo collator pt-BR (Á conta como A, maiúscula não separa); empate: nome exato e depois a chave, sempre a mesma ordem. */
    private fun porNome(): Comparator<ContatoCelular> {
        val collator = Collator.getInstance(LOCALE_PT_BR).apply {
            strength = Collator.SECONDARY
            decomposition = Collator.CANONICAL_DECOMPOSITION
        }
        return Comparator { a, b ->
            collator.compare(a.nome, b.nome).takeIf { it != 0 }
                ?: a.nome.compareTo(b.nome).takeIf { it != 0 }
                ?: a.chave.compareTo(b.chave)
        }
    }
}

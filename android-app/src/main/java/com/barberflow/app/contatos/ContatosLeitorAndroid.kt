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
        if (ordenados.size <= TETO_CONTATOS) {
            return LeituraContatos.Lidos(ordenados, truncado = false)
        }
        // Nunca separa contatos com o mesmo contactNameKey mesmo quando o Collator(pt-BR, SECONDARY)
        // intercala um nome distinto ou falha em dobrar caixa fora da tabela:
        // mantém os primeiros TETO_CONTATOS mais contatos posteriores com o mesmo contactNameKey.
        val chavesNoCorte = HashSet<String>(TETO_CONTATOS * 2)
        for (i in 0 until TETO_CONTATOS) {
            chavesNoCorte += contactNameKey(ordenados[i].nome)
        }
        val mantidos = ArrayList<ContatoCelular>(TETO_CONTATOS)
        for (i in 0 until TETO_CONTATOS) {
            mantidos += ordenados[i]
        }
        for (i in TETO_CONTATOS until ordenados.size) {
            if (contactNameKey(ordenados[i].nome) in chavesNoCorte) {
                mantidos += ordenados[i]
            }
        }
        return LeituraContatos.Lidos(mantidos, truncado = mantidos.size < ordenados.size)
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
            val bruto = cursor.getString(iNumero)?.trim().orEmpty().ifEmpty { cursor.getString(iNormalizado)?.trim().orEmpty() }
            val normalizado = numeroNormalizadoConfiavel(cursor.getString(iNormalizado))
            // NUMBER que o app não entende (sem dígitos, +55 quebrado): vale o formato internacional, se o celular deu um bom.
            val numero = if (phoneComparisonKey(bruto).isEmpty()) normalizado ?: continue else bruto
            juntarNumero(
                pessoa.numeros,
                NumeroContato(
                    numero = numero,
                    numeroNormalizado = normalizado,
                    tipo = if (cursor.isNull(iTipo)) Phone.TYPE_OTHER else cursor.getInt(iTipo),
                    rotulo = cursor.getString(iRotulo)?.trim()?.takeIf { it.isNotEmpty() },
                ),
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

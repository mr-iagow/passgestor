package app.passgestor.ui.codes

import androidx.compose.runtime.Immutable
import app.passgestor.data.Resource
import app.passgestor.data.TotpCode
import app.passgestor.ui.passwords.normalizeForSearch

/**
 * Uma linha da aba Códigos (F4-11 item 1). [code] null: ainda sem código para o item (primeira
 * carga ou o núcleo não devolveu); com `code.error`, o erro fica só nesta linha (item 6).
 */
@Immutable
data class CodeRow(val resource: Resource, val code: TotpCode?)

/** Segunda linha: usuário, ou a primeira URL; null sem nenhum dos dois. */
fun codeSubtitle(resource: Resource): String? =
    resource.username.takeIf { it.isNotBlank() } ?: resource.uris.firstOrNull { it.isNotBlank() }

/** Itens da carga de C17 com TOTP (F4-11 item 1). */
fun totpResources(resources: List<Resource>): List<Resource> = resources.filter { it.hasTotp }

/**
 * Linhas da aba Códigos: só itens com `hasTotp`, em ordem alfabética sem diferenciar maiúsculas
 * nem acentos (itens sem nome legível no fim), filtradas por [query] no nome, usuário ou URLs
 * (F4-11 itens 1 e 5). [normalize] é a mesma regra da aba Senhas; os testes podem trocá-la.
 */
fun codeRows(
    resources: List<Resource>,
    codes: Map<String, TotpCode>,
    query: String,
    normalize: (String) -> String = ::normalizeForSearch,
): List<CodeRow> {
    val items = totpResources(resources)
    val needle = query.trim().let { if (it.isEmpty()) "" else normalize(it) }
    val filtered = if (needle.isEmpty()) items else items.filter { r ->
        (!r.unreadable && normalize(r.name).contains(needle)) ||
            normalize(r.username).contains(needle) ||
            r.uris.any { normalize(it).contains(needle) }
    }
    val keyed = filtered.map { r -> r to if (r.unreadable || r.name.isBlank()) "" else normalize(r.name) }
    return keyed
        .sortedWith(
            compareBy<Pair<Resource, String>> { it.second.isEmpty() }
                .thenBy { it.second }
                .thenBy { it.first.name }
                .thenBy { it.first.id },
        )
        .map { (r, _) -> CodeRow(r, codes[r.id]) }
}

/**
 * true se o intervalo [startMillis]..[endMillis] atravessou a troca de período de algum código:
 * o código pode ter sido calculado antes da troca e já estar velho (busca de novo uma vez).
 */
fun crossedPeriod(codes: Collection<TotpCode>, startMillis: Long, endMillis: Long): Boolean =
    codes.any { c ->
        c.error == null && c.period > 0 &&
            Math.floorDiv(startMillis / 1000, c.period.toLong()) != Math.floorDiv(endMillis / 1000, c.period.toLong())
    }

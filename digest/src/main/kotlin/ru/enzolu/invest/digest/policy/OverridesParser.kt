package ru.enzolu.invest.digest.policy

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.util.Locale
import ru.enzolu.invest.domain.instrument.RatingInfo
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.CreditRating
import ru.enzolu.invest.domain.policy.FactorTag

data class InstrumentOverride(
    val key: String,
    val issuerGroup: String?,
    val tags: Set<FactorTag>?,
    val rating: RatingInfo?,
    val bondFeatures: Set<BondFeature>?,
)

sealed interface OverridesLoad {
    data class Loaded(val overrides: Map<String, InstrumentOverride>) : OverridesLoad
    data class Invalid(val errors: List<String>) : OverridesLoad
}

fun interface OverridesSource { fun load(): OverridesLoad }

class FileOverridesSource(private val path: Path) : OverridesSource {
    override fun load(): OverridesLoad {
        if (!Files.exists(path)) return OverridesLoad.Loaded(emptyMap())
        return try {
            OverridesParser.parse(Files.readString(path))
        } catch (_: Exception) {
            OverridesLoad.Invalid(listOf("Не удалось прочитать файл переопределений: ${path.fileName}"))
        }
    }
}

object OverridesParser {
    fun parse(yaml: String): OverridesLoad {
        val root = try { StringYaml.load(yaml) } catch (_: Exception) {
            return OverridesLoad.Invalid(listOf("YAML: ошибка синтаксиса"))
        }
        val errors = mutableListOf<String>()
        if (root !is Map<*, *>) return OverridesLoad.Invalid(listOf("instruments: ожидается объект"))
        root.keys.filter { it != "instruments" }.forEach { errors += "$it: неизвестный параметр" }
        val rows = root["instruments"]
        if (rows == null) return OverridesLoad.Invalid(errors + "instruments: обязательное поле отсутствует")
        if (rows !is List<*>) return OverridesLoad.Invalid(errors + "instruments: ожидается список")
        val result = linkedMapOf<String, InstrumentOverride>()
        rows.forEachIndexed { index, item ->
            val path = "instruments[$index]"
            if (item !is Map<*, *>) {
                errors += "$path: ожидается объект"
                return@forEachIndexed
            }
            val allowed = setOf("key", "issuer_group", "tags", "rating", "bond_features")
            item.keys.filter { it !in allowed }.forEach { errors += "$path.$it: неизвестный параметр" }
            val keyRaw = item["key"] as? String
            if (keyRaw.isNullOrBlank()) {
                errors += "$path.key: обязательное строковое поле"
                return@forEachIndexed
            }
            val key = keyRaw.trim().uppercase(Locale.ROOT)
            val issuer = item["issuer_group"].optionalText("$path.issuer_group", errors)
            val tags = item["tags"].enumSet("$path.tags", FactorTag.entries.toTypedArray(), { it.key }, errors)
            val features = item["bond_features"].enumSet("$path.bond_features", BondFeature.entries.toTypedArray(), { it.key }, errors)
            val rating = item["rating"].toRating("$path.rating", errors)
            if (result.containsKey(key)) errors += "$path.key: повторяется ключ $key"
            else result[key] = InstrumentOverride(key, issuer, tags, rating, features)
        }
        return if (errors.isEmpty()) OverridesLoad.Loaded(result) else OverridesLoad.Invalid(errors)
    }

    private fun Any?.optionalText(path: String, errors: MutableList<String>): String? = when (this) {
        null -> null
        is String -> takeUnless { it == "null" }
        else -> null.also { errors += "$path: ожидается строка" }
    }

    private fun <T : Enum<T>> Any?.enumSet(
        path: String, values: Array<T>, key: (T) -> String, errors: MutableList<String>,
    ): Set<T>? {
        if (this == null) return null
        if (this !is List<*>) return null.also { errors += "$path: ожидается список" }
        return mapIndexedNotNull { index, raw ->
            val text = raw as? String
            values.firstOrNull { key(it) == text } ?: run {
                errors += "$path[$index]: неизвестное значение '$text'"
                null
            }
        }.toSet()
    }

    private fun Any?.toRating(path: String, errors: MutableList<String>): RatingInfo? {
        if (this == null) return null
        if (this !is Map<*, *>) return null.also { errors += "$path: ожидается объект" }
        val allowed = setOf("grade", "agency", "date")
        keys.filter { it !in allowed }.forEach { errors += "$path.$it: неизвестный параметр" }
        val gradeText = this["grade"] as? String
        val grade = gradeText?.let(CreditRating::parse)
        if (grade == null) errors += "$path.grade: неизвестный рейтинг '$gradeText'"
        val agency = this["agency"] as? String
        if (agency.isNullOrBlank()) errors += "$path.agency: обязательная строка"
        val dateText = this["date"] as? String
        val date = dateText?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (date == null) errors += "$path.date: ожидается дата yyyy-MM-dd"
        return if (grade == null || agency.isNullOrBlank() || date == null) null else RatingInfo(grade, agency, date)
    }
}

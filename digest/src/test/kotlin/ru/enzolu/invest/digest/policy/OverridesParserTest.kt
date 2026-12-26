package ru.enzolu.invest.digest.policy

import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.FactorTag

class OverridesParserTest {

    @Test
    fun `loads keyed overrides and normalizes ticker or ISIN key`() {
        val loaded = OverridesParser.parse(VALID) as OverridesLoad.Loaded
        val override = loaded.overrides.getValue("RU0009029540")
        override.key shouldBe "RU0009029540"
        override.issuerGroup shouldBe "484"
        override.tags shouldBe setOf(FactorTag.BANKS, FactorTag.RATE_SENSITIVE)
        val rating = requireNotNull(override.rating)
        rating.rating.grade shouldBe "A-"
        rating.agency shouldBe "АКРА"
        rating.date shouldBe LocalDate.parse("2026-11-09")
        override.bondFeatures shouldBe setOf(BondFeature.STRUCTURED)
    }

    @Test
    fun `rejects unknown keys invalid ratings dates and duplicate identifiers`() {
        val invalid = OverridesParser.parse(
            VALID.replace("issuer_group: '484'", "issuer_group: '484'\n    typo: yes")
                .replace("date: '2026-11-09'", "date: '2026-13-40'")
                .replace("bond_features: [structured]", "bond_features: [structured]\n  - key: RU0009029540\n    rating: { grade: AAA+, agency: АКРА, date: '2026-11-09' }"),
        )
        val errors = (invalid as OverridesLoad.Invalid).errors
        errors.any { it.contains("instruments[0].typo") } shouldBe true
        errors.any { it.contains("instruments[0].rating.date") } shouldBe true
        errors.any { it.contains("instruments[1].rating.grade") } shouldBe true
        errors.any { it.contains("instruments[1].key") && it.contains("RU0009029540") } shouldBe true
    }

    @Test
    fun `absent optional overrides file is empty and source rereads updates`(@TempDir directory: Path) {
        FileOverridesSource(directory.resolve("missing.yaml")).load() shouldBe OverridesLoad.Loaded(emptyMap())
        val path = directory.resolve("overrides.yaml")
        Files.writeString(path, VALID)
        val source = FileOverridesSource(path)
        (source.load() as OverridesLoad.Loaded).overrides.keys shouldBe setOf("RU0009029540")
        Files.writeString(path, "instruments: []")
        source.load() shouldBe OverridesLoad.Loaded(emptyMap())
    }

    companion object {
        private val VALID = """
            instruments:
              - key: ru0009029540
                issuer_group: '484'
                tags: [banks, rate_sensitive]
                rating: { grade: A-, agency: АКРА, date: '2026-11-09' }
                bond_features: [structured]
        """.trimIndent()
    }
}

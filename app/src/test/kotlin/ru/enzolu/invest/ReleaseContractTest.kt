package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.io.path.exists
import kotlin.io.path.Path
import kotlin.io.path.readText
import org.junit.jupiter.api.Test

class ReleaseContractTest {
    @Test
    fun `tracked release contract pins image and keeps runtime checks explicit`() {
        val compose = Path("../docker-compose.release.yml")
        val smoke = Path("../scripts/release-smoke.sh")
        val backup = Path("../scripts/verify-postgres-backup.sh")
        val checklist = Path("../docs/release-checklist.md")

        compose.exists() shouldBe true
        smoke.exists() shouldBe true
        backup.exists() shouldBe true
        checklist.exists() shouldBe true

        val composeText = compose.readText()
        composeText shouldContain "image: \${INVEST_IMAGE:?"
        composeText shouldContain "healthcheck:"
        composeText shouldContain "DIGEST_OMNIROUTE_ENABLED: \${DIGEST_OMNIROUTE_ENABLED:-false}"
        composeText shouldContain "LLM_MAX_CALLS_PER_DAY: \${LLM_MAX_CALLS_PER_DAY:-80}"
        composeText.contains("build:") shouldBe false
        composeText.contains("image: invest-bot:latest") shouldBe false

        smoke.readText() shouldContain "/actuator/health/readiness"
        smoke.readText() shouldContain "/web/index.html"
        backup.readText() shouldContain "pg_restore --list"
        checklist.readText() shouldContain "Release checklist"
    }
}

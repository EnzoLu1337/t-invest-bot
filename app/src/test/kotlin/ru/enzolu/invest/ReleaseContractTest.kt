package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.io.path.exists
import kotlin.io.path.Path
import kotlin.io.path.readText
import org.junit.jupiter.api.Test

class ReleaseContractTest {
    @Test
    fun `publishing depends on the Mini App and ratings test job`() {
        val workflow = Path("../.github/workflows/ci.yml").readText()
        val js = workflow.substringAfter("  javascript:", "").substringBefore("\n  verify:")
        js shouldContain "node --test app/src/test/js/*.test.cjs"
        js shouldContain "npm --prefix ratings-browser ci --ignore-scripts"
        js shouldContain "npm --prefix ratings-browser test"
        workflow.substringAfter("  container:").substringAfter("needs:").substringBefore("\n") shouldContain "javascript"
    }

    @Test
    fun `tracked release contract pins image and keeps runtime checks explicit`() {
        val compose = Path("../docker-compose.release.yml")
        val deployCompose = Path("../docker-compose.deploy.yml")
        val smoke = Path("../scripts/release-smoke.sh")
        val backup = Path("../scripts/verify-postgres-backup.sh")
        val checklist = Path("../docs/release-checklist.md")

        compose.exists() shouldBe true
        deployCompose.exists() shouldBe true
        smoke.exists() shouldBe true
        backup.exists() shouldBe true
        checklist.exists() shouldBe true

        val composeText = compose.readText()
        composeText shouldContain "image: \${INVEST_IMAGE:?"
        composeText shouldContain "healthcheck:"
        composeText.contains("DIGEST_OMNIROUTE_ENABLED:") shouldBe false
        composeText.contains("LLM_MAX_CALLS_PER_DAY:") shouldBe false
        composeText.contains("build:") shouldBe false
        composeText.contains("image: invest-bot:latest") shouldBe false

        val deployText = deployCompose.readText()
        deployText shouldContain "INVEST_SCHEDULE_COLLECTION_CRON: \${INVEST_SCHEDULE_COLLECTION_CRON:?"
        deployText shouldContain "JAVA_TOOL_OPTIONS: \${JAVA_TOOL_OPTIONS:?"
        deployText.contains("cx/gpt-6.2-sol") shouldBe false
        deployText.contains("mihomo") shouldBe false

        smoke.readText() shouldContain "/actuator/health/readiness"
        smoke.readText() shouldContain "/web/index.html"
        backup.readText() shouldContain "pg_restore --list"
        checklist.readText() shouldContain "Release checklist"
    }
}

package ru.enzolu.invest.analytics.math

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.Test

class BigMathTest {

    private fun BigDecimal.shouldBeNear(expected: String, tolerance: String = "1e-28") {
        withClue("${toPlainString()} vs $expected") {
            ((this - BigDecimal(expected)).abs() <= BigDecimal(tolerance)) shouldBe true
        }
    }

    @Test
    fun `exp matches reference values`() {
        BigMath.exp(BigDecimal.ONE).shouldBeNear("2.718281828459045235360287471352662")
        BigMath.exp(BigDecimal("-5")).shouldBeNear("0.006737946999085467096636048423148424")
        BigMath.exp(BigDecimal.ZERO) shouldBe BigDecimal.ONE.round(BigMath.MC)
        BigMath.exp(BigDecimal("24")).shouldBeNear("26489122129.84347229413916215281", "1e-18")
    }

    @Test
    fun `ln matches reference values`() {
        BigMath.ln(BigDecimal("2")).shouldBeNear("0.6931471805599453094172321214581766")
        BigMath.ln(BigDecimal("10")).shouldBeNear("2.302585092994045684017991454684364")
        BigMath.ln(BigDecimal("0.3")).shouldBeNear("-1.203972804325935992622746217761838")
        BigMath.ln(BigDecimal.ONE).shouldBeNear("0")
    }

    @Test
    fun `ln rejects non-positive arguments`() {
        shouldThrow<IllegalArgumentException> { BigMath.ln(BigDecimal.ZERO) }
        shouldThrow<IllegalArgumentException> { BigMath.ln(BigDecimal("-1")) }
    }

    @Test
    fun `pow and sqrt`() {
        BigMath.pow(BigDecimal("1.1"), BigDecimal("0.5")).shouldBeNear("1.048808848170151546991453513679938")
        BigMath.pow(BigDecimal("2"), BigDecimal("10")).shouldBeNear("1024", "1e-25")
        BigMath.sqrt(BigDecimal("1.1")).shouldBeNear("1.048808848170151546991453513679938")
    }
}

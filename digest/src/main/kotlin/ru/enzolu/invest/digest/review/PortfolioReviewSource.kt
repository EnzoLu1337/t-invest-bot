package ru.enzolu.invest.digest.review

import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewRequest

/** Small read-only boundary used by delivery adapters and easy to fake in route tests. */
interface PortfolioReviewSource {
    fun latest(): PortfolioReviewReport?
    fun read(runId: Long): PortfolioReviewReport?
    fun start(request: ReviewRequest): PortfolioReviewReport
    fun retry(runId: Long): PortfolioReviewReport
    fun canRetry(runId: Long): Boolean = false
}

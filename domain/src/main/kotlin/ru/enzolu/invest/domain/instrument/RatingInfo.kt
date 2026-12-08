package ru.enzolu.invest.domain.instrument

import java.time.LocalDate
import ru.enzolu.invest.domain.policy.CreditRating

data class RatingInfo(val rating: CreditRating, val agency: String, val date: LocalDate)

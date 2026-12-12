# Инвестиционная политика

`config/policy.yaml` содержит черновые значения из спецификации, а не согласованные рекомендации. При `status: draft` бот явно помечает раздел политики как черновик; проверка структуры и расчёты работают так же, как для утверждённой политики. Файл хранится в Git, монтируется в контейнер только для чтения и перечитывается при каждой загрузке. После правки перезапустите команду, файл перечитается автоматически.

| Путь | Значение |
|---|---|
| `status` | `draft` или `approved`; статус утверждения, не переключатель проверок. |
| `strategic.horizon_years` | Инвестиционный горизонт в годах, положительное целое. |
| `strategic.risk_profile` | `conservative`, `moderate` или `aggressive`. |
| `strategic.contributions.monthly_rub` | Планируемое ежемесячное пополнение в рублях, больше нуля. |
| `strategic.contributions.day_of_month` | День месяца от 1 до 31. |
| `strategic.allocation.shares` | Целевая доля акций и допустимое отклонение `target ± band`. |
| `strategic.allocation.bonds` | Целевая доля облигаций и допустимое отклонение. |
| `strategic.allocation.funds` | Целевая доля фондов и допустимое отклонение. |
| `strategic.allocation.cash` | Целевая доля денег и допустимое отклонение. Четыре цели должны суммироваться ровно в 1. |
| `strategic.max_drawdown_alert` | Порог просадки от пика TWR; предупреждение, не принудительная продажа. |
| `strategic.rebalancing.method` | `contributions_first`: сначала балансировать новыми пополнениями. |
| `strategic.rebalancing.trigger` | `band_breach`: сигнал при выходе доли за целевой диапазон. |
| `limits.position_share.soft`, `limits.position_share.hard` | Мягкий и жёсткий предел доли одной позиции в портфеле. |
| `limits.issuer_share.soft`, `limits.issuer_share.hard` | Пределы доли одного эмитента. |
| `limits.sector_share.soft`, `limits.sector_share.hard` | Пределы доли одного сектора. |
| `limits.factor_share.<tag>.soft`, `limits.factor_share.<tag>.hard` | Пределы экспозиции по фактору; ключи: `banks`, `rate_sensitive`, `exporters`, `oil_exporters`. |
| `limits.tranche_share_of_cash.soft`, `limits.tranche_share_of_cash.hard` | Предел суммы покупок одним траншем как доли денег до плана. |
| `limits.min_cash_share_after_plan` | Минимальная доля денег после плана. |
| `limits.liquidity.shares_min_avg_daily_value_rub` | Минимальный средний дневной оборот акций и фондов, рубли. |
| `limits.liquidity.bonds_min_avg_daily_value_rub` | Минимальный средний дневной оборот облигаций, рубли. |
| `limits.credit.corporate_min_rating` | Минимальный рейтинг корпоративной облигации на общей буквенной шкале. |
| `limits.credit.forbidden` | Запрещённые признаки облигаций: `floating`, `amortizing`, `perpetual`, `subordinated`, `structured`, `securitized`, `defaulted`. |
| `limits.credit.max_floater_share_of_bonds` | Максимальная доля флоатеров среди облигаций. |
| `limits.credit.max_corporate_issuer_share` | Максимальная доля одного корпоративного эмитента. |
| `limits.commission_rate` | Комиссия для расчётов плана как доля суммы сделки; `0.0004` означает 0,04 %. |
| `tactical.min_confidence.BUY`, `tactical.min_confidence.SELL` | Минимальная уверенность `low`, `medium` или `high` для действия. |
| `tactical.staged_buying.tranches` | Число частей плановой покупки, положительное целое. |
| `tactical.staged_buying.min_days_between_buys` | Минимальный интервал между покупками в днях. |
| `tactical.buy_on_dips.drawdown_from_20d_high` | Просадка от максимума за 20 дней для тактической подсказки. |
| `tactical.pre_catalyst_buy.allowed` | Разрешать ли покупку до катализатора. |
| `tactical.pre_catalyst_buy.min_confidence` | Минимальная уверенность для покупки до катализатора. |
| `tactical.averaging_down.allowed` | Разрешать ли усреднение убыточной позиции. |
| `tactical.averaging_down.min_loss_from_avg_price` | Минимальный убыток относительно средней цены. |
| `tactical.averaging_down.thesis_confirmed_within_days` | Сколько дней тезис должен оставаться подтверждённым. |
| `tactical.averaging_down.max_times_per_position` | Максимум усреднений одной позиции. |
| `tactical.thesis_review.on` | События пересмотра: `report`, `dividend_change`, `invalidation`, `review_due`. |
| `universe.qualified_investor` | Есть ли у владельца статус квалифицированного инвестора. |
| `universe.shares` | Источник списка акций для идей, например `MOEXBMI`. |
| `universe.bonds` | Разрешённые группы облигаций, например `ofz`, `corporate`. |
| `universe.funds` | Включать ли фонды в поиск идей. |
| `universe.currencies` | Допустимые трёхбуквенные коды валют. |
| `universe.max_new_candidates_per_week` | Лимит новых кандидатов в неделю. |
| `universe.max_new_ideas_per_digest` | Лимит новых идей в одном отчёте. |
| `universe.candidate_cooldown_days` | Пауза перед повторным рассмотрением кандидата. |
| `universe.exclude` | Тикеры, которые нельзя предлагать. |
| `rules` | Текстовые подсказки модели; сами по себе не заменяют программные лимиты. |

`soft` должен быть больше нуля и не превышать `hard`; доли находятся в диапазоне от 0 до 1. При ошибке проверки бот перечисляет проблемы с путями YAML и не использует некорректную политику.

## Переопределения профиля инструментов

`config/instrument-overrides.yaml` необязателен: если файла нет или список пуст, бот использует данные T-Invest и MOEX ISS без исправлений. Файл перечитывается при каждой загрузке профиля. Элемент `instruments` выбирает инструмент по `key` (тикер или ISIN, без учёта регистра) и может задавать поля:

| Поле | Значение |
|---|---|
| `key` | Обязательный тикер или ISIN; нормализуется в верхний регистр. |
| `issuer_group` | Идентификатор группы эмитента, заменяет автоматически полученный. |
| `tags` | Полный набор факторных тегов: `banks`, `rate_sensitive`, `exporters`, `oil_exporters`; заменяет вычисленные теги. |
| `rating.grade` | Рейтинг на общей шкале (`AAA` … `D`), допускаются префикс и суффиксы агентства из `CreditRating`. |
| `rating.agency` | Название рейтингового агентства. |
| `rating.date` | Дата рейтинга в формате `yyyy-MM-dd`. |
| `bond_features` | Полный набор признаков: `floating`, `amortizing`, `perpetual`, `subordinated`, `structured`, `securitized`, `defaulted`. |

Неизвестные поля, значения и повторяющиеся ключи считаются ошибкой. Переопределение рейтинга принадлежит владельцу и не означает проверку рейтинга внешним источником.

Для проверки рейтинга выпуска используйте [рейтинговый репозитарий Банка России](https://ratings.cbr.ru/).
Ищите по ISIN облигации. Сверьте агентство, шкалу, дату и последнее действие, включая возможный отзыв.
Рейтинг эмитента не заменяет рейтинг выпуска. Бот пока не загружает данные из репозитария автоматически.

Ликвидность относится к конкретной площадке. Например, у `TRUR@` на `SPBRU` и `TRUR` на `TQTF` один ISIN,
но бот не подставляет оборот Мосбиржи вместо недоступного оборота `SPBRU`. Отсутствие данных не означает
нулевой оборот. При неизвестной ликвидности проверка покупки не проходит.

## Проверка плана через Telegram

Команда `/check <buy|sell|купить|продать> <ТИКЕР> <лоты> [цена]` рассчитывает один условный шаг по текущему портфелю.
Она не отправляет заявку. Если цена не указана, бот использует последнюю цену T-Invest; для облигации ручная цена
указывается в процентах от номинала. Облигационная стоимость включает НКД. Если НКД или обязательные данные профиля
отсутствуют, проверка отклоняется или блокируется, а не подставляет оценку.

`/portfolio` показывает фактическую комиссию за 90 дней и сравнивает её с `limits.commission_rate`. Отличие более чем
на 10 % отмечается предупреждением; тариф из политики остаётся расчётным тарифом для pro-forma.

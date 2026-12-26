(function (root) {
  "use strict";

  function issueOptions(rows, date) {
    if (!Array.isArray(rows) || !rows.length) return [];
    const day = date || rows[0].date;
    return rows.filter(item => item.date === day && Number.isInteger(item.number) &&
      item.number >= 1 && item.number <= 6 &&
      item.kind === (item.number <= 3 ? "WATCH" : "RECOMMENDATION"));
  }

  function officialTarget(card) {
    if (card.currentStatus === "OBSERVATION" || card.action === "WATCH") return null;
    const number = card.officialOrdinal;
    if (!Number.isInteger(number) || number < 4 || number > 6 || !card.issuedDate || !card.code) return null;
    return { number, date: card.issuedDate, code: card.code };
  }

  function lifecycle(code) {
    const labels = {
      OBSERVATION: "Наблюдение", ACTIVE: "Действует", EXPIRED: "Срок истёк", EXECUTED: "Исполнена",
      CANCELLED: "Отменена", INVALIDATED: "Условие отмены выполнено", BLOCKED: "Заблокирована",
      TRIGGERED: "Условие входа выполнено", SANDBOX_PLANNED: "Песочница · запланирована",
      SANDBOX_PARTIAL: "Песочница · частичное исполнение", SANDBOX_FILLED: "Песочница · исполнена",
      SANDBOX_UNKNOWN: "Песочница · результат неизвестен", SANDBOX_REJECTED: "Песочница · отклонена",
    };
    return String(code).split(",").map(key => Object.hasOwn(labels, key) ? labels[key] : "Нет данных").join(", ");
  }

  function actionLabel(code) {
    const labels = { WATCH: "Наблюдать", BUY: "Купить", SELL: "Продать", HOLD: "Держать", REPLACE: "Заменить" };
    return Object.hasOwn(labels, code) ? labels[code] : "Наблюдение";
  }

  function create({ panels, evaluationView, activateTab, text, filterBar, filterOptions, formatAmount,
    formatPercent, metricGrid, sectionHeading, emptyState, load }) {
    let openIssue;

    function percentagePoints(value) {
      if (value == null || !Number.isFinite(Number(value))) return "—";
      return new Intl.NumberFormat("ru-RU", {minimumFractionDigits: 2, maximumFractionDigits: 2})
        .format(Number(value) * 100) + " п. п.";
    }

    function renderQuality(container, data) {
      var quality = document.createElement("article");
      quality.className = "card";
      text(quality, "h3", "Качество результата", "card-title");
      var qualityFields = [
        ["Изменение цены по направлению сделки", formatPercent(data.forecastReturn)],
        ["Изменение индекса по направлению сделки", formatPercent(data.benchmarkReturn)],
        ["Среднее превышение", percentagePoints(data.forecastExcess)],
        ["Направление верно", data.hitRate == null ? "—" : formatPercent(data.hitRate) + " (" + (data.hits || 0) + "/" + (data.hitSamples || 0) + ")"],
        ["Лучше индекса", data.benchmarkHitRate == null ? "—" : formatPercent(data.benchmarkHitRate) + " (" + (data.benchmarkHits || 0) + "/" + data.benchmarkSamples + ")"],
        ["Средняя просадка покупок", formatPercent(data.averageDrawdown)],
      ];
      var qualityGrid = document.createElement("div");
      qualityGrid.className = "currency-grid";
      qualityFields.forEach(function (field) {
        var fieldCard = document.createElement("div");
        fieldCard.className = "currency-row";
        text(fieldCard, "div", field[0], "currency-name");
        text(fieldCard, "div", field[1], "currency-line");
        qualityGrid.appendChild(fieldCard);
      });
      quality.appendChild(qualityGrid);
      text(quality, "p", "Для продажи падение цены учитывается со знаком плюс. Сравнение по цене не учитывает выплаты по бумаге и расходы.", "card-subtitle");
      if (data.sandboxPriceSamples && data.sandboxPriceAdvantageRub != null) {
        text(quality, "p", "Песочница · разница с бездействием по цене за исполненный объём · " +
          formatAmount(data.sandboxPriceAdvantageRub) + " ₽ · наблюдений " + data.sandboxPriceSamples +
          ". Без комиссий и выплат. Наблюдения могут пересекаться.", "card-copy");
      }
      [
        ["Срез BUY/SELL", data.byAction],
        ["Срез по классам", data.byAssetClass],
      ].forEach(function (group) {
        if (!Array.isArray(group[1]) || group[1].length === 0) return;
        text(quality, "h4", group[0], "card-title");
        group[1].forEach(function (slice) {
          text(quality, "p", (slice.key || "—") + " · есть цены " + (slice.ready || 0) + "/" + (slice.total || 0) +
            " · изменение цены " + formatPercent(slice.averageReturn) + " · превышение " + percentagePoints(slice.averageExcess) +
            " · направление верно " + formatPercent(slice.hitRate) +
            " · лучше индекса " + formatPercent(slice.benchmarkHitRate) + " (выборка " + (slice.benchmarkSamples || 0) + ")" +
            " · просадка покупок " + formatPercent(slice.averageDrawdown), "card-subtitle");
        });
      });
      container.appendChild(quality);
      var card = document.createElement("article");
      card.className = "card";
      text(card, "h3", "Покрытие оценки", "card-title");
      text(card, "p", "Недостаточно данных: " + (data.insufficientData || 0), "card-subtitle");
      if (data.unverifiedUnits) text(card, "p", "Не удалось сопоставить цены из-за возможного дробления · " +
        data.unverifiedUnits + ". Эти идеи не влияют на точность.", "card-subtitle");
      if (data.noEntry) text(card, "p", "Недостаточно данных об исполнении в песочнице · " + data.noEntry + ". Эти идеи не влияют на точность.", "card-subtitle");
      if (data.priceOnly) text(card, "p", "Без сравнения с индексом и вне средних · " + data.priceOnly +
        ". Для этих облигаций показано изменение цены с НКД без выплат.", "card-subtitle");
      var total = Number(data.total || 0);
      var ready = Number(data.ready || 0);
      var progress = document.createElement("div");
      progress.className = "progress";
      var bar = document.createElement("div");
      bar.className = "progress-bar";
      bar.style.width = (total > 0 ? Math.min(100, Math.round(ready / total * 100)) : 0) + "%";
      progress.appendChild(bar);
      card.appendChild(progress);
      if (data.shadowOrders && data.shadowOrders.orders > 0) {
        text(card, "p", "Sandbox shadow orders: " + data.shadowOrders.orders + " · filled: " + data.shadowOrders.filled + " · partial: " + data.shadowOrders.partial, "card-subtitle");
      }
      container.appendChild(card);
    }

    function renderEvaluation(data) {
      var container = panels.evaluation;
      container.replaceChildren();
      sectionHeading(container, "КОНТРОЛЬ РЕКОМЕНДАЦИЙ", "Качество рекомендаций", "Что уже можно оценить по историческим выпускам.", data.from + " — " + data.through);
      var allRecommendations = Array.isArray(data.recommendations) ? data.recommendations : [];
      filterBar(container, "Фильтры рекомендаций", [
        { id: "evaluation-instrument-filter", label: "Инструмент", value: evaluationView.instrument, options: filterOptions(allRecommendations.map(function (item) { return item.code || "Неизвестно"; })), change: function (value) { evaluationView.instrument = value; renderEvaluation(data); } },
        { id: "evaluation-action-filter", label: "Действие", value: evaluationView.action, options: filterOptions(allRecommendations.map(function (item) { return actionLabel(item.action); })), change: function (value) { evaluationView.action = value; renderEvaluation(data); } },
        { id: "evaluation-status-filter", label: "Статус", value: evaluationView.status, options: filterOptions(allRecommendations.map(function (item) { return lifecycle(item.currentStatus); })), change: function (value) { evaluationView.status = value; renderEvaluation(data); } },
      ]);
      var recommendations = allRecommendations.filter(function (recommendation) {
        return (evaluationView.instrument === "all" || (recommendation.code || "Неизвестно") === evaluationView.instrument) &&
          (evaluationView.action === "all" || (actionLabel(recommendation.action)) === evaluationView.action) &&
          (evaluationView.status === "all" || (lifecycle(recommendation.currentStatus)) === evaluationView.status);
      });
      var observations = allRecommendations.filter(function (row) { return row.currentStatus === "OBSERVATION"; }).length;
      if (observations) {
        text(container, "p", "Наблюдения из ревью · " + observations + ". Бот не выставляет по ним заявки и не учитывает их в доходности.", "card-subtitle");
      }
      metricGrid(container, [
        { label: "Карточек", value: recommendations.length, note: "после фильтров" },
        { label: "Есть цены", value: data.ready || 0, note: "на горизонте оценки" },
        { label: "Ожидают", value: data.pending || 0, note: "горизонт ещё не наступил" },
        { label: "Триггер", value: data.triggered || 0, note: "достигнут сценарий" },
      ], "evaluation-grid");
      if (data.total > 0 || !observations || data.missingInstruments || data.missingBars || (data.shadowOrders && data.shadowOrders.orders)) {
        renderQuality(container, data);
      }

      if (recommendations.length === 0) {
        emptyState(container, "◔", "Нет подходящих карточек", allRecommendations.length ? "Измените фильтры." : "Здесь появятся рекомендации и наблюдения из ревью.");
        return;
      }
      sectionHeading(container, "СВОДКИ И РЕВЬЮ", "Карточки за период", "Основания и риски на дату выпуска.", "Показано · " + recommendations.length);
      var list = document.createElement("div");
      list.className = "recommendation-list";
      recommendations.forEach(function (recommendation) {
        var observation = recommendation.currentStatus === "OBSERVATION";
        var item = document.createElement("article");
        item.className = "recommendation-card";
        var head = document.createElement("div");
        head.className = "recommendation-head";
        var title = document.createElement("div");
        text(title, "h3", (recommendation.code || "Инструмент") + (observation ? "" : " · " + actionLabel(recommendation.action)), "recommendation-title");
        text(title, "div", "Выпуск " + (recommendation.issuedDate || "—") + " · версия " + (recommendation.version || 1) +
          " · до " + (recommendation.validUntil || "—") + " · " + (recommendation.horizonDays || "—") + " дн.", "recommendation-meta");
        head.appendChild(title);
        text(head, "span", lifecycle(recommendation.currentStatus), observation || recommendation.currentStatus === "ACTIVE" ? "badge" : "badge is-warning");
        item.appendChild(head);

        var body = document.createElement("div");
        body.className = "recommendation-body";
        function field(label, value) {
          if (value == null || value === "") return;
          var row = document.createElement("div");
          row.className = "recommendation-field";
          text(row, "div", label, "recommendation-field-label");
          text(row, "div", value, "recommendation-field-value");
          body.appendChild(row);
        }
        field("Тезис", recommendation.thesis);
        field("Оценка", recommendation.valuation);
        field("Контраргумент", recommendation.counterArgument);
        field("Неопределённость", recommendation.uncertainty);
        if (!observation) {
          if (recommendation.unverifiedUnits) {
            field("Оценка результата", "Нужна сверка дроблений. Цены до и после события могут быть несопоставимы.");
          } else if (recommendation.noEntry) {
            field("Оценка результата", (recommendation.currentStatus === "EXECUTED" ? "На исходном счёте сделка исполнена. " : "") +
              "В песочнице не подтверждены цена и дата исполнения до горизонта оценки. Идея исключена из статистики точности.");
          } else if (recommendation.evaluationStatus === "INSUFFICIENT_DATA") {
            field("Оценка результата", recommendation.priceOnly ? "Недостаточно данных о цене, номинале, НКД или индексе" : "Нет сопоставимых цен на дату оценки");
          } else if (recommendation.evaluationStatus === "PENDING") {
            field("Оценка результата", "Ожидаем закрытия торгов на горизонте оценки");
          } else if (recommendation.priceOnly) {
            field("Изменение цены с НКД с учётом направления, без выплат", formatPercent(recommendation.forecastReturn));
          } else if (recommendation.forecastReturn != null) {
            field("Изменение цены / индекса по направлению сделки", (recommendation.forecastReturn == null ? "—" : formatPercent(recommendation.forecastReturn)) +
              " / " + (recommendation.benchmarkReturn == null ? "—" : formatPercent(recommendation.benchmarkReturn)) +
              " · превышение " + (recommendation.forecastExcess == null ? "—" : percentagePoints(recommendation.forecastExcess)));
            field("Направление верно", recommendation.hit == null ? "—" : (recommendation.hit ? "да" : "нет"));
            field("Лучше индекса", recommendation.benchmarkHit == null ? "—" : (recommendation.benchmarkHit ? "да" : "нет"));
            if (recommendation.maxDrawdown != null) field("Просадка", formatPercent(recommendation.maxDrawdown));
          }
          if (recommendation.sandboxPriceAdvantageRub != null) {
            field("Песочница · разница с бездействием по цене", formatAmount(recommendation.sandboxPriceAdvantageRub) + " ₽ без комиссий и выплат");
          }
          var target = officialTarget(recommendation);
          if (target) {
            var link = document.createElement("button");
            link.type = "button"; link.className = "action-button compact-button";
            link.textContent = "Сводка за " + target.date + " · разбор №" + target.number;
            link.addEventListener("click", function () {
              activateTab("digest", true);
              if (openIssue) openIssue(target);
            });
            body.appendChild(link);
          }
          field("Условия входа", (recommendation.entryConditions || []).join(" · "));
          field("Условия отмены", (recommendation.cancellationConditions || []).join(" · "));
          if (recommendation.positionLots != null) {
            field("Размер позиции", recommendation.positionLots + " лот." + (recommendation.lotSize ? " по " + recommendation.lotSize + " шт." : "") +
              (recommendation.requestedLots != null ? " · запрос " + recommendation.requestedLots : ""));
          }
          if (recommendation.amountRub != null || recommendation.maxBudgetRub != null) {
            field("Бюджет", "Сумма " + (recommendation.amountRub == null ? "—" : formatAmount(recommendation.amountRub) + " RUB") +
              " · максимум " + (recommendation.maxBudgetRub == null ? "—" : formatAmount(recommendation.maxBudgetRub) + " RUB"));
          }
          if (recommendation.policyBlocks && recommendation.policyBlocks.length > 0) {
            field("Ограничения политики", recommendation.policyBlocks.join(" · "));
          }
          if (recommendation.policyConstraints && recommendation.policyConstraints.length > 0) {
            field("Параметры политики", recommendation.policyConstraints.join(" · "));
          }
        }
        if (Array.isArray(recommendation.history) && recommendation.history.length > 1) {
          var history = document.createElement("details");
          history.className = "recommendation-field recommendation-history";
          var summary = document.createElement("summary");
          summary.className = "recommendation-field-label";
          summary.textContent = "История рекомендации · " + recommendation.history.length + " версий";
          history.appendChild(summary);
          var historyList = document.createElement("div");
          historyList.className = "recommendation-history-list";
          recommendation.history.forEach(function (version) {
            var versionRow = document.createElement("div");
            versionRow.className = "recommendation-history-row";
            text(versionRow, "strong", "v" + version.version + " · " + (actionLabel(version.action)));
            text(versionRow, "span", (version.issuedDate || "—") + " · " + (version.thesis || "—"), "recommendation-meta");
            historyList.appendChild(versionRow);
          });
          history.appendChild(historyList);
          body.appendChild(history);
        }
        function evidenceGroup(label, facts) {
          if (!Array.isArray(facts) || !facts.length) return;
          var factsRow = document.createElement("details");
          factsRow.className = "recommendation-field";
          text(factsRow, "summary", label + " · " + facts.length, "recommendation-field-label");
          var factsList = document.createElement("div");
          factsList.className = "recommendation-facts";
          facts.forEach(function (fact) {
            var factRow = document.createElement("div");
            factRow.className = "recommendation-fact";
            var title = [fact.instrumentCode, fact.label || fact.metric, fact.id].filter(Boolean).join(" · ");
            var origin = [fact.sourceLabel || fact.source, fact.date].filter(Boolean).join(" · ");
            var description = document.createElement("div");
            text(description, "span", title || "Факт");
            if (origin) text(description, "div", origin, "recommendation-meta");
            factRow.appendChild(description);
            text(factRow, "strong", fact.displayValue || (fact.value || "—") + (fact.unit ? " · " + fact.unit : ""));
            factsList.appendChild(factRow);
          });
          factsRow.appendChild(factsList);
          body.appendChild(factsRow);
        }
        if (recommendation.supportingFacts && recommendation.supportingFacts.length) {
          evidenceGroup(observation ? "По этой бумаге" : "Подтверждающие факты", recommendation.supportingFacts);
          if (observation) {
            evidenceGroup("Общие показатели", recommendation.contextFacts);
            evidenceGroup("Для сравнения", recommendation.comparisonFacts);
          }
        } else {
          field("Источники", "Нет подтверждённых фактов для этого выпуска");
        }
        if (!observation) renderExecutions(body, recommendation);
        item.appendChild(body);
        list.appendChild(item);
      });
      container.appendChild(list);
    }

    function renderExecutions(body, recommendation) {
      var executions = Array.isArray(recommendation.sandboxExecutions) ? recommendation.sandboxExecutions : [];
      var executionValue = document.createElement("div");
      executionValue.className = "recommendation-field";
      text(executionValue, "div", "Результат Sandbox", "recommendation-field-label");
      if (executions.length === 0) {
        text(executionValue, "div", "Исполнение не зафиксировано", "recommendation-field-value");
      } else {
        var executionList = document.createElement("div");
        executionList.className = "recommendation-execution";
        executions.forEach(function (execution) {
          var executionRow = document.createElement("div");
          executionRow.className = "recommendation-execution-row";
          text(executionRow, "span", execution.status || "—");
          text(executionRow, "strong", "Лоты " + (execution.executedLots || 0) + "/" + (execution.requestedLots || 0) +
            " · fill " + formatPercent(execution.fillRatio) +
            (execution.adverseSlippage == null ? "" : " · slippage " + formatPercent(execution.adverseSlippage)));
          executionList.appendChild(executionRow);
        });
        executionValue.appendChild(executionList);
      }
      body.appendChild(executionValue);
    }

    function renderWhyControl(container, defaultDate) {
      var controls = document.createElement("div"); controls.className = "filter-bar";
      text(controls, "div", "Разбор официальной сводки", "filter-title");
      var date = document.createElement("input");
      date.type = "date"; date.value = evaluationView.issueDate || defaultDate || ""; date.className = "filter-select";
      date.setAttribute("aria-label", "Дата официальной сводки"); controls.appendChild(date);
      var number = document.createElement("select");
      number.className = "filter-select"; number.setAttribute("aria-label", "Номер разбора"); controls.appendChild(number);
      var button = document.createElement("button");
      button.type = "button"; button.className = "action-button compact-button";
      button.textContent = "Показать разбор"; controls.appendChild(button);
      var note = document.createElement("span"); note.className = "muted";
      note.setAttribute("role", "status"); controls.appendChild(note);
      var result = document.createElement("article"); result.className = "card"; result.hidden = true;
      var generation = 0;
      var issueDay = "";

      function available(target) {
        var request = ++generation;
        evaluationView.issueDate = date.value;
        issueDay = "";
        result.hidden = true;
        number.replaceChildren(); number.disabled = true; button.disabled = true;
        note.textContent = "Загружаем разборы…";
        load("/api/web/why/available" + (date.value ? "?date=" + encodeURIComponent(date.value) : ""))
          .then(function (options) {
            if (request !== generation) return;
            options = issueOptions(options, date.value);
            if (!options.length) { note.textContent = "В этой сводке нет разборов"; return; }
            issueDay = options[0].date;
            note.textContent = date.value ? "" : "Последняя сводка · " + issueDay;
            options.forEach(function (item) {
              var option = document.createElement("option");
              option.value = String(item.number);
              option.textContent = "№" + item.number + " · " +
                (item.kind === "WATCH" ? "На что смотреть" : "Рекомендации") + " · " + item.code;
              number.appendChild(option);
            });
            number.disabled = false; button.disabled = false;
            if (target) {
              var match = options.find(function (item) { return item.number === target.number && item.code === target.code; });
              if (!match) { note.textContent = "Разбор этого выпуска недоступен"; return; }
              number.value = String(match.number);
              button.click();
            }
          }).catch(function () {
            if (request === generation) note.textContent = "Не удалось загрузить список разборов.";
          });
      }
      openIssue = function (target) {
        date.value = target.date;
        controls.scrollIntoView({ block: "nearest" });
        available(target);
      };
      date.addEventListener("change", function () { available(); });
      number.addEventListener("change", function () { generation++; result.hidden = true; button.disabled = !number.value; });
      button.addEventListener("click", function () {
        if (!number.value || !issueDay) return;
        var request = ++generation;
        button.disabled = true;
        var query = new URLSearchParams({ number: number.value, date: issueDay });
        load("/api/web/why?" + query.toString()).then(function (data) {
          if (request !== generation) return;
          result.replaceChildren(); result.hidden = false;
          if (data.date !== issueDay || data.number !== Number(number.value)) {
            text(result, "p", "Разбор не найден в сохранённой официальной сводке.", "muted");
            return;
          }
          text(result, "h3", (data.code || "Разбор") + " · " + actionLabel(data.action), "card-title");
          text(result, "p", (data.date || "—") + (data.validUntil ? " · действует до " + data.validUntil : ""), "card-subtitle");
          [["Тезис", data.thesis], ["Оценка", data.valuation], ["Причина", data.reason], ["Контраргумент", data.counterArgument], ["Неопределённость", data.uncertainty], ["Ограничения политики", (data.policyBlocks || []).join(" · ")]].forEach(function (field) {
            if (!field[1]) return;
            var row = document.createElement("div"); row.className = "recommendation-field"; text(row, "div", field[0], "recommendation-field-label"); text(row, "div", field[1], "recommendation-field-value"); result.appendChild(row);
          });
          (data.supportingFacts || []).forEach(function (fact) { text(result, "p", (fact.id || "Факт") + " · " + (fact.metric || "—") + " · " + (fact.value || "—") + " · " + (fact.date || "—"), "card-subtitle"); });
          if (data.state === "UNAVAILABLE") text(result, "p", "Разбор не найден в сохранённой официальной сводке.", "muted");
        }).catch(function () {
          if (request !== generation) return;
          result.replaceChildren(); result.hidden = false;
          text(result, "p", "Не удалось загрузить разбор.", "notice is-error");
        }).finally(function () { if (request === generation) button.disabled = false; });
      });
      container.appendChild(controls); container.appendChild(result);
      available();
    }

    return { renderEvaluation, renderWhyControl };
  }

  const api = { create, issueOptions, officialTarget, lifecycle, actionLabel };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.InvestEvaluation = api;
})(globalThis);

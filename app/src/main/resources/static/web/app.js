(function () {
  "use strict";

  var telegram = window.Telegram && window.Telegram.WebApp;
  var status = document.getElementById("status");
  var statusText = document.getElementById("status-text");
  var refresh = document.getElementById("refresh");
  var tabButtons = document.querySelectorAll("[data-tab]");
  var panels = {
    portfolio: document.getElementById("portfolio"),
    income: document.getElementById("income"),
    evaluation: document.getElementById("evaluation"),
    research: document.getElementById("research"),
    shadow: document.getElementById("shadow"),
    status: document.getElementById("status"),
  };
  var tabs = Object.keys(panels);

  if (telegram) {
    telegram.ready();
    telegram.expand();
  }

  function text(parent, tag, value, className) {
    var element = document.createElement(tag);
    element.textContent = value == null ? "—" : String(value);
    if (className) element.className = className;
    parent.appendChild(element);
    return element;
  }

  function append(parent, tag, value, className) {
    return text(parent, tag, value, className);
  }

  function money(value) {
    if (!value || value.amount == null) return "—";
    var amount = formatAmount(value.amount);
    return amount + (value.currency ? " " + value.currency : "");
  }

  function formatAmount(value) {
    var amount = Number(String(value).replace(",", "."));
    if (!Number.isFinite(amount)) return String(value);
    return new Intl.NumberFormat("ru-RU", {
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(amount);
  }

  function formatPercent(value) {
    if (value == null) return "—";
    var amount = Number(String(value).replace(",", "."));
    if (!Number.isFinite(amount)) return String(value);
    return new Intl.NumberFormat("ru-RU", {
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(amount * 100) + "%";
  }

  function dateLabel(value) {
    if (!value) return "Дата неизвестна";
    var time = Date.parse(value);
    return Number.isFinite(time) ? new Date(time).toLocaleString("ru-RU") : "Дата неизвестна";
  }

  function snapshotInfo(takenAt) {
    if (!takenAt) return { label: "Снимок без даты", stale: true };
    var time = Date.parse(takenAt);
    if (!Number.isFinite(time)) return { label: "Дата снимка неизвестна", stale: true };
    var stale = Date.now() - time > 24 * 60 * 60 * 1000;
    return { label: "Снимок: " + new Date(time).toLocaleString("ru-RU") + (stale ? " · Снимок устарел" : ""), stale: stale };
  }

  function setStatus(message, tone) {
    statusText.textContent = message;
    status.classList.remove("is-error", "is-success");
    if (tone) status.classList.add("is-" + tone);
  }

  function setBusy(busy) {
    refresh.disabled = busy;
    refresh.classList.toggle("is-loading", busy);
  }

  function activateTab(tab, updateHash) {
    if (tabs.indexOf(tab) === -1) tab = "portfolio";
    tabs.forEach(function (name) {
      var panel = panels[name];
      panel.classList.toggle("is-active", name === tab);
      tabButtons.forEach(function (button) {
        if (button.dataset.tab === name) button.setAttribute("aria-selected", name === tab ? "true" : "false");
      });
    });
    if (updateHash && window.location.hash !== "#" + tab) {
      window.history.replaceState(null, "", "#" + tab);
    }
  }

  tabButtons.forEach(function (button) {
    button.addEventListener("click", function (event) {
      event.preventDefault();
      activateTab(button.dataset.tab, true);
      window.scrollTo({ top: 0, behavior: "smooth" });
    });
  });
  window.addEventListener("hashchange", function () { activateTab(window.location.hash.slice(1), false); });
  activateTab(window.location.hash.slice(1), false);

  function sectionHeading(container, kicker, title, subtitle, period) {
    var heading = document.createElement("div");
    heading.className = "section-heading";
    var copy = document.createElement("div");
    text(copy, "div", kicker, "section-kicker");
    text(copy, "h2", title);
    if (subtitle) text(copy, "p", subtitle);
    heading.appendChild(copy);
    if (period) text(heading, "span", period, "period-pill");
    container.appendChild(heading);
  }

  function metricGrid(container, metrics, className) {
    var grid = document.createElement("div");
    grid.className = className || "metric-grid";
    metrics.forEach(function (metric) {
      var card = document.createElement("article");
      card.className = "metric-card";
      text(card, "div", metric.label, "metric-label");
      text(card, "div", metric.value, "metric-value");
      if (metric.note) text(card, "div", metric.note, "metric-note");
      grid.appendChild(card);
    });
    container.appendChild(grid);
  }

  function emptyState(container, icon, title, message) {
    var card = document.createElement("div");
    card.className = "empty-state";
    text(card, "div", icon, "empty-icon");
    text(card, "h3", title);
    text(card, "p", message);
    container.appendChild(card);
  }

  function errorState(container, title) {
    var notice = document.createElement("div");
    notice.className = "notice is-error";
    text(notice, "strong", title);
    text(notice, "p", "Повторите обновление позже.");
    container.appendChild(notice);
  }

  function loadingState() {
    tabs.forEach(function (name) {
      panels[name].replaceChildren();
      var skeleton = document.createElement("div");
      skeleton.className = "skeleton";
      panels[name].appendChild(skeleton);
    });
  }

  function renderPortfolio(data) {
    var container = panels.portfolio;
    container.replaceChildren();
    var accounts = Array.isArray(data.accounts) ? data.accounts : [];
    sectionHeading(container, "СОХРАНЁННЫЕ ДАННЫЕ", "Портфель", "Стоимость и состав по последнему доступному снимку.");
    if (accounts.length === 0) {
      emptyState(container, "▦", "Снимков пока нет", "Когда бот сохранит портфель, счета и позиции появятся здесь отдельными карточками.");
      return;
    }

    var positionsCount = accounts.reduce(function (sum, account) { return sum + (account.positions || []).length; }, 0);
    var staleCount = accounts.filter(function (account) { return snapshotInfo(account.takenAt).stale; }).length;
    metricGrid(container, [
      { label: "Счетов", value: accounts.length, note: "в сохранённом снимке" },
      { label: "Позиций", value: positionsCount, note: "по всем счетам" },
      { label: "Актуальность", value: staleCount ? "Есть устаревшие" : "Свежий снимок", note: staleCount ? staleCount + " счёт" : "данные до 24 часов" },
      { label: "Режим", value: "Только чтение", note: "операции не выполняются" },
    ]);

    var grid = document.createElement("div");
    grid.className = "account-grid";
    accounts.forEach(function (account) {
      var card = document.createElement("article");
      card.className = "account-card";
      var info = snapshotInfo(account.takenAt);
      var head = document.createElement("div");
      head.className = "account-header";
      text(head, "h3", account.name || "Счёт", "account-name");
      text(head, "span", info.stale ? "Устарел" : "Сохранён", info.stale ? "badge is-warning" : "badge");
      card.appendChild(head);

      var total = document.createElement("div");
      total.className = "account-total";
      text(total, "div", "Стоимость портфеля", "account-total-label");
      text(total, "div", money(account.total), "account-total-value");
      card.appendChild(total);

      var meta = document.createElement("div");
      meta.className = "account-meta";
      var cash = document.createElement("div");
      text(cash, "div", "Деньги", "meta-label");
      text(cash, "div", money(account.cash), "meta-value");
      meta.appendChild(cash);
      var count = document.createElement("div");
      text(count, "div", "Позиций", "meta-label");
      text(count, "div", (account.positions || []).length, "meta-value");
      meta.appendChild(count);
      card.appendChild(meta);
      text(card, "div", info.label, "snapshot");

      if (!account.total || !account.cash) {
        var incomplete = document.createElement("div");
        incomplete.className = "notice is-warning";
        text(incomplete, "strong", "Данные неполные");
        text(incomplete, "span", " Стоимость или денежные остатки не сохранены.");
        card.appendChild(incomplete);
      }

      var positions = account.positions || [];
      if (positions.length > 0) {
        var list = document.createElement("div");
        list.className = "positions";
        text(list, "div", "Позиции", "positions-title");
        positions.forEach(function (position) {
          var row = document.createElement("div");
          row.className = "position-row";
          var main = document.createElement("div");
          main.className = "position-main";
          text(main, "div", position.ticker || position.name || "Позиция", "position-ticker");
          text(main, "div", position.name || ("Количество: " + (position.quantity || "—")), "position-name");
          row.appendChild(main);
          text(row, "div", money(position.marketValue), "position-value");
          list.appendChild(row);
        });
        card.appendChild(list);
      }
      grid.appendChild(card);
    });
    container.appendChild(grid);
  }

  function renderIncome(data) {
    var container = panels.income;
    container.replaceChildren();
    var accounts = Array.isArray(data.accounts) ? data.accounts : [];
    sectionHeading(container, "ФИНАНСОВЫЙ РЕЗУЛЬТАТ", "Доходы", "Выплаты, сделки и переоценка по сохранённым данным.", data.from + " — " + data.through);
    metricGrid(container, [
      { label: "Счетов", value: accounts.length, note: "за выбранный период" },
      { label: "Период с", value: data.from || "—", note: "дата начала" },
      { label: "Период по", value: data.through || "—", note: "дата окончания" },
      { label: "Источник", value: "Снимки", note: "без нового запроса к брокеру" },
    ]);
    if (accounts.length === 0) {
      emptyState(container, "↗", "Доходных данных нет", "Сохранённые доходные строки появятся после завершения соответствующего периода.");
      return;
    }
    accounts.forEach(function (account) {
      var card = document.createElement("article");
      card.className = "card";
      var accountHeader = document.createElement("div");
      accountHeader.className = "card-header-row";
      text(accountHeader, "h3", account.name || "Счёт", "card-title");
      text(accountHeader, "span", account.complete ? "Полный период" : "Неполный период", account.complete ? "badge" : "badge is-warning");
      card.appendChild(accountHeader);
      if (!account.complete) {
        var warning = document.createElement("div");
        warning.className = "notice is-warning";
        text(warning, "strong", "Период неполный");
        text(warning, "span", " Часть доходных данных отсутствует.");
        card.appendChild(warning);
      }
      var currencies = account.currencies || [];
      if (currencies.length === 0) {
        text(card, "p", "Нет строк по валютам.", "muted");
      } else {
        var grid = document.createElement("div");
        grid.className = "currency-grid";
        currencies.forEach(function (currency) {
          var row = document.createElement("div");
          row.className = "currency-row income-currency";
          text(row, "div", currency.currency || "Валюта", "currency-name");
          var fields = [
            ["Дивиденды", currency.dividends], ["Купоны", currency.coupons],
            ["Сделки", currency.realized], ["Переоценка", currency.unrealized],
            ["Налоги", currency.taxes], ["Комиссии", currency.fees], ["Итого", currency.total],
          ];
          var fieldGrid = document.createElement("div");
          fieldGrid.className = "income-fields";
          fields.forEach(function (field) {
            var item = document.createElement("div");
            item.className = "income-field";
            text(item, "span", field[0], "income-field-label");
            text(item, "strong", field[1] == null ? "—" : formatAmount(field[1]), "income-field-value");
            fieldGrid.appendChild(item);
          });
          row.appendChild(fieldGrid);
          grid.appendChild(row);
        });
        card.appendChild(grid);
      }
      container.appendChild(card);
    });
  }

  function renderEvaluation(data) {
    var container = panels.evaluation;
    container.replaceChildren();
    sectionHeading(container, "КОНТРОЛЬ РЕКОМЕНДАЦИЙ", "Качество рекомендаций", "Что уже можно оценить по историческим выпускам.", data.from + " — " + data.through);
    metricGrid(container, [
      { label: "Выпусков", value: data.total || 0, note: "в выбранном периоде" },
      { label: "Оценено", value: data.ready || 0, note: "есть горизонт" },
      { label: "Ожидают", value: data.pending || 0, note: "горизонт ещё не наступил" },
      { label: "Триггер", value: data.triggered || 0, note: "достигнут сценарий" },
    ], "evaluation-grid");
    var quality = document.createElement("article");
    quality.className = "card";
    text(quality, "h3", "Качество результата", "card-title");
    var qualityFields = [
      ["Доходность рекомендации", formatPercent(data.forecastReturn)],
      ["Доходность бенчмарка", formatPercent(data.benchmarkReturn)],
      ["Среднее превышение", formatPercent(data.forecastExcess)],
      ["Hit rate", data.hitRate == null ? "—" : formatPercent(data.hitRate) + " (" + (data.hits || 0) + "/" + (data.hitSamples || 0) + ")"],
      ["Средняя просадка", formatPercent(data.averageDrawdown)],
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
    [
      ["Срез BUY/SELL", data.byAction],
      ["Срез по классам", data.byAssetClass],
    ].forEach(function (group) {
      if (!Array.isArray(group[1]) || group[1].length === 0) return;
      text(quality, "h4", group[0], "card-title");
      group[1].forEach(function (slice) {
        text(quality, "p", (slice.key || "—") + " · оценено " + (slice.ready || 0) + "/" + (slice.total || 0) +
          " · доходность " + formatPercent(slice.averageReturn) + " · excess " + formatPercent(slice.averageExcess) +
          " · hit " + formatPercent(slice.hitRate) + " · просадка " + formatPercent(slice.averageDrawdown), "card-subtitle");
      });
    });
    container.appendChild(quality);
    var card = document.createElement("article");
    card.className = "card";
    text(card, "h3", "Покрытие оценки", "card-title");
    text(card, "p", "Недостаточно данных: " + (data.insufficientData || 0), "card-subtitle");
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

    var recommendations = Array.isArray(data.recommendations) ? data.recommendations : [];
    if (recommendations.length === 0) {
      emptyState(container, "◔", "Детализация пока пуста", "Подробные карточки появятся после сохранения официальных рекомендаций.");
      return;
    }
    sectionHeading(container, "ОФИЦИАЛЬНЫЕ ВЫПУСКИ", "Рекомендации", "Тезис, доказательства, условия, ограничения и результат Sandbox.", recommendations.length + " рекомендаций");
    var list = document.createElement("div");
    list.className = "recommendation-list";
    recommendations.forEach(function (recommendation) {
      var item = document.createElement("article");
      item.className = "recommendation-card";
      var head = document.createElement("div");
      head.className = "recommendation-head";
      var title = document.createElement("div");
      text(title, "h3", (recommendation.code || "Инструмент") + " · " + (recommendation.action || "—"), "recommendation-title");
      text(title, "div", "Выпуск " + (recommendation.issuedDate || "—") + " · версия " + (recommendation.version || 1) +
        " · до " + (recommendation.validUntil || "—") + " · " + (recommendation.horizonDays || "—") + " дн.", "recommendation-meta");
      head.appendChild(title);
      text(head, "span", recommendation.currentStatus || "—", recommendation.currentStatus === "ACTIVE" ? "badge" : "badge is-warning");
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
      field("Доходность / бенчмарк", (recommendation.forecastReturn == null ? "—" : formatPercent(recommendation.forecastReturn)) +
        " / " + (recommendation.benchmarkReturn == null ? "—" : formatPercent(recommendation.benchmarkReturn)) +
        " · excess " + (recommendation.forecastExcess == null ? "—" : formatPercent(recommendation.forecastExcess)));
      field("Hit / просадка", (recommendation.hit == null ? "—" : (recommendation.hit ? "да" : "нет")) +
        " / " + formatPercent(recommendation.maxDrawdown));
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
      if (Array.isArray(recommendation.history) && recommendation.history.length > 1) {
        field("История изменений", recommendation.history.map(function (version) {
          return version.issuedDate + " · v" + version.version + " · " + version.action + " · " + version.thesis;
        }).join(" → "));
      }
      var facts = Array.isArray(recommendation.supportingFacts) ? recommendation.supportingFacts : [];
      if (facts.length > 0) {
        var factsRow = document.createElement("div");
        factsRow.className = "recommendation-field";
        text(factsRow, "div", "Подтверждающие факты", "recommendation-field-label");
        var factsList = document.createElement("div");
        factsList.className = "recommendation-facts";
        facts.forEach(function (fact) {
          var factRow = document.createElement("div");
          factRow.className = "recommendation-fact";
          text(factRow, "span", (fact.id || "Факт") + " · " + (fact.metric || "—"));
          text(factRow, "strong", (fact.value || "—") + (fact.unit ? " · " + fact.unit : ""));
          factsList.appendChild(factRow);
        });
        factsRow.appendChild(factsList);
        body.appendChild(factsRow);
      } else {
        field("Источники", (recommendation.sourceFactIds || []).join(" · ") || "Нет подтверждённых фактов");
      }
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
      item.appendChild(body);
      list.appendChild(item);
    });
    container.appendChild(list);
  }

  function renderStatus(data) {
    var container = panels.status;
    container.replaceChildren();
    sectionHeading(container, "ОПЕРАЦИОННЫЙ КОНТУР", "Состояние системы", "Свежесть данных, синхронизация, лимиты и предупреждения.", dateLabel(data.generatedAt));
    metricGrid(container, [
      { label: "Общий статус", value: data.overall || "—", note: "операционный контур" },
      { label: "Портфель", value: data.portfolio && data.portfolio.state || "—", note: data.portfolio && data.portfolio.detail || "" },
      { label: "Рынок", value: data.marketData && data.marketData.state || "—", note: data.marketData && data.marketData.detail || "" },
      { label: "AI", value: data.ai && data.ai.state || "—", note: data.ai && data.ai.detail || "" },
    ], "evaluation-grid");
    var card = document.createElement("article");
    card.className = "card";
    text(card, "h3", "Компоненты", "card-title");
    var components = [
      ["Портфель", data.portfolio], ["Рынок", data.marketData], ["Сводка", data.digest],
      ["Синхронизация", data.synchronization], ["Research", data.research],
      ["Sandbox executor", data.sandboxExecutor], ["AI", data.ai],
    ];
    components.forEach(function (entry) {
      var component = entry[1] || {};
      var row = document.createElement("div");
      row.className = "shadow-order-row";
      var main = document.createElement("div");
      main.className = "shadow-order-main";
      text(main, "strong", entry[0]);
      text(main, "span", component.detail || "—", "shadow-order-meta");
      row.appendChild(main);
      var details = document.createElement("div");
      details.className = "shadow-order-details";
      text(details, "strong", component.state || "—");
      if (component.ageSeconds != null) text(details, "span", formatAge(component.ageSeconds), "shadow-order-meta");
      row.appendChild(details);
      card.appendChild(row);
    });
    container.appendChild(card);
    var warnings = Array.isArray(data.warnings) ? data.warnings : [];
    if (warnings.length > 0) {
      var warning = document.createElement("article");
      warning.className = "notice is-warning";
      text(warning, "strong", "Предупреждения");
      warnings.forEach(function (item) { text(warning, "div", "• " + item); });
      container.appendChild(warning);
    }
  }

  function formatAge(seconds) {
    var value = Number(seconds);
    if (!Number.isFinite(value)) return "—";
    if (value < 60) return Math.round(value) + " с";
    if (value < 3600) return Math.floor(value / 60) + " мин";
    return Math.floor(value / 3600) + " ч";
  }

  function renderResearch(data) {
    var container = panels.research;
    container.replaceChildren();
    var items = Array.isArray(data.items) ? data.items : [];
    sectionHeading(container, "ОФИЦИАЛЬНАЯ ЛЕНТА", "Новости MOEX", "Короткая лента событий без публикации внешних текстов.", items.length + " заголовков");
    if (data.partial) {
      var partial = document.createElement("div");
      partial.className = "notice is-warning";
      text(partial, "strong", "Лента загружена частично");
      text(partial, "span", " Некоторые источники сейчас недоступны.");
      container.appendChild(partial);
    }
    if (items.length === 0) {
      emptyState(container, "✦", "Заголовков пока нет", "Попробуйте обновить раздел позже.");
      return;
    }
    var list = document.createElement("div");
    list.className = "news-list";
    items.forEach(function (item, index) {
      var card = document.createElement("article");
      card.className = "news-card";
      text(card, "span", index + 1, "news-number");
      text(card, "h3", item.title || "Без заголовка", "news-title");
      text(card, "p", dateLabel(item.publishedAt), "news-date");
      list.appendChild(card);
    });
    container.appendChild(list);
  }

  function renderShadow(data) {
    var container = panels.shadow;
    container.replaceChildren();
    var execution = data.execution || {};
    sectionHeading(container, "ТЕСТОВЫЙ КОНТУР", "Sandbox", "Автоматический эксперимент отделён от production-счёта.", data.from + " — " + data.through);
    var card = document.createElement("article");
    card.className = "sandbox-card";
    var head = document.createElement("div");
    head.className = "sandbox-status";
    var copy = document.createElement("div");
    text(copy, "h3", data.enabled ? "Sandbox активен" : "Sandbox отключён");
    text(copy, "p", data.enabled ? "История, качество исполнения и P&L доступны только из сохранённых данных." : "Включение выполняется только серверной настройкой.");
    head.appendChild(copy);
    var stateLabels = { FRESH: "Свежий", STALE: "Устарел", UNAVAILABLE: "Недоступен", NO_ACCOUNT: "Нет счёта", DISABLED: "Выключен" };
    var portfolioState = data.portfolioState || (data.enabled ? "UNAVAILABLE" : "DISABLED");
    text(head, "span", stateLabels[portfolioState] || portfolioState, portfolioState === "FRESH" ? "badge" : "badge is-warning");
    card.appendChild(head);
    if (!data.enabled) {
      container.appendChild(card);
      return;
    }
    metricGrid(card, [
      { label: "Активных счетов", value: data.activeAccounts || 0, note: "sandbox" },
      { label: "Заявок", value: execution.orders || 0, note: "за период" },
      { label: "Исполнено", value: execution.filled || 0, note: "полностью" },
      { label: "Частично", value: execution.partial || 0, note: "сверка нужна" },
      { label: "Средняя доля исполнения", value: execution.averageFillRatio ? formatPercent(execution.averageFillRatio) : "—", note: "по полученным ответам" },
    ]);
    text(card, "p", "Отклонены: " + (execution.rejected || 0) + " · неизвестны: " + (execution.unknown || 0) + " · планируются: " + (execution.planned || 0), "card-subtitle");
    text(card, "p", "Среднее отклонение цены: " + (execution.averageAdverseSlippage == null ? "—" : formatPercent(execution.averageAdverseSlippage)), "card-subtitle");
    text(card, "p", data.automaticEnabled ? "Автоматический executor включён для Sandbox." : "Автоматический executor выключен.", data.automaticEnabled ? "sandbox-auto is-on" : "sandbox-auto");
    if (portfolioState === "STALE") {
      var stale = document.createElement("div");
      stale.className = "notice is-warning";
      text(stale, "strong", "Портфель Sandbox устарел");
      text(stale, "span", " Последний снимок старше 24 часов. P&L и позиции требуют обновления.");
      card.appendChild(stale);
    } else if (portfolioState === "UNAVAILABLE" || portfolioState === "NO_ACCOUNT") {
      var unavailable = document.createElement("div");
      unavailable.className = "notice is-warning";
      text(unavailable, "strong", "Портфель Sandbox недоступен");
      text(unavailable, "span", " Сводка заявок остаётся доступной, но текущие позиции и P&L не подтверждены.");
      card.appendChild(unavailable);
    }
    var pnl = data.pnl || {};
    var pnlGrid = document.createElement("div");
    pnlGrid.className = "shadow-pnl-grid";
    [["Realized P&L", pnl.realized, pnl.realizedComplete], ["Unrealized P&L", pnl.unrealized, pnl.unrealizedComplete]].forEach(function (item) {
      var pnlCard = document.createElement("div");
      pnlCard.className = "shadow-pnl-card";
      text(pnlCard, "div", item[0], "metric-label");
      text(pnlCard, "strong", item[1] ? money(item[1]) : "—", "shadow-pnl-value");
      text(pnlCard, "div", item[1] && item[2] ? "Покрытие полное" : "Недостаточно подтверждённых данных", item[1] && item[2] ? "shadow-pnl-note is-positive" : "shadow-pnl-note");
      pnlGrid.appendChild(pnlCard);
    });
    card.appendChild(pnlGrid);
    var portfolio = data.portfolio;
    if (portfolio) {
      var portfolioCard = document.createElement("div");
      portfolioCard.className = "sandbox-portfolio";
      var portfolioHeader = document.createElement("div");
      portfolioHeader.className = "card-header-row";
      text(portfolioHeader, "h3", "Портфель Sandbox", "card-title");
      text(portfolioHeader, "span", "Обновлён " + dateLabel(portfolio.takenAt), "snapshot");
      portfolioCard.appendChild(portfolioHeader);
      metricGrid(portfolioCard, [
        { label: "Стоимость", value: money(portfolio.total), note: "текущий снимок" },
        { label: "Деньги", value: money(portfolio.cash), note: "свободный остаток" },
        { label: "Позиций", value: (portfolio.positions || []).length, note: "в портфеле" },
      ]);
      var sandboxPositions = portfolio.positions || [];
      if (sandboxPositions.length === 0) {
        text(portfolioCard, "p", "Открытых позиций пока нет.", "muted");
      } else {
        var positionList = document.createElement("div");
        positionList.className = "positions";
        text(positionList, "div", "Позиции Sandbox", "positions-title");
        sandboxPositions.forEach(function (position) {
          var row = document.createElement("div");
          row.className = "position-row";
          var main = document.createElement("div");
          main.className = "position-main";
          text(main, "div", position.ticker || position.name || "Инструмент", "position-ticker");
          text(main, "div", "Количество: " + (position.quantity || "—"), "position-name");
          row.appendChild(main);
          text(row, "div", money(position.marketValue), "position-value");
          positionList.appendChild(row);
        });
        portfolioCard.appendChild(positionList);
      }
      card.appendChild(portfolioCard);
    } else if (data.portfolioError) {
      var portfolioNotice = document.createElement("div");
      portfolioNotice.className = "notice is-warning";
      text(portfolioNotice, "strong", "Портфель Sandbox недоступен");
      text(portfolioNotice, "span", " Сводка заявок доступна, повторите обновление для чтения портфеля.");
      card.appendChild(portfolioNotice);
    }
    var history = Array.isArray(data.history) ? data.history : [];
    if (history.length > 0) {
      var historyBlock = document.createElement("div");
      historyBlock.className = "shadow-history";
      text(historyBlock, "div", "История заявок", "positions-title");
      history.forEach(function (order) {
        var row = document.createElement("div");
        row.className = "shadow-order-row";
        var main = document.createElement("div");
        main.className = "shadow-order-main";
        text(main, "strong", (order.instrument || "Инструмент") + " · " + (order.side || "—"));
        text(main, "span", "Рекомендация #" + (order.recommendationRunId || "—") + " · " + (order.issuedDate || "—"), "shadow-order-meta");
        text(main, "span", "Лоты: " + (order.executedLots || 0) + "/" + (order.requestedLots || 0) + " · fill " + formatPercent(order.fillRatio), "shadow-order-meta");
        row.appendChild(main);
        var details = document.createElement("div");
        details.className = "shadow-order-details";
        text(details, "span", order.status || "—", order.status === "FILLED" ? "badge" : "badge is-warning");
        text(details, "span", "Цена " + (order.executedPrice ? formatAmount(order.executedPrice) : "—"), "shadow-order-price");
        text(details, "span", "slippage " + formatPercent(order.adverseSlippage), "shadow-order-price");
        row.appendChild(details);
        historyBlock.appendChild(row);
      });
      card.appendChild(historyBlock);
    } else {
      text(card, "p", "История заявок за последние 30 дней пуста.", "muted");
    }
    var actions = document.createElement("div");
    actions.className = "actions";
    var shadowImport = document.createElement("button");
    shadowImport.id = "shadow-import";
    shadowImport.className = "action-button";
    shadowImport.type = "button";
    shadowImport.textContent = "Импортировать счета";
    var shadowReconcile = document.createElement("button");
    shadowReconcile.id = "shadow-reconcile";
    shadowReconcile.className = "action-button secondary";
    shadowReconcile.type = "button";
    shadowReconcile.textContent = "Сверить заявки";
    actions.appendChild(shadowImport);
    actions.appendChild(shadowReconcile);
    card.appendChild(actions);
    container.appendChild(card);
    shadowImport.addEventListener("click", function () { runShadowAction("/api/web/shadow/import"); });
    shadowReconcile.addEventListener("click", function () { runShadowAction("/api/web/shadow/reconcile"); });
  }

  function load(path) {
    return fetch(path, {
      method: "GET",
      headers: { "X-Telegram-Init-Data": telegram.initData },
      credentials: "same-origin",
    }).then(function (response) {
      if (!response.ok) throw new Error("request failed");
      return response.json();
    });
  }

  function runShadowAction(path) {
    setBusy(true);
    setStatus("Выполняется sandbox-операция…");
    fetch(path, {
      method: "POST",
      headers: { "X-Telegram-Init-Data": telegram.initData },
      credentials: "same-origin",
    }).then(function (response) {
      if (!response.ok) throw new Error("request failed");
      return response.json();
    }).then(function (data) {
      setStatus(data.message || "Sandbox-операция завершена.", "success");
      return loadAll();
    }).catch(function () {
      setStatus("Не удалось выполнить sandbox-операцию.", "error");
    }).finally(function () {
      setBusy(false);
    });
  }

  function loadAll() {
    setBusy(true);
    setStatus("Обновление сохранённого снимка…");
    var requests = [load("/api/web/portfolio"), load("/api/web/income"), load("/api/web/evaluation"), load("/api/web/research"), load("/api/web/shadow"), load("/api/web/status")];
    Promise.allSettled(requests).then(function (results) {
      var renderers = [renderPortfolio, renderIncome, renderEvaluation, renderResearch, renderShadow, renderStatus];
      var failures = 0;
      results.forEach(function (result, index) {
        if (result.status === "fulfilled") renderers[index](result.value);
        else {
          failures += 1;
          panels[tabs[index]].replaceChildren();
          errorState(panels[tabs[index]], "Раздел временно недоступен");
        }
      });
      if (failures === 0) setStatus("Снимок обновлён: " + new Date().toLocaleString("ru-RU"), "success");
      else setStatus("Снимок обновлён частично: недоступно разделов — " + failures, "error");
    }).catch(function () {
      setStatus("Не удалось загрузить сохранённый снимок.", "error");
    }).finally(function () {
      setBusy(false);
    });
  }

  refresh.addEventListener("click", loadAll);
  loadingState();
  if (!telegram || !telegram.initData) {
    setStatus("Откройте приложение из Telegram для авторизации.", "error");
    panels.portfolio.replaceChildren();
    errorState(panels.portfolio, "Нужна авторизация Telegram");
    return;
  }
  loadAll();
})();

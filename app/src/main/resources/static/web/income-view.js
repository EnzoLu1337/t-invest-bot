(function (root) {
  "use strict";

  function accountOptions(data, selected) {
    const choices = [{ value: "all", label: "Все" }];
    (data.accountChoices || []).forEach(item => choices.push({ value: item.ref, label: item.label }));
    if (selected && !choices.some(option => option.value === selected)) {
      choices.push({ value: selected, label: "Счёт недоступен" });
    }
    return choices;
  }

  function gapText(gap) {
    const dates = gap.through ? gap.date + " — " + gap.through : gap.date;
    return [dates, gap.instrument, gap.measure, gap.reason, gap.action].filter(Boolean).join(" · ");
  }

  function incomeInterval(currency) {
    if (!currency.openingAt || !currency.closingAt) return "";
    const formatter = new Intl.DateTimeFormat("ru-RU", {
      timeZone: "Europe/Moscow", dateStyle: "short", timeStyle: "short"
    });
    return formatter.format(new Date(currency.openingAt)) + " — " + formatter.format(new Date(currency.closingAt)) + " МСК";
  }

  // Filter changes and global reloads compete for the same panel.
  function load(ui) {
    const filters = { ...ui.state };
    const generation = (ui.generation || 0) + 1;
    ui.generation = generation;
    const current = () => generation === ui.generation;
    return {
      current,
      promise: ui.loadIncome(filters).catch(error => {
        if (current() && ui.last) {
          Object.assign(ui.state, ui.last.filters);
          render(ui.last.data, ui, ui.last.filters);
        }
        throw error;
      }),
      render: data => { if (current()) render(data, ui, filters); }
    };
  }

  function render(data, ui, filters = { ...ui.state }) {
    ui.last = { data, filters };
    const state = { ...filters };
    const { container, sectionHeading, text, metricGrid, filterOptions,
      setBusy, setStatus, emptyState, errorState, formatAmount } = ui;
    const document = ui.document || root.document;
    const range = ui.range || root.IncomeRange;
    const accounts = Array.isArray(data.accounts) ? data.accounts : [];
    container.replaceChildren();
    sectionHeading(container, "ФИНАНСОВЫЙ РЕЗУЛЬТАТ", "Доходы", "Выплаты, сделки и переоценка по сохранённым данным.",
      (!state.from && !state.through ? "За всю историю · " : "") + data.from + " — " + data.through + " МСК");

    function request() {
      setBusy(true);
      setStatus("Загрузка доходов за выбранный период…");
      Object.assign(ui.state, state);
      const next = load(ui);
      return next.promise.then(result => {
        if (!next.current()) return;
        next.render(result);
        setStatus("Доходы обновлены в " + new Date().toLocaleString("ru-RU"), "success");
      }).catch(() => {
        if (!next.current()) return;
        errorState(container, "Не удалось загрузить доходы. Показан предыдущий отчёт с прежними фильтрами.");
        setStatus("Не удалось обновить доходы", "error");
      }).finally(() => { if (next.current()) setBusy(false); });
    }

    function button(parent, label, action, disabled = false) {
      const element = document.createElement("button");
      element.className = "action-button secondary compact-button";
      element.type = "button";
      element.textContent = label;
      element.disabled = disabled;
      element.addEventListener("click", action);
      parent.appendChild(element);
      return element;
    }

    function showGaps(parent, gaps) {
      if (!gaps || !gaps.length) return;
      const details = document.createElement("details");
      details.className = "income-securities";
      text(details, "summary", "Пробелы в данных · " + gaps.length, "positions-title");
      gaps.forEach(gap => text(details, "p", gapText(gap), "income-security-values"));
      parent.appendChild(details);
    }

    const rangeBar = document.createElement("div");
    rangeBar.className = "income-range-bar";
    text(rangeBar, "span", "Период доходов", "filter-title");
    [["За всю историю", "all"], ["30 дней", 30], ["90 дней", 90], ["С начала года", "year"]].forEach(([label, preset]) => {
      button(rangeBar, label, () => {
        const today = new Intl.DateTimeFormat("sv-SE", { timeZone: "Europe/Moscow" }).format(new Date());
        range.setPreset(state, preset, today);
        return apply();
      });
    });
    container.appendChild(rangeBar);
    const controls = document.createElement("div");
    controls.className = "filter-bar";
    text(controls, "div", "Срез отчёта", "filter-title");
    function field(label, tag) {
      const wrapper = document.createElement("label");
      wrapper.className = "filter-field";
      text(wrapper, "span", label, "filter-label");
      const input = document.createElement(tag);
      input.className = "filter-select";
      wrapper.appendChild(input);
      controls.appendChild(wrapper);
      return input;
    }

    function dateField(label, key) {
      const input = field(label, "input");
      input.type = "date";
      input.value = state[key] || data[key] || "";
      input.addEventListener("change", () => { state[key] = input.value; });
    }
    dateField("С", "from");
    dateField("По", "through");

    function selectControl(label, key, options) {
      const select = field(label, "select");
      options.forEach(item => {
        const option = document.createElement("option");
        option.value = item.value;
        option.textContent = item.label;
        option.selected = state[key] === item.value;
        select.appendChild(option);
      });
      select.addEventListener("change", () => { state[key] = select.value; });
    }
    const names = { summary: "Итоги", securities: "По бумагам", winners: "Прибыльные", losers: "Убыточные",
      dividends: "Дивиденды", coupons: "Купоны", expenses: "Расходы", taxes: "Налоги", fees: "Комиссии",
      details: "Детализация", days: "По дням", months: "По месяцам" };
    selectControl("Категория", "view", Object.entries(names).map(([value, label]) => ({ value, label })));
    selectControl("Счёт", "account", accountOptions(data, state.account));
    const classes = accounts.flatMap(item => (item.securities || []).map(row => row.assetClass));
    if (state.assetClass && state.assetClass !== "all") classes.push(state.assetClass);
    selectControl("Класс", "assetClass", filterOptions(classes, "Неизвестно"));
    selectControl("Статус", "status", [{ value: "all", label: "Все" },
      { value: "complete", label: "Полные" }, { value: "incomplete", label: "Неполные" }]);
    const instrumentInput = field("Инструмент", "input");
    instrumentInput.value = state.instrument || "";
    function apply() {
      state.instrument = instrumentInput.value;
      state.page = 1;
      return request();
    }
    button(controls, "Применить", apply).className = "action-button compact-button";
    if ((data.pages || 1) > 1) {
      button(controls, "←", () => { state.page = data.page - 1; return request(); }, data.page <= 1);
      text(controls, "span", "Страница " + data.page + " из " + data.pages, "muted");
      button(controls, "→", () => { state.page = data.page + 1; return request(); }, data.page >= data.pages);
    }
    container.appendChild(controls);
    metricGrid(container, [
      { label: "Счетов", value: accounts.length, note: "за выбранный период" },
      { label: "Период с", value: data.from || "—", note: "дата начала" },
      { label: "Период по", value: data.through || "—", note: "дата окончания" },
      { label: "Источник", value: "Снимки", note: "без нового запроса к брокеру" },
    ]);
    if (accounts.length === 0) {
      const removed = state.account !== "all" && !data.accountChoices?.some(item => item.ref === state.account);
      emptyState(container, "↗", removed ? "Счёт недоступен" : "Нет подходящих счетов", "Проверьте выбранный счёт и фильтры.");
      return;
    }
    if (data.view && data.view !== "summary" && Array.isArray(data.rows) && data.rows.length) {
      var rowsCard = document.createElement("article"); rowsCard.className = "card"; text(rowsCard, "h3", names[data.view] || "По бумагам", "card-title");
      data.rows.forEach(function (security) {
        var details = [];
        if (data.view === "details") {
          if (security.quantity != null) details.push("количество " + security.quantity);
          if (security.realized != null) details.push("сделки " + formatAmount(security.realized));
          if (security.unrealized != null) details.push("переоценка " + formatAmount(security.unrealized));
        }
        if (security.dividends && Number(security.dividends) !== 0) details.push("дивиденды " + formatAmount(security.dividends));
        if (security.coupons && Number(security.coupons) !== 0) details.push("купоны " + formatAmount(security.coupons));
        if (security.taxes && Number(security.taxes) !== 0) details.push("налоги " + formatAmount(security.taxes));
        if (security.fees && Number(security.fees) !== 0) details.push("комиссии " + formatAmount(security.fees));
        text(rowsCard, "div", (security.account || "Счёт") + " · " + security.currency + " · " + (security.ticker || security.name || "Инструмент") + " · итог " + (security.total == null ? "—" : formatAmount(security.total)) + (details.length ? " · " + details.join(" · ") : "") + (security.gap ? " · неполно: " + security.gap : ""), "income-security-values");
      });
      container.appendChild(rowsCard);
    }
    if ((data.view === "days" || data.view === "months") && Array.isArray(data.periods) && data.periods.length) {
      var periodsCard = document.createElement("article"); periodsCard.className = "card";
      text(periodsCard, "h3", data.view === "days" ? "Доходность по дням" : "Доходность по месяцам", "card-title");
      data.periods.forEach(function (period) {
        var values = (period.currencies || []).map(function (currency) {
          var parts = [currency.currency];
          if (currency.variationMargin != null) parts.push("Вариационная маржа " + formatAmount(currency.variationMargin));
          if (currency.total != null) parts.push("Итог по операциям " + formatAmount(currency.total));
          else parts.push(currency.knownSubtotal != null ? "Известная часть " + formatAmount(currency.knownSubtotal) : "Нет полной оценки");
          if (currency.snapshotResult != null) parts.push("Результат по снимкам " + formatAmount(currency.snapshotResult), incomeInterval(currency));
          return parts.concat(currency.unresolved || []).join(" · ");
        });
        text(periodsCard, "div", (period.account || "Счёт") + " · " + period.from + (period.through !== period.from ? " — " + period.through : "") + " · " + (values.length ? values.join(" · ") : "нет данных") + (period.warning ? " · неполно: " + period.warning : ""), "income-security-values");
        showGaps(periodsCard, period.gaps);
      });
      container.appendChild(periodsCard);
    }
    if (data.view !== "summary" && !(data.rows || []).length && !(data.periods || []).length) {
      text(container, "p", "По выбранным фильтрам строк нет.", "muted");
    }
    accounts.forEach(function (account) {
      var card = document.createElement("article");
      card.className = "card";
      var accountHeader = document.createElement("div");
      accountHeader.className = "card-header-row";
      text(accountHeader, "h3", account.label || account.name || "Счёт", "card-title");
      text(accountHeader, "span", account.complete ? "Полный период" : "Неполный период", account.complete ? "badge" : "badge is-warning");
      card.appendChild(accountHeader);
      text(card, "p", data.from + " — " + data.through + " МСК · итоги по всему счёту без фильтров бумаг", "card-subtitle");
      if (!account.complete) {
        var warning = document.createElement("div");
        warning.className = "notice is-warning";
        text(warning, "strong", "Данные частичные");
        text(warning, "span", " " + (account.warning || "Часть доходных данных отсутствует.") + ".");
        card.appendChild(warning);
        showGaps(card, account.gaps);
        if (account.suggested) {
          const suggested = account.suggested;
          button(card, "Проверенный период · " + suggested.from + " — " + suggested.through, () => {
            range.setVerifiedRange(state, suggested);
            return request();
          });
        }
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
            [currency.realizedPartial ? "Сделки (частично)" : "Сделки", currency.realized],
            [currency.unrealizedPartial ? "Переоценка (частично)" : "Переоценка", currency.unrealized],
            ["Налоги", currency.taxes], ["Комиссии", currency.fees],
          ];
          if (currency.variationMargin != null) fields.push(["Вариационная маржа", currency.variationMargin]);
          if (currency.total != null) fields.push(["Итог по операциям", currency.total]);
          else if (currency.knownSubtotal != null) fields.push(["Известная часть", currency.knownSubtotal]);
          if (currency.snapshotResult != null) fields.push(["Результат по снимкам", currency.snapshotResult]);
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
          if (currency.snapshotResult != null) text(row, "p", incomeInterval(currency), "card-subtitle");
          (currency.unresolved || []).forEach(function (gap) { text(row, "p", gap, "card-copy"); });
          if (currency.total == null) text(row, "p", "Полной оценки за выбранный период нет.", "card-subtitle");
          grid.appendChild(row);
        });
        card.appendChild(grid);
      }
      var securities = data.view === "summary" && Array.isArray(account.securities) ? account.securities : [];
      var incompleteSecurities = securities.filter(function (security) { return Boolean(security.gap) || security.total == null; }).length;
      if (incompleteSecurities > 0) {
        text(card, "p", "Без полного расчёта по инструментам: " + incompleteSecurities + ". Операционные выплаты и доступные части результата показаны отдельно.", "card-subtitle");
      }
      if (securities.length > 0) {
        var details = document.createElement("details");
        details.className = "income-securities";
        var summary = document.createElement("summary");
        summary.className = "positions-title";
        summary.textContent = "По инструментам · " + securities.length;
        details.appendChild(summary);
        securities.forEach(function (security) {
          var row = document.createElement("div");
          row.className = "income-security-row";
          var label = (security.ticker || security.name || "Инструмент") + " · " + (security.currency || "—");
          text(row, "strong", label, "position-ticker");
          text(row, "span", "Количество: " + (security.quantity || "—") +
            " · сделки: " + (security.realized == null ? "—" : formatAmount(security.realized)) +
            " · переоценка: " + (security.unrealized == null ? "—" : formatAmount(security.unrealized)) +
            " · итог: " + (security.total == null ? "—" : formatAmount(security.total)), "income-security-values");
          if (security.gap) text(row, "span", "Недостаточно данных: " + security.gap, "card-subtitle");
          details.appendChild(row);
        });
        card.appendChild(details);
      }
      container.appendChild(card);
    });
  }

  const api = { accountOptions, gapText, load, render };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.IncomeView = api;
})(globalThis);

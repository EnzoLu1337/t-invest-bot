(function () {
  "use strict";

  var telegram = window.Telegram && window.Telegram.WebApp;
  var status = document.getElementById("system-status");
  var statusText = document.getElementById("status-text");
  var refresh = document.getElementById("refresh");
  var tabButtons = document.querySelectorAll("[data-tab]");
  var panels = {
    portfolio: document.getElementById("portfolio"),
    market: document.getElementById("market"),
    calendar: document.getElementById("calendar"),
    ideas: document.getElementById("ideas"),
    review: document.getElementById("review"),
    assistant: document.getElementById("assistant"),
    digest: document.getElementById("digest"),
    income: document.getElementById("income"),
    evaluation: document.getElementById("evaluation"),
    research: document.getElementById("research"),
    shadow: document.getElementById("shadow"),
    status: document.getElementById("status"),
  };
  var tabs = Object.keys(panels);
  var portfolioView = { data: null, account: "all", instrument: "all", assetClass: "all", status: "all" };
  var ideasView = { category: "all", status: "all" };
  var calendarView = { from: "", through: "", view: "calendar", account: "all", instrument: "", assetClass: "all", status: "all" };
  var incomeView = { from: "", through: "", view: "summary", page: 1, account: "all", instrument: "", assetClass: "all", status: "all" };
  var evaluationView = { issueDate: "", instrument: "all", action: "all", status: "all" };
  var shadowView = { instrument: "all", status: "all" };
  var parityEndpoints = ["/api/web/calendar", "/api/web/dividends", "/api/web/ideas", "/api/web/watch", "/api/web/position", "/api/web/assistant", "/api/web/why", "/api/web/cost", "/api/web/digest/latest", "/api/web/portfolio/details", "/api/web/portfolio/refresh", "/api/web/review/latest"];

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

  function filterBar(container, title, fields) {
    var bar = document.createElement("div");
    bar.className = "filter-bar";
    text(bar, "div", title, "filter-title");
    fields.forEach(function (field) {
      var label = document.createElement("label");
      label.className = "filter-field";
      text(label, "span", field.label, "filter-label");
      var select = document.createElement("select");
      select.id = field.id;
      select.className = "filter-select";
      select.setAttribute("aria-label", field.label);
      (field.options || []).forEach(function (option) {
        var item = document.createElement("option");
        item.value = option.value;
        item.textContent = option.label;
        item.selected = option.value === field.value;
        select.appendChild(item);
      });
      select.addEventListener("change", function () { field.change(select.value); });
      label.appendChild(select);
      bar.appendChild(label);
    });
    container.appendChild(bar);
  }

  function filterOptions(values, emptyLabel) {
    return [{ value: "all", label: "Все" }].concat(Array.from(new Set(values)).sort().map(function (value) {
      return { value: value, label: value || emptyLabel || "Неизвестно" };
    }));
  }

  function chartCard(container, title, items, formatter) {
    var card = document.createElement("article");
    card.className = "chart-card";
    text(card, "h3", title, "card-title");
    if (!items || items.length === 0) {
      text(card, "p", "Нет данных для графика.", "muted");
      container.appendChild(card);
      return;
    }
    var max = Math.max.apply(null, items.map(function (item) { return Math.abs(Number(item.value)) || 0; })) || 1;
    var bars = document.createElement("div");
    bars.className = "chart-bars";
    items.forEach(function (item) {
      var column = document.createElement("div");
      column.className = "chart-column";
      var value = Number(item.value);
      var bar = document.createElement("div");
      bar.className = "chart-bar" + (value < 0 ? " is-negative" : "");
      bar.style.height = Math.max(5, Math.round(Math.abs(value) / max * 100)) + "%";
      bar.title = item.label + " · " + formatter(item.value);
      column.appendChild(bar);
      text(column, "strong", formatter(item.value), "chart-value");
      text(column, "span", item.label, "chart-label");
      bars.appendChild(column);
    });
    card.appendChild(bars);
    container.appendChild(card);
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

  function showInstrumentDetail(position, accountName) {
    var existing = panels.portfolio.querySelector(".instrument-detail");
    if (existing) existing.remove();
    var detail = document.createElement("article");
    detail.className = "card instrument-detail";
    var header = document.createElement("div");
    header.className = "card-header-row";
    text(header, "h3", "Подробнее об инструменте", "card-title");
    var close = document.createElement("button");
    close.className = "action-button secondary compact-button";
    close.type = "button";
    close.textContent = "Закрыть";
    close.addEventListener("click", function () { detail.remove(); });
    header.appendChild(close);
    detail.appendChild(header);
    var fields = [
      ["Инструмент", (position.ticker || "—") + (position.name ? " · " + position.name : "")],
      ["Счёт", accountName || "—"],
      ["Класс", position.assetClass || "Неизвестен"],
      ["Статус", position.status || "HELD"],
      ["Количество", position.quantity || "—"],
      ["Стоимость", money(position.marketValue)],
      ["НКД", position.accruedInterest ? money(position.accruedInterest) : "—"],
    ];
    fields.forEach(function (field) {
      var row = document.createElement("div");
      row.className = "detail-row";
      text(row, "span", field[0], "meta-label");
      text(row, "strong", field[1], "meta-value");
      detail.appendChild(row);
    });
    panels.portfolio.prepend(detail);
    detail.scrollIntoView({ behavior: "smooth", block: "start" });
  }

  function renderPortfolio(data) {
    portfolioView.data = data;
    var container = panels.portfolio;
    container.replaceChildren();
    var accounts = Array.isArray(data.accounts) ? data.accounts : [];
    sectionHeading(container, "СОХРАНЁННЫЕ ДАННЫЕ", "Портфель", "Стоимость и состав по последнему доступному снимку.");
    manualRefreshControl(container, "portfolio", "портфель");
    renderCheckControl(container);
    var lookup = document.createElement("article");
    lookup.className = "card";
    text(lookup, "h3", "Позиция инструмента", "card-title");
    text(lookup, "p", "Поиск выполняется по сохранённым снимкам. Новая синхронизация не запускается.", "card-subtitle");
    var lookupForm = document.createElement("form");
    lookupForm.className = "filter-bar";
    var codeInput = document.createElement("input");
    codeInput.className = "filter-select";
    codeInput.placeholder = "Тикер, например SBER";
    codeInput.maxLength = 32;
    codeInput.setAttribute("aria-label", "Тикер инструмента");
    var boardInput = document.createElement("input");
    boardInput.className = "filter-select";
    boardInput.placeholder = "Board, например TQBR";
    boardInput.maxLength = 16;
    boardInput.setAttribute("aria-label", "Board инструмента");
    var lookupButton = document.createElement("button");
    lookupButton.type = "submit";
    lookupButton.className = "action-button compact-button";
    lookupButton.textContent = "Найти";
    lookupForm.appendChild(codeInput); lookupForm.appendChild(boardInput); lookupForm.appendChild(lookupButton);
    var lookupResult = document.createElement("div");
    lookupResult.className = "position-lookup-result";
    lookupForm.addEventListener("submit", function (event) {
      event.preventDefault();
      var code = codeInput.value.trim();
      if (!code) { lookupResult.replaceChildren(); text(lookupResult, "p", "Укажите тикер.", "muted"); return; }
      lookupButton.disabled = true;
      load("/api/web/position?code=" + encodeURIComponent(code) + (boardInput.value.trim() ? "&board=" + encodeURIComponent(boardInput.value.trim()) : ""))
        .then(function (position) { renderPositionResult(lookupResult, position); })
        .catch(function () { lookupResult.replaceChildren(); text(lookupResult, "p", "Позицию не удалось загрузить.", "muted"); })
        .finally(function () { lookupButton.disabled = false; });
    });
    lookup.appendChild(lookupForm); lookup.appendChild(lookupResult); container.appendChild(lookup);
    if (accounts.length === 0) {
      emptyState(container, "▦", "Снимков пока нет", "Когда бот сохранит портфель, счета и позиции появятся здесь отдельными карточками.");
      return;
    }

    var allPositions = accounts.reduce(function (result, account) {
      return result.concat((account.positions || []).map(function (position) {
        return Object.assign({ accountName: account.name }, position);
      }));
    }, []);
    var accountNames = accounts.map(function (account) { return account.name; });
    var instruments = allPositions.map(function (position) { return position.ticker || position.name || "Неизвестно"; });
    var classes = allPositions.map(function (position) { return position.assetClass || "Неизвестен"; });
    var statuses = allPositions.map(function (position) { return position.status || "HELD"; });
    filterBar(container, "Фильтры портфеля", [
      { id: "account-filter", label: "Счёт", value: portfolioView.account, options: filterOptions(accountNames), change: function (value) { portfolioView.account = value; renderPortfolio(data); } },
      { id: "instrument-filter", label: "Инструмент", value: portfolioView.instrument, options: filterOptions(instruments), change: function (value) { portfolioView.instrument = value; renderPortfolio(data); } },
      { id: "class-filter", label: "Класс", value: portfolioView.assetClass, options: filterOptions(classes), change: function (value) { portfolioView.assetClass = value; renderPortfolio(data); } },
      { id: "status-filter", label: "Статус", value: portfolioView.status, options: filterOptions(statuses), change: function (value) { portfolioView.status = value; renderPortfolio(data); } },
    ]);
    accounts = accounts.map(function (account) {
      return Object.assign({}, account, { positions: (account.positions || []).filter(function (position) {
        var ticker = position.ticker || position.name || "Неизвестно";
        var assetClass = position.assetClass || "Неизвестен";
        var positionStatus = position.status || "HELD";
        return (portfolioView.account === "all" || account.name === portfolioView.account) &&
          (portfolioView.instrument === "all" || ticker === portfolioView.instrument) &&
          (portfolioView.assetClass === "all" || assetClass === portfolioView.assetClass) &&
          (portfolioView.status === "all" || positionStatus === portfolioView.status);
      }) });
    }).filter(function (account) { return portfolioView.account === "all" || account.name === portfolioView.account || account.positions.length > 0; });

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
          var row = document.createElement("button");
          row.className = "position-row";
          row.type = "button";
          row.title = "Подробнее об инструменте";
          var main = document.createElement("div");
          main.className = "position-main";
          text(main, "div", position.ticker || position.name || "Позиция", "position-ticker");
          text(main, "div", position.name || ("Количество: " + (position.quantity || "—")), "position-name");
          row.appendChild(main);
          text(row, "div", money(position.marketValue), "position-value");
          row.addEventListener("click", function () { showInstrumentDetail(position, account.name); });
          list.appendChild(row);
        });
        card.appendChild(list);
      }
      grid.appendChild(card);
    });
    container.appendChild(grid);
    var hasPositionFilter = portfolioView.instrument !== "all" || portfolioView.assetClass !== "all" || portfolioView.status !== "all";
    var chartItems = accounts.filter(function (account) { return account.total || hasPositionFilter; }).map(function (account) {
      var value = hasPositionFilter ? (account.positions || []).reduce(function (sum, position) {
        return sum + (Number(position.marketValue && position.marketValue.amount) || 0);
      }, 0) : account.total.amount;
      return { label: account.name || "Счёт", value: value };
    });
    chartCard(container, "График стоимости", chartItems, formatAmount);
  }

  function renderCheckControl(container) {
    var card = document.createElement("article"); card.className = "card";
    text(card, "h3", "Проверка плана сделки", "card-title");
    text(card, "p", "Проверка использует политику и может обновить данные только после явного нажатия. Заявка не выставляется.", "card-subtitle");
    var form = document.createElement("form"); form.className = "filter-bar";
    var side = document.createElement("select"); side.className = "filter-select"; [["BUY", "Покупка"], ["SELL", "Продажа"]].forEach(function (item) { var option = document.createElement("option"); option.value = item[0]; option.textContent = item[1]; side.appendChild(option); });
    var ticker = document.createElement("input"); ticker.className = "filter-select"; ticker.placeholder = "Тикер"; ticker.maxLength = 64;
    var lots = document.createElement("input"); lots.className = "filter-select"; lots.type = "number"; lots.min = "1"; lots.max = "1000000"; lots.value = "1"; lots.placeholder = "Лоты";
    var price = document.createElement("input"); price.className = "filter-select"; price.inputMode = "decimal"; price.placeholder = "Цена, необязательно";
    var button = document.createElement("button"); button.type = "submit"; button.className = "action-button compact-button"; button.textContent = "Проверить";
    form.appendChild(side); form.appendChild(ticker); form.appendChild(lots); form.appendChild(price); form.appendChild(button);
    var result = document.createElement("div"); result.className = "position-lookup-result";
    form.addEventListener("submit", function (event) {
      event.preventDefault();
      if (!ticker.value.trim()) { result.replaceChildren(); text(result, "p", "Укажите тикер.", "muted"); return; }
      if (!window.confirm("Запустить проверку плана? Заявка выставлена не будет.")) return;
      button.disabled = true;
      fetch("/api/web/check", { method: "POST", headers: { "Content-Type": "application/json", "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin", body: JSON.stringify({ side: side.value, ticker: ticker.value.trim(), lots: lots.value, price: price.value.trim() || null }) })
        .then(function (response) { if (!response.ok) throw new Error("check failed"); return response.json(); })
        .then(function (data) {
          result.replaceChildren();
          text(result, "strong", (data.state || "—") + " · " + (data.message || ""));
          text(result, "p", (data.ticker || ticker.value) + " · " + (data.side || side.value) + " · лоты " + (data.allowedLots == null ? "—" : data.allowedLots) + "/" + (data.requestedLots == null ? lots.value : data.requestedLots) + (data.amountRub ? " · " + formatAmount(data.amountRub) + " RUB" : ""), "card-subtitle");
          if (data.policyStatus) text(result, "p", "Политика: " + data.policyStatus + (data.account ? " · счёт " + data.account : ""), "card-subtitle");
          if (data.constraints && data.constraints.length) text(result, "p", "Ограничения: " + data.constraints.join(" · "), "card-subtitle");
          text(result, "p", data.submitted ? "Заявка отправлена" : "Заявка не выставлялась.", "muted");
        }).catch(function () { result.replaceChildren(); text(result, "p", "Проверку не удалось выполнить.", "muted"); }).finally(function () { button.disabled = false; });
    });
    card.appendChild(form); card.appendChild(result); container.appendChild(card);
  }

  function renderPositionResult(container, data) {
    container.replaceChildren();
    var state = data && data.state ? data.state : "UNAVAILABLE";
    var card = document.createElement("div");
    card.className = "notice " + (state === "FRESH" ? "is-success" : "is-warning");
    text(card, "strong", (data.code || "Инструмент") + (data.board ? " · " + data.board : "") + " · " + state);
    if (data.message) text(card, "div", data.message);
    if (data.name) text(card, "div", data.name + " · " + (data.assetClass || "—") + (data.currency || ""));
    (data.holdings || []).forEach(function (holding) {
      var row = document.createElement("div"); row.className = "detail-row";
      text(row, "span", holding.account + " · " + dateLabel(holding.snapshotAt), "meta-label");
      text(row, "strong", "Количество " + (holding.quantity || "—") + " · " + money(holding.marketValue), "meta-value");
      card.appendChild(row);
      text(card, "div", "Цена " + money(holding.currentPrice) + " · средняя " + money(holding.averagePrice) + " · проверка " + (holding.consistency || "—"), "card-subtitle");
    });
    container.appendChild(card);
  }

  function renderMarket(data) {
    var panel = panels.market;
    panel.replaceChildren();
    sectionHeading(panel, "СОХРАНЁННЫЙ СНИМОК", "Рынок", "Индексы, курсы ЦБ и ключевая ставка без запуска синхронизации.", dateLabel(data.takenAt));
    manualRefreshControl(panel, "market", "рынок");
    if (data.warnings && data.warnings.length) {
      var warning = document.createElement("div"); warning.className = "notice is-warning";
      text(warning, "strong", data.state || "Данные неполные");
      data.warnings.forEach(function (item) { text(warning, "div", item); });
      panel.appendChild(warning);
    }
    metricGrid(panel, [
      { label: "Состояние", value: data.state || "—", note: "Источник: сохранённые данные" },
      { label: "Индексы", value: (data.indices || []).length },
      { label: "Курсы ЦБ", value: (data.fx || []).length },
      { label: "Кривая ОФЗ", value: (data.curve || []).length, note: data.curveDate || "Нет даты" },
    ]);
    var grid = document.createElement("div"); grid.className = "account-grid";
    (data.indices || []).concat(data.exchangeCny ? [data.exchangeCny] : []).forEach(function (item) {
      var card = document.createElement("article"); card.className = "account-card";
      text(card, "h3", item.secid || item.market, "card-title");
      text(card, "p", (item.close || "—") + " · " + (item.dayChange == null ? "—" : formatPercent(item.dayChange)), "metric-value");
      text(card, "p", "Наблюдение: " + (item.date || "нет") + " · " + (item.freshness || "NO_DATA"), "muted");
      grid.appendChild(card);
    });
    if (grid.children.length) panel.appendChild(grid);
    var macro = document.createElement("div"); macro.className = "account-grid";
    if (data.keyRate) { var rate = document.createElement("article"); rate.className = "account-card"; text(rate, "h3", "Ключевая ставка", "card-title"); text(rate, "p", data.keyRate.percent + "%", "metric-value"); text(rate, "p", "На дату: " + (data.keyRate.asOf || "нет"), "muted"); macro.appendChild(rate); }
    (data.fx || []).forEach(function (item) { var card = document.createElement("article"); card.className = "account-card"; text(card, "h3", item.currency, "card-title"); text(card, "p", item.rubPerUnit, "metric-value"); text(card, "p", "На дату: " + item.date, "muted"); macro.appendChild(card); });
    if (macro.children.length) panel.appendChild(macro);
  }

  function renderParity(data, panel, title) {
    panel.replaceChildren();
    sectionHeading(panel, "READ-ONLY", title, "Раздел подключён к структурированному API и явно показывает доступность данных.");
    var state = data && data.state ? data.state : "UNAVAILABLE";
    metricGrid(panel, [{ label: "Состояние", value: state }, { label: "Данные", value: state === "FRESH" ? "Доступны" : "Нет сохранённого снимка" }]);
    var notice = document.createElement("div"); notice.className = "notice is-warning";
    text(notice, "strong", data && data.message ? data.message : "Раздел временно недоступен");
    panel.appendChild(notice);
  }

  function manualRefreshControl(container, kind, label) {
    var bar = document.createElement("div"); bar.className = "filter-bar";
    var button = document.createElement("button"); button.type = "button"; button.className = "action-button secondary compact-button"; button.textContent = "Обновить " + label;
    var state = document.createElement("span"); state.className = "muted";
    button.addEventListener("click", function () {
      if (!window.confirm("Запустить обновление: " + label + "?")) return;
      button.disabled = true; state.replaceChildren(); text(state, "span", "Запуск…");
      fetch("/api/web/refresh/" + kind, { method: "POST", headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" })
        .then(function (response) { if (!response.ok) throw new Error("refresh failed"); return response.json(); })
        .then(function (job) {
          var attempts = 0;
          function poll() {
            return fetch("/api/web/refresh", { headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" }).then(function (response) { return response.json(); }).then(function (latest) {
              state.replaceChildren(); text(state, "span", (latest.kind || job.kind) + " · " + (latest.state || job.state) + (latest.detail ? " · " + latest.detail : ""));
              if (["QUEUED", "RUNNING"].indexOf(latest.state) >= 0 && attempts++ < 30) return new Promise(function (resolve) { window.setTimeout(function () { resolve(poll()); }, 1000); });
              return latest;
            });
          }
          return poll();
        })
        .then(function (job) { setStatus(label + ": " + job.state, job.state === "FAILED" || job.state === "UNAVAILABLE" ? "error" : "success"); loadAll(); })
        .catch(function () { state.replaceChildren(); text(state, "span", "Обновление не запущено"); setStatus("Обновление не запущено", "error"); })
        .finally(function () { button.disabled = false; });
    });
    bar.appendChild(button); bar.appendChild(state); container.appendChild(bar);
  }

  function renderAssistantCost(data) {
    var panel = panels.assistant;
    panel.replaceChildren();
    sectionHeading(panel, "AI-КОНТУР", "Assistant и расходы", "Вопросы отправляются только после явного действия пользователя.", data.state || "UNAVAILABLE");
    metricGrid(panel, [
      { label: "Состояние", value: data.state || "UNAVAILABLE" },
      { label: "Запросов", value: data.requests == null ? "—" : data.requests, note: "за сегодня" },
      { label: "Осталось", value: data.remaining == null ? "—" : data.remaining, note: "дневной лимит" },
      { label: "Стоимость", value: data.costUsd == null ? "—" : data.costUsd + " USD" },
    ]);
    if (data.message) { var notice = document.createElement("div"); notice.className = "notice is-warning"; text(notice, "span", data.message); panel.appendChild(notice); }
    var card = document.createElement("article"); card.className = "card";
    text(card, "h3", "Задать вопрос", "card-title");
    text(card, "p", "Assistant использует bounded-контекст сохранённых данных. Ответ может быть недоступен при выключенном маршруте.", "card-subtitle");
    var form = document.createElement("form"); form.className = "filter-bar";
    var input = document.createElement("textarea"); input.className = "filter-select"; input.rows = 3; input.maxLength = 1000; input.placeholder = "Например: что происходит с портфелем?"; input.setAttribute("aria-label", "Вопрос Assistant");
    var deepLabel = document.createElement("label"); deepLabel.className = "filter-field"; var deep = document.createElement("input"); deep.type = "checkbox"; deep.setAttribute("aria-label", "Пояснение ИИ"); deep.title = "Добавить отдельное пояснение ответа моделью"; text(deepLabel, "span", "Пояснение ИИ", "filter-label"); text(deepLabel, "small", "Дополнительное объяснение ответа моделью", "assistant-deep-help"); deepLabel.appendChild(deep);
    var button = document.createElement("button"); button.type = "submit"; button.className = "action-button compact-button"; button.textContent = "Спросить";
    var answer = document.createElement("div"); answer.className = "assistant-answer";
    form.appendChild(input); form.appendChild(deepLabel); form.appendChild(button); card.appendChild(form); card.appendChild(answer); panel.appendChild(card);
    form.addEventListener("submit", function (event) {
      event.preventDefault(); var question = input.value.trim(); if (!question) return;
      button.disabled = true; text(answer, "p", "Запрос выполняется…", "muted");
      fetch("/api/web/assistant", { method: "POST", headers: { "Content-Type": "application/json", "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin", body: JSON.stringify({ question: question, deep: deep.checked }) })
        .then(function (response) { if (!response.ok) throw new Error("request failed"); return response.json(); })
        .then(function (result) { answer.replaceChildren(); var box = document.createElement("div"); box.className = result.state === "FRESH" ? "notice is-success" : "notice is-warning"; text(box, "strong", result.state || "UNAVAILABLE"); text(box, "div", result.answer || result.message || "Ответ отсутствует"); answer.appendChild(box); })
        .catch(function () { answer.replaceChildren(); text(answer, "p", "Assistant недоступен.", "muted"); })
        .finally(function () { button.disabled = false; });
    });
  }

  function renderDigest(data) {
    var panel = panels.digest;
    panel.replaceChildren();
    sectionHeading(panel, "СОХРАНЁННАЯ СВОДКА", "Последний digest", "История доставки из локального хранилища. Открытие страницы не отправляет digest.", data.date || "нет даты");
    metricGrid(panel, [
      { label: "Состояние", value: data.state || "UNAVAILABLE" },
      { label: "Статус доставки", value: data.status || "—" },
      { label: "Частей", value: Array.isArray(data.parts) ? data.parts.length : 0 },
      { label: "Создан", value: data.generatedAt ? dateLabel(data.generatedAt) : "—" },
    ]);
    if (data.message) { var notice = document.createElement("div"); notice.className = "notice is-warning"; text(notice, "span", data.message); panel.appendChild(notice); }
    var parts = Array.isArray(data.parts) ? data.parts : [];
    if (!parts.length) { emptyState(panel, "≋", "Сводка недоступна", "Сохранённые части digest пока отсутствуют."); return; }
    parts.forEach(function (part) {
      var card = document.createElement("article"); card.className = "card";
      var head = document.createElement("div"); head.className = "card-header-row";
      text(head, "h3", "Часть " + part.ordinal, "card-title");
      text(head, "span", part.status || "—", part.status === "SENT" ? "badge" : "badge is-warning");
      card.appendChild(head); text(card, "pre", part.content || "", "digest-content"); panel.appendChild(card);
    });
  }

  function staleStatus() {
    var old = panels.status.querySelector(".status-stale");
    if (old) old.remove();
    var warning = document.createElement("p");
    warning.className = "notice is-warning status-stale";
    warning.textContent = "Статус устарел. Не удалось получить данные последнего ревью. Обновите снимок.";
    panels.status.prepend(warning);
  }

  var reviewState = window.ReviewState.createReviewState(load, renderReview, renderStatus, staleStatus, function (result) {
    var title = result.display && result.display.title || result.message || "Ревью недоступно";
    setStatus(title, result.status === "SUCCEEDED" ? "success" : "error");
  });

  function reviewReceived(result) {
    if (!result.runId) {
      setStatus(result.display && result.display.reason || result.message || "Ревью недоступно", "error");
      return;
    }
    return reviewState.afterReview(result);
  }

  function renderReview(data) {
    var panel = panels.review;
    var display = data.display || {};
    panel.replaceChildren();
    var reviewCandidates = Array.isArray(data.candidates) ? data.candidates : [];
    var reviewEvidence = Array.isArray(data.evidence) ? data.evidence.slice() : [];
    reviewCandidates.forEach(function (candidate) {
      (candidate.evidence || []).forEach(function (evidence) { reviewEvidence.push(evidence); });
    });
    function appendReviewEvidence(card, ids) {
      var seen = {};
      var rows = ids.filter(function (id) {
        if (seen[id]) return false;
        seen[id] = true;
        return true;
      }).map(function (id) {
        return reviewEvidence.find(function (item) { return item.id === id; });
      }).filter(Boolean);
      if (!rows.length) return;
      var details = document.createElement("details"); details.className = "review-evidence";
      text(details, "summary", "Раскрыть доказательства");
      rows.forEach(function (item) {
        var label = [item.id, item.metric, item.coverage, item.date].filter(Boolean).join(" · ");
        text(details, "p", label, "card-copy");
      });
      card.appendChild(details);
    }
    sectionHeading(panel, "ПОРТФЕЛЬНОЕ РЕВЬЮ", "Проверки и рекомендации", "Свежий локальный снимок, структурированные рыночные факты и новые кандидаты. Заявки не отправляются.", display.title || data.message || "Ревью ещё не запускалось");
    var actions = document.createElement("div"); actions.className = "filter-bar";
    var news = document.createElement("label"); news.className = "filter-field"; text(news, "span", "Рынок и новости", "filter-label");
    var newsInput = document.createElement("input"); newsInput.type = "checkbox"; newsInput.checked = data.marketNewsEnabled !== false; news.appendChild(newsInput); actions.appendChild(news);
    var candidates = document.createElement("label"); candidates.className = "filter-field"; text(candidates, "span", "Новые кандидаты", "filter-label");
    var candidateInput = document.createElement("input"); candidateInput.type = "checkbox"; candidateInput.checked = data.candidatesRequested !== false; candidates.appendChild(candidateInput); actions.appendChild(candidates);
    var run = document.createElement("button"); run.type = "button"; run.className = "action-button compact-button"; run.textContent = "Запустить ревью"; actions.appendChild(run); panel.appendChild(actions);
    run.addEventListener("click", function () {
      run.disabled = true; setStatus("Ревью выполняется…");
      fetch("/api/web/review", { method: "POST", headers: { "Content-Type": "application/json", "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin", body: JSON.stringify({ news: newsInput.checked, candidates: candidateInput.checked, accounts: [] }) })
        .then(function (response) { if (!response.ok) throw new Error("review failed"); return response.json(); })
        .then(reviewReceived)
        .catch(function () { text(panel, "p", "Ревью не удалось запустить.", "muted"); setStatus("Ревью недоступно", "error"); })
        .finally(function () { run.disabled = false; });
    });
    if (data.runId != null) {
      metricGrid(panel, [
        { label: display.time || "Время ревью", value: display.title, note: "Попытка " + (data.attempt || 1) },
        { label: "Показатели рынка", value: display.coverage || "—" },
        { label: "Новые кандидаты", value: new Set(reviewCandidates.filter(function (c) {
          return !c.held;
        }).map(function (c) { return c.code; })).size },
        { label: "Решения", value: display.decisions || "Решений нет" },
      ]);
      if (display.news) text(panel, "p", display.news, "card-copy");
      if (display.selection) text(panel, "p", display.selection, "card-copy");
      if (display.policy) text(panel, "p", display.policy, "notice is-warning");
      if (display.reason) text(panel, "p", display.reason, "notice is-warning");
    }
    if ((data.gaps || []).length) text(panel, "h3", "Ограничения данных", "card-title");
    (data.gaps || []).forEach(function (gap) { var notice = document.createElement("div"); notice.className = "notice is-warning"; text(notice, "span", gap); panel.appendChild(notice); });
    if (data.status === "BLOCKED" && data.blockedReason === "VALIDATION_FAILED" && data.retryAvailable && data.runId) {
      var retry = document.createElement("button"); retry.type = "button"; retry.className = "action-button compact-button"; retry.textContent = "Повторить ревью";
      retry.addEventListener("click", function () {
        retry.disabled = true; setStatus("Повтор ревью выполняется…");
        fetch("/api/web/review/" + encodeURIComponent(data.runId) + "/retry", { method: "POST", headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" })
          .then(function (response) { if (!response.ok) throw new Error("retry failed"); return response.json(); })
          .then(reviewReceived)
          .catch(function () { setStatus("Повтор недоступен. Запустите новое ревью.", "error"); });
      });
      panel.appendChild(retry);
    }
    if (data.status === "SUCCEEDED" && data.analysis) {
      var analysis = data.analysis;
      function analysisSection(title, points) {
        if (!Array.isArray(points) || !points.length) return;
        var card = document.createElement("article"); card.className = "card";
        text(card, "h3", title, "card-title");
        points.forEach(function (point) { text(card, "p", point.text, "card-copy"); });
        appendReviewEvidence(card, points.flatMap(function (point) { return point.evidence || []; }));
        panel.appendChild(card);
      }
      analysisSection("Выводы", analysis.headline);
      analysisSection("Изменения", analysis.changes);
      (analysis.watch || []).forEach(function (entry) {
        var item = reviewCandidates.find(function (c) { return c.instrumentRef === entry.instrumentRef; });
        var card = document.createElement("article"); card.className = "card";
        text(card, "h3", "На что смотреть" + (item && item.code ? " · " + item.code : ""), "card-title");
        text(card, "p", entry.reason.text, "card-copy");
        text(card, "p", "Контраргумент — " + entry.counterArgument.text, "card-copy");
        text(card, "p", "Что проверить — " + entry.uncertainty.text, "card-copy");
        appendReviewEvidence(card, [entry.reason, entry.counterArgument, entry.uncertainty].flatMap(function (point) {
          return point.evidence || [];
        }));
        panel.appendChild(card);
      });
      if (!(data.decisions || []).length) text(panel, "p", "ИИ не предложил отдельных действий по портфелю.", "muted");
    }
    function reviewCode(account, ref) {
      var candidate = reviewCandidates.find(function (item) {
        return item.accountRef === account && item.instrumentRef === ref;
      });
      return candidate && candidate.code || "Инструмент";
    }
    (data.decisions || []).forEach(function (decision, decisionIndex) {
      var card = document.createElement("article"); card.className = "card";
      text(card, "h3", decision.action + " · " + reviewCode(decision.accountRef, decision.instrumentRef), "card-title");
      if (decision.accountRef) text(card, "p", "Счёт: " + decision.accountRef, "card-subtitle");
      if (decision.reason && decision.reason.text) text(card, "p", "Причина: " + decision.reason.text, "card-copy");
      if (decision.counterArgument && decision.counterArgument.text) text(card, "p", "Контраргумент: " + decision.counterArgument.text, "card-copy");
      if (decision.uncertainty && decision.uncertainty.text) text(card, "p", "Неопределённость: " + decision.uncertainty.text, "card-copy");
      appendReviewEvidence(card, [].concat(
        decision.reason && decision.reason.evidence || [],
        decision.counterArgument && decision.counterArgument.evidence || [],
        decision.uncertainty && decision.uncertainty.evidence || [],
      ));
      if (decision.replacementInstrumentRef) text(card, "p", "Замена на " + reviewCode(decision.accountRef, decision.replacementInstrumentRef), "card-subtitle");
      if ((decision.action === "BUY" || decision.action === "SELL" || decision.action === "REPLACE") && data.runId) {
        var legs = decision.action === "REPLACE" ? [{ label: "Проверить продажу", value: "outgoing" }, { label: "Проверить покупку", value: "incoming" }] : [{ label: "Проверить", value: null }];
        legs.forEach(function (leg) {
          var check = document.createElement("button"); check.type = "button"; check.className = "action-button compact-button"; check.textContent = leg.label;
          var result = document.createElement("div"); result.className = "review-check-result";
          check.addEventListener("click", function () {
            check.disabled = true;
            var suffix = leg.value ? "?leg=" + encodeURIComponent(leg.value) : "";
            fetch("/api/web/review/" + encodeURIComponent(data.runId) + "/check/" + decisionIndex + suffix, { method: "POST", headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" })
              .then(function (response) { return response.json().then(function (body) { if (!response.ok) throw new Error(body.message || "check failed"); return body; }); })
              .then(function (body) { result.replaceChildren(); text(result, "p", (body.state || "—") + " · " + (body.message || "Проверка завершена"), "card-copy"); if (body.submitted === false) text(result, "p", "Заявка не отправлялась.", "muted"); })
              .catch(function (error) { result.replaceChildren(); text(result, "p", error.message || "Проверка недоступна.", "muted"); })
              .finally(function () { check.disabled = false; });
          });
          card.appendChild(check); card.appendChild(result);
        });
      }
      panel.appendChild(card);
    });
    (data.candidates || []).forEach(function (candidate) {
      var card = document.createElement("article"); card.className = "card";
      text(card, "h3", (candidate.code || candidate.instrumentRef || "Инструмент") + (candidate.held ? " · в портфеле" :
        candidate.buyAdmitted ? " · допущен к оценке покупки" : " · только наблюдение"), "card-title");
      text(card, "p", "Счёт: " + (candidate.accountRef || "—") + " · Доказательства: " + (candidate.coverage || "UNAVAILABLE"), "card-subtitle");
      if (candidate.attributes && typeof candidate.attributes === "object") {
        var attributes = Object.keys(candidate.attributes).map(function (key) { return key + " = " + candidate.attributes[key]; });
        if (attributes.length) text(card, "p", attributes.join(" · "), "card-copy");
      }
      appendReviewEvidence(card, (candidate.evidence || []).map(function (item) { return item.id; }));
      panel.appendChild(card);
    });
  }

  function renderIdeas(data) {
    var panel = panels.ideas;
    panel.replaceChildren();
    var candidates = Array.isArray(data.candidates) ? data.candidates : [];
    var watchlist = Array.isArray(data.watchlist) ? data.watchlist : [];
    sectionHeading(panel, "СОХРАНЁННЫЙ ОТБОР", "Идеи и Watchlist", "Кандидаты и ручной список из локального хранилища.", data.state || "UNAVAILABLE");
    if (data.weeklySelection) text(panel, "p", "Недельный отбор · " + data.weeklySelection.detail, "card-copy");
    filterBar(panel, "Фильтры идей", [
      { id: "idea-category-filter", label: "Класс", value: ideasView.category, options: filterOptions(candidates.map(function (item) { return item.category; })), change: function (value) { ideasView.category = value; renderIdeas(data); } },
      { id: "idea-status-filter", label: "Статус", value: ideasView.status, options: filterOptions(candidates.map(function (item) { return item.status; })), change: function (value) { ideasView.status = value; renderIdeas(data); } },
    ]);
    var visible = candidates.filter(function (item) {
      return (ideasView.category === "all" || item.category === ideasView.category) &&
        (ideasView.status === "all" || item.status === ideasView.status);
    });
    metricGrid(panel, [
      { label: "Состояние", value: data.state || "UNAVAILABLE" },
      { label: "Кандидаты", value: visible.length, note: "после фильтров" },
      { label: "Watchlist", value: watchlist.length },
      { label: "Режим", value: "Только чтение данных", note: "изменения по явной кнопке" },
    ]);
    if (data.warnings && data.warnings.length) {
      var warning = document.createElement("div"); warning.className = "notice is-warning";
      data.warnings.forEach(function (item) { text(warning, "div", item); }); panel.appendChild(warning);
    }
    var actions = document.createElement("article"); actions.className = "card";
    text(actions, "h3", "Добавить в Watchlist", "card-title");
    var form = document.createElement("form"); form.className = "filter-bar";
    var code = document.createElement("input"); code.className = "filter-select"; code.placeholder = "Тикер"; code.maxLength = 32; code.setAttribute("aria-label", "Тикер для watchlist");
    var board = document.createElement("input"); board.className = "filter-select"; board.placeholder = "Board"; board.maxLength = 16; board.setAttribute("aria-label", "Board для watchlist");
    var add = document.createElement("button"); add.type = "submit"; add.className = "action-button compact-button"; add.textContent = "Добавить";
    form.appendChild(code); form.appendChild(board); form.appendChild(add); actions.appendChild(form); panel.appendChild(actions);
    form.addEventListener("submit", function (event) {
      event.preventDefault(); if (!code.value.trim()) return;
      add.disabled = true;
      fetch("/api/web/watch", { method: "POST", headers: { "Content-Type": "application/json", "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin", body: JSON.stringify({ code: code.value.trim(), board: board.value.trim() || null }) })
        .then(function (response) { if (!response.ok) throw new Error("request failed"); return response.json(); })
        .then(function (result) { setStatus(result.message || "Watchlist обновлён", result.state === "FRESH" ? "success" : "error"); return load("/api/web/ideas"); })
        .then(renderIdeas).catch(function () { setStatus("Watchlist не обновлён", "error"); }).finally(function () { add.disabled = false; });
    });
    var grid = document.createElement("div"); grid.className = "account-grid";
    visible.forEach(function (item) {
      var card = document.createElement("article"); card.className = "account-card";
      text(card, "h3", item.ticker + " · " + item.board, "card-title");
      text(card, "p", (item.category || "—") + " · score " + (item.score == null ? "—" : item.score) + " · " + (item.status || "—"), "metric-value");
      text(card, "p", item.reason || item.need || "Причина не сохранена", "card-subtitle");
      if (item.cooldownUntil) text(card, "p", "До проверки: " + item.cooldownUntil, "muted");
      grid.appendChild(card);
    });
    if (grid.children.length) panel.appendChild(grid); else emptyState(panel, "✧", "Идей нет", "Сохранённых кандидатов с текущими фильтрами нет.");
    var watchCard = document.createElement("article"); watchCard.className = "card"; text(watchCard, "h3", "Watchlist", "card-title");
    if (!watchlist.length) text(watchCard, "p", "Список наблюдения пуст.", "muted");
    watchlist.forEach(function (item) {
      var row = document.createElement("div"); row.className = "shadow-order-row";
      text(row, "strong", item.ticker + " · " + item.board);
      var remove = document.createElement("button"); remove.type = "button"; remove.className = "action-button secondary compact-button"; remove.textContent = "Убрать";
      remove.addEventListener("click", function () {
        remove.disabled = true;
        fetch("/api/web/watch?code=" + encodeURIComponent(item.ticker) + "&board=" + encodeURIComponent(item.board), { method: "DELETE", headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" })
          .then(function (response) { if (!response.ok) throw new Error("request failed"); return response.json(); })
          .then(function (result) { setStatus(result.message || "Watchlist обновлён", "success"); return load("/api/web/ideas"); })
          .then(renderIdeas).catch(function () { setStatus("Watchlist не обновлён", "error"); }).finally(function () { remove.disabled = false; });
      });
      row.appendChild(remove); watchCard.appendChild(row);
    });
    panel.appendChild(watchCard);
  }

  function calendarMoney(value) {
    if (!value) return "сумма неизвестна";
    return formatAmount(value.amount) + " " + (value.currency || "");
  }

  function renderCalendar(data) {
    var panel = panels.calendar;
    panel.replaceChildren();
    var accounts = Array.isArray(data.accounts) ? data.accounts : [];
    sectionHeading(panel, "СОХРАНЁННЫЕ ДАННЫЕ", "Календарь и дивиденды",
      "События, выплаты и зачисления из последнего сохранённого состояния.", dateLabel(data.asOf));
    manualRefreshControl(panel, "calendar", "календарь");
    var controls = document.createElement("div"); controls.className = "filter-bar";
    text(controls, "div", "Параметры календаря", "filter-title");
    function dateControl(label, value, key) {
      var field = document.createElement("label"); field.className = "filter-field"; text(field, "span", label, "filter-label");
      var input = document.createElement("input"); input.type = "date"; input.className = "filter-select"; input.value = value || ""; input.addEventListener("change", function () { calendarView[key] = input.value; });
      field.appendChild(input); controls.appendChild(field);
    }
    dateControl("С", calendarView.from, "from"); dateControl("По", calendarView.through, "through");
    var viewField = document.createElement("label"); viewField.className = "filter-field"; text(viewField, "span", "Раздел", "filter-label");
    var viewSelect = document.createElement("select"); viewSelect.className = "filter-select";
    [{ value: "calendar", label: "События" }, { value: "summary", label: "Дивиденды" }, { value: "details", label: "Детали выплат" }, { value: "history", label: "История изменений" }].forEach(function (item) { var option = document.createElement("option"); option.value = item.value; option.textContent = item.label; option.selected = calendarView.view === item.value; viewSelect.appendChild(option); });
    viewSelect.addEventListener("change", function () { calendarView.view = viewSelect.value; }); viewField.appendChild(viewSelect); controls.appendChild(viewField);
    var accountField = document.createElement("label"); accountField.className = "filter-field"; text(accountField, "span", "Счёт", "filter-label");
    var accountSelect = document.createElement("select"); accountSelect.className = "filter-select"; [{ value: "all", label: "Все" }].concat(accounts.map(function (item) { return { value: item.ref, label: item.name || item.ref }; })).forEach(function (item) { var option = document.createElement("option"); option.value = item.value; option.textContent = item.label; option.selected = calendarView.account === item.value; accountSelect.appendChild(option); });
    accountSelect.addEventListener("change", function () { calendarView.account = accountSelect.value; }); accountField.appendChild(accountSelect); controls.appendChild(accountField);
    var instrumentInput = document.createElement("input"); instrumentInput.className = "filter-select"; instrumentInput.placeholder = "Инструмент"; instrumentInput.value = calendarView.instrument; instrumentInput.addEventListener("change", function () { calendarView.instrument = instrumentInput.value; }); controls.appendChild(instrumentInput);
    var apply = document.createElement("button"); apply.type = "button"; apply.className = "action-button compact-button"; apply.textContent = "Применить"; apply.addEventListener("click", function () {
      var query = new URLSearchParams(); if (calendarView.from) query.set("from", calendarView.from); if (calendarView.through) query.set("through", calendarView.through); if (calendarView.account !== "all") query.set("account", calendarView.account); if (calendarView.instrument) query.set("instrument", calendarView.instrument);
      var endpoint = calendarView.view === "calendar" ? "/api/web/calendar" : "/api/web/dividends"; if (calendarView.view !== "calendar") query.set("view", calendarView.view);
      setBusy(true); load(endpoint + "?" + query.toString()).then(renderCalendar).catch(function () { errorState(panel, "Не удалось загрузить календарь"); }).finally(function () { setBusy(false); });
    }); controls.appendChild(apply); panel.appendChild(controls);
    metricGrid(panel, [
      { label: "Состояние", value: data.state || "UNAVAILABLE", note: "без нового запроса к брокеру" },
      { label: "Счетов", value: accounts.length },
      { label: "Событий", value: accounts.reduce(function (total, account) { return total + (account.timeline || []).length; }, 0) },
      { label: "Дивидендов", value: accounts.reduce(function (total, account) { return total + (account.dividends || []).length; }, 0) },
    ]);
    if (data.warnings && data.warnings.length) {
      var notice = document.createElement("details"); notice.className = "notice is-warning calendar-warning-details";
      var summary = document.createElement("summary"); summary.textContent = (data.state || "Данные неполные") + " · предупреждений: " + data.warnings.length; notice.appendChild(summary);
      var warningList = document.createElement("div"); warningList.className = "calendar-warning-list";
      data.warnings.forEach(function (item) { text(warningList, "div", item); });
      notice.appendChild(warningList); panel.appendChild(notice);
    }
    if (accounts.length === 0) {
      emptyState(panel, "▣", "Календарь недоступен", "События появятся после сохранения корпоративных расписаний.");
      return;
    }
    accounts.forEach(function (account) {
      var card = document.createElement("article"); card.className = "card";
      var header = document.createElement("div"); header.className = "card-header-row";
      text(header, "h3", account.name || account.ref || "Счёт", "card-title");
      text(header, "span", account.snapshotAt ? "Снимок: " + dateLabel(account.snapshotAt) : "Снимок отсутствует", account.snapshotAt ? "badge" : "badge is-warning");
      card.appendChild(header);
      var timeline = account.timeline || [];
      if (timeline.length) {
        text(card, "h4", "Ближайшие события", "positions-title");
        timeline.slice(0, 20).forEach(function (item) {
          var row = document.createElement("div"); row.className = "income-security-row";
          text(row, "strong", (item.date || "Дата неизвестна") + " · " + (item.label || "Инструмент"), "position-ticker");
          text(row, "span", (item.role || "Событие") + " · " + calendarMoney(item.amount || item.estimate), "income-security-values");
          card.appendChild(row);
        });
      }
      if ((account.coverage || []).length) {
        text(card, "h4", "Покрытие источников", "positions-title");
        account.coverage.forEach(function (item) { text(card, "div", item.key + " · " + item.state, item.state === "FRESH" ? "muted" : "notice is-warning"); });
      }
      if ((account.revisions || []).length) {
        text(card, "h4", "Изменения расписания", "positions-title");
        account.revisions.forEach(function (item) { text(card, "div", item.date + " · " + item.kind + " · обнаружено " + dateLabel(item.detectedAt), "income-security-values"); });
      }
      if ((account.booked || []).length) {
        text(card, "h4", "Зачисления", "positions-title");
        account.booked.slice(0, 20).forEach(function (item) { text(card, "div", item.date + " · " + item.type + " · " + item.label + " · " + calendarMoney(item.amount), "income-security-values"); });
      }
      var dividends = account.dividends || [];
      if (dividends.length) {
        text(card, "h4", "Дивиденды", "positions-title");
        dividends.slice(0, 20).forEach(function (item) {
          var row = document.createElement("div"); row.className = "income-security-row";
          text(row, "strong", (item.date || "Дата неизвестна") + " · " + (item.label || "Инструмент"), "position-ticker");
          var details = "Размер: " + calendarMoney(item.amount) + " · оценка: " + calendarMoney(item.estimate) + " · " + (item.estimateBasis || "UNKNOWN");
          if (item.paymentDate) details += " · выплата: " + item.paymentDate;
          if (item.match) details += " · связь: " + item.match;
          text(row, "span", details, "income-security-values");
          card.appendChild(row);
        });
      }
      if (!timeline.length && !dividends.length) text(card, "p", "За выбранный период событий нет.", "muted");
      panel.appendChild(card);
    });
  }

  function loadIncome() {
    var query = window.IncomeRange.incomeQuery(incomeView);
    return load("/api/web/income" + (query ? "?" + query : ""));
  }

  function incomeInterval(currency) {
    if (!currency.openingAt || !currency.closingAt) return "";
    var formatter = new Intl.DateTimeFormat("ru-RU", {
      timeZone: "Europe/Moscow", dateStyle: "short", timeStyle: "short"
    });
    return formatter.format(new Date(currency.openingAt)) + " — " + formatter.format(new Date(currency.closingAt)) + " МСК";
  }

  function renderIncome(data) {
    var container = panels.income;
    container.replaceChildren();
    var accounts = Array.isArray(data.accounts) ? data.accounts : [];
    sectionHeading(container, "ФИНАНСОВЫЙ РЕЗУЛЬТАТ", "Доходы", "Выплаты, сделки и переоценка по сохранённым данным.", (!incomeView.from && !incomeView.through ? "За всю историю · " : "") + data.from + " — " + data.through + " МСК");
    var rangeBar = document.createElement("div");
    rangeBar.className = "income-range-bar";
    text(rangeBar, "span", "Период доходов", "filter-title");
    [
      ["За всю историю", "all"], ["30 дней", 30], ["90 дней", 90], ["С начала года", "year"],
    ].forEach(function (range) {
      var button = document.createElement("button");
      button.className = "action-button secondary compact-button";
      button.type = "button";
      button.textContent = range[0];
      button.addEventListener("click", function () {
        var today = new Intl.DateTimeFormat("sv-SE", { timeZone: "Europe/Moscow" }).format(new Date());
        window.IncomeRange.setPreset(incomeView, range[1], today);
        incomeView.view = viewSelect.value;
        incomeView.instrument = instrumentInput.value;
        setBusy(true);
        setStatus("Загрузка доходов за выбранный период…");
        loadIncome()
          .then(renderIncome)
          .then(function () { setStatus("Доходы обновлены: " + new Date().toLocaleString("ru-RU"), "success"); })
          .catch(function () { errorState(container, "Не удалось загрузить доходы за период"); })
          .finally(function () { setBusy(false); });
      });
      rangeBar.appendChild(button);
    });
    container.appendChild(rangeBar);
    var controls = document.createElement("div"); controls.className = "filter-bar"; text(controls, "div", "Срез отчёта", "filter-title");
    function dateField(label, value, key) { var field = document.createElement("label"); field.className = "filter-field"; text(field, "span", label, "filter-label"); var input = document.createElement("input"); input.type = "date"; input.className = "filter-select"; input.value = value || ""; input.addEventListener("change", function () { incomeView[key] = input.value; }); field.appendChild(input); controls.appendChild(field); }
    dateField("С", incomeView.from || data.from, "from"); dateField("По", incomeView.through || data.through, "through");
    var viewField = document.createElement("label"); viewField.className = "filter-field"; text(viewField, "span", "Категория", "filter-label");
    var viewSelect = document.createElement("select"); viewSelect.className = "filter-select";
    [{ value: "summary", label: "Итоги" }, { value: "securities", label: "По бумагам" }, { value: "winners", label: "Прибыльные" }, { value: "losers", label: "Убыточные" }, { value: "dividends", label: "Дивиденды" }, { value: "coupons", label: "Купоны" }, { value: "expenses", label: "Расходы" }, { value: "taxes", label: "Налоги" }, { value: "fees", label: "Комиссии" }, { value: "details", label: "Детализация" }, { value: "days", label: "По дням" }, { value: "months", label: "По месяцам" }].forEach(function (item) { var option = document.createElement("option"); option.value = item.value; option.textContent = item.label; option.selected = data.view === item.value; viewSelect.appendChild(option); });
    viewField.appendChild(viewSelect); controls.appendChild(viewField);
    function selectControl(label, value, options, key) { var field = document.createElement("label"); field.className = "filter-field"; text(field, "span", label, "filter-label"); var select = document.createElement("select"); select.className = "filter-select"; options.forEach(function (item) { var option = document.createElement("option"); option.value = item.value; option.textContent = item.label; option.selected = value === item.value; select.appendChild(option); }); select.addEventListener("change", function () { incomeView[key] = select.value; }); field.appendChild(select); controls.appendChild(field); }
    selectControl("Счёт", incomeView.account, [{ value: "all", label: "Все" }].concat(accounts.map(function (item) { return { value: item.name, label: item.name }; })), "account");
    selectControl("Класс", incomeView.assetClass, filterOptions(accounts.flatMap(function (item) { return (item.securities || []).map(function (row) { return row.assetClass; }); }), "Неизвестно"), "assetClass");
    selectControl("Статус", incomeView.status, [{ value: "all", label: "Все" }, { value: "complete", label: "Полные" }, { value: "incomplete", label: "Неполные" }], "status");
    var instrumentInput = document.createElement("input"); instrumentInput.className = "filter-select"; instrumentInput.placeholder = "Инструмент"; instrumentInput.value = incomeView.instrument; controls.appendChild(instrumentInput);
    var apply = document.createElement("button"); apply.type = "button"; apply.className = "action-button compact-button"; apply.textContent = "Применить"; apply.addEventListener("click", function () {
      incomeView.view = viewSelect.value; incomeView.instrument = instrumentInput.value; incomeView.page = 1;
      setBusy(true); loadIncome().then(renderIncome).catch(function () { errorState(container, "Не удалось загрузить срез доходов"); }).finally(function () { setBusy(false); });
    }); controls.appendChild(apply);
    if ((data.pages || 1) > 1) {
      var previous = document.createElement("button"); previous.type = "button"; previous.className = "action-button secondary compact-button"; previous.textContent = "←"; previous.disabled = data.page <= 1; previous.addEventListener("click", function () { incomeView.page = data.page - 1; loadIncome().then(renderIncome).catch(function () { setStatus("Не удалось загрузить страницу доходов", "error"); }); }); controls.appendChild(previous);
      text(controls, "span", "Страница " + data.page + " из " + data.pages, "muted");
      var next = document.createElement("button"); next.type = "button"; next.className = "action-button secondary compact-button"; next.textContent = "→"; next.disabled = data.page >= data.pages; next.addEventListener("click", function () { incomeView.page = data.page + 1; loadIncome().then(renderIncome).catch(function () { setStatus("Не удалось загрузить страницу доходов", "error"); }); }); controls.appendChild(next);
    }
    container.appendChild(controls);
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
    if (data.view && data.view !== "summary" && Array.isArray(data.rows) && data.rows.length) {
      var rowsCard = document.createElement("article"); rowsCard.className = "card"; text(rowsCard, "h3", "Строки: " + data.view, "card-title");
      data.rows.forEach(function (security) {
        var details = [];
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
      });
      container.appendChild(periodsCard);
    }
    accounts.forEach(function (account) {
      var card = document.createElement("article");
      card.className = "card";
      var accountHeader = document.createElement("div");
      accountHeader.className = "card-header-row";
      text(accountHeader, "h3", account.name || "Счёт", "card-title");
      text(accountHeader, "span", account.complete ? "Полный период" : "Неполный период", account.complete ? "badge" : "badge is-warning");
      card.appendChild(accountHeader);
      text(card, "p", data.from + " — " + (account.availableThrough || data.through) + " МСК · весь счёт", "card-subtitle");
      if (!account.complete) {
        var warning = document.createElement("div");
        warning.className = "notice is-warning";
        text(warning, "strong", "Данные частичные");
        text(warning, "span", " " + (account.warning || "Часть доходных данных отсутствует.") + ".");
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
          if (currency.total == null && currency.snapshotResult == null) {
            text(row, "p", "Полной оценки нет. Можно выбрать период с проверенными снимками в начале и конце.", "card-subtitle");
          }
          grid.appendChild(row);
        });
        card.appendChild(grid);
      }
      var securities = Array.isArray(account.securities) ? account.securities : [];
      var incompleteSecurities = securities.filter(function (security) { return Boolean(security.gap); }).length;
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

  function renderEvaluation(data) {
    var container = panels.evaluation;
    container.replaceChildren();
    sectionHeading(container, "КОНТРОЛЬ РЕКОМЕНДАЦИЙ", "Качество рекомендаций", "Что уже можно оценить по историческим выпускам.", data.from + " — " + data.through);
    renderWhyControl(container);
    var allRecommendations = Array.isArray(data.recommendations) ? data.recommendations : [];
    filterBar(container, "Фильтры рекомендаций", [
      { id: "evaluation-instrument-filter", label: "Инструмент", value: evaluationView.instrument, options: filterOptions(allRecommendations.map(function (item) { return item.code || "Неизвестно"; })), change: function (value) { evaluationView.instrument = value; renderEvaluation(data); } },
      { id: "evaluation-action-filter", label: "Действие", value: evaluationView.action, options: filterOptions(allRecommendations.map(function (item) { return item.action || "Неизвестно"; })), change: function (value) { evaluationView.action = value; renderEvaluation(data); } },
      { id: "evaluation-status-filter", label: "Статус", value: evaluationView.status, options: filterOptions(allRecommendations.map(function (item) { return item.currentStatus || "Неизвестно"; })), change: function (value) { evaluationView.status = value; renderEvaluation(data); } },
    ]);
    var recommendations = allRecommendations.filter(function (recommendation) {
      return (evaluationView.instrument === "all" || (recommendation.code || "Неизвестно") === evaluationView.instrument) &&
        (evaluationView.action === "all" || (recommendation.action || "Неизвестно") === evaluationView.action) &&
        (evaluationView.status === "all" || (recommendation.currentStatus || "Неизвестно") === evaluationView.status);
    });
    metricGrid(container, [
      { label: "Выпусков", value: recommendations.length || data.total || 0, note: "после фильтров" },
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
          text(versionRow, "strong", "v" + version.version + " · " + (version.action || "—"));
          text(versionRow, "span", (version.issuedDate || "—") + " · " + (version.thesis || "—"), "recommendation-meta");
          historyList.appendChild(versionRow);
        });
        history.appendChild(historyList);
        body.appendChild(history);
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

  function renderWhyControl(container) {
    var controls = document.createElement("div"); controls.className = "filter-bar";
    text(controls, "div", "Разбор официальной сводки", "filter-title");
    var date = document.createElement("input");
    date.type = "date"; date.value = evaluationView.issueDate; date.className = "filter-select";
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

    function available() {
      var request = ++generation;
      evaluationView.issueDate = date.value;
      issueDay = "";
      result.hidden = true;
      number.replaceChildren(); number.disabled = true; button.disabled = true;
      note.textContent = "Загружаем разборы…";
      load("/api/web/why/available" + (date.value ? "?date=" + encodeURIComponent(date.value) : ""))
        .then(function (options) {
          if (request !== generation) return;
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
        }).catch(function () {
          if (request === generation) note.textContent = "Не удалось загрузить список разборов.";
        });
    }
    date.addEventListener("change", available);
    number.addEventListener("change", function () { generation++; result.hidden = true; button.disabled = !number.value; });
    button.addEventListener("click", function () {
      if (!number.value || !issueDay) return;
      var request = ++generation;
      button.disabled = true;
      var query = new URLSearchParams({ number: number.value, date: issueDay });
      load("/api/web/why?" + query.toString()).then(function (data) {
        if (request !== generation) return;
        result.replaceChildren(); result.hidden = false;
        text(result, "h3", (data.code || "Разбор") + " · " + (data.action || "—"), "card-title");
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

  function renderStatus(data) {
    var container = panels.status;
    container.replaceChildren();
    sectionHeading(container, "ОПЕРАЦИОННЫЙ КОНТУР", "Состояние системы", "Свежесть данных, синхронизация, лимиты и предупреждения.", dateLabel(data.generatedAt));
    var refreshCard = document.createElement("article"); refreshCard.className = "card"; text(refreshCard, "h3", "Ручное обновление", "card-title"); text(refreshCard, "p", "Запускается только после явного нажатия. Производственный брокер остаётся read-only.", "card-subtitle");
    [{ kind: "portfolio", label: "Портфель" }, { kind: "market", label: "Рынок" }, { kind: "calendar", label: "Календарь" }].forEach(function (item) { var button = document.createElement("button"); button.type = "button"; button.className = "action-button secondary compact-button"; button.textContent = item.label; button.addEventListener("click", function () { if (!window.confirm("Запустить обновление: " + item.label + "?")) return; button.disabled = true; fetch("/api/web/refresh/" + item.kind, { method: "POST", headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" }).then(function (response) { if (!response.ok) throw new Error("refresh failed"); return response.json(); }).then(function (job) { setStatus(item.label + ": " + job.state, job.state === "FAILED" || job.state === "UNAVAILABLE" ? "error" : "success"); return reviewState.refresh(); }).catch(function () { setStatus("Обновление не запущено", "error"); }).finally(function () { button.disabled = false; }); }); refreshCard.appendChild(button); });
    var job = document.createElement("div"); job.className = "card-subtitle"; fetch("/api/web/refresh", { headers: { "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin" }).then(function (response) { return response.ok ? response.json() : null; }).then(function (latest) { if (latest && latest.state && latest.state !== "IDLE") text(job, "span", "Последняя задача: " + latest.kind + " · " + latest.state + (latest.detail ? " · " + latest.detail : "")); }).catch(function () {}); refreshCard.appendChild(job); container.appendChild(refreshCard);
    metricGrid(container, [
      { label: "Общий статус", value: data.overall || "—", note: "операционный контур" },
      { label: "Портфель", value: data.portfolio && data.portfolio.state || "—", note: data.portfolio && data.portfolio.detail || "" },
      { label: "Рынок", value: data.marketData && data.marketData.state || "—", note: data.marketData && data.marketData.detail || "" },
      { label: "Ревью", value: data.review && (data.review.title || data.review.state) || "—", note: data.review && data.review.detail || "" },
      { label: "AI", value: data.ai && data.ai.state || "—", note: data.ai && data.ai.detail || "" },
    ], "evaluation-grid");
    var card = document.createElement("article");
    card.className = "card";
    text(card, "h3", "Компоненты", "card-title");
    if (data.weeklySelection) text(card, "p", "Недельный отбор · " + data.weeklySelection.detail, "card-copy");
    var components = [
      ["Портфель", data.portfolio], ["Рынок", data.marketData], ["Сводка", data.digest],
      ["Синхронизация", data.synchronization], ["Research", data.research],
      ["Sandbox executor", data.sandboxExecutor], ["AI", data.ai], ["Ревью", data.review],
    ];
    if (data.ratings) components.push(["Рейтинги", data.ratings]);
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
      text(details, "strong", component.title || component.state || "—");
      if (component.ageSeconds != null) text(details, "span", formatAge(component.ageSeconds), "shadow-order-meta");
      row.appendChild(details);
      card.appendChild(row);
    });
    container.appendChild(card);
    var freshness = document.createElement("article");
    freshness.className = "card source-freshness";
    text(freshness, "h3", "Источники и свежесть", "card-title");
    if (data.ratings) components.push(["Рейтинги", data.ratings]);
    components.forEach(function (entry) {
      var component = entry[1] || {};
      var row = document.createElement("div");
      row.className = "detail-row";
      text(row, "span", entry[0], "meta-label");
      var value = (component.observedAt ? dateLabel(component.observedAt) : "Наблюдение отсутствует") +
        (component.ageSeconds == null ? "" : " · " + formatAge(component.ageSeconds));
      text(row, "strong", value, "meta-value");
      freshness.appendChild(row);
      if (Array.isArray(component.warnings)) component.warnings.forEach(function (warning) {
        text(freshness, "div", "⚠ " + warning, "card-subtitle");
      });
    });
    container.appendChild(freshness);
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
    sectionHeading(container, "ИССЛЕДОВАНИЕ", data.section === "news" ? "Новости MOEX" : (data.section || "Раздел"), "Только структурированные сохранённые источники. Неподтверждённые тексты не передаются модели.", data.state || "UNAVAILABLE");
    var controls = document.createElement("div"); controls.className = "filter-bar"; text(controls, "div", "Фильтры исследования", "filter-title");
    function selectResearch(label, value, options, key) { var field = document.createElement("label"); field.className = "filter-field"; text(field, "span", label, "filter-label"); var select = document.createElement("select"); select.className = "filter-select"; options.forEach(function (item) { var option = document.createElement("option"); option.value = item.value; option.textContent = item.label; option.selected = value === item.value; select.appendChild(option); }); select.dataset.key = key; field.appendChild(select); controls.appendChild(field); return select; }
    var sectionSelect = selectResearch("Раздел", data.section || "news", [{ value: "news", label: "Новости" }, { value: "fundamentals", label: "Фундаментальные факты" }, { value: "events", label: "Корпоративные события" }, { value: "macro", label: "Макро" }, { value: "rates", label: "Ставки и курсы" }, { value: "financials", label: "Отчётность" }, { value: "changes", label: "Изменения эмитентов" }, { value: "web", label: "Веб-поиск" }], "section");
    var freshnessSelect = selectResearch("Свежесть", "all", [{ value: "all", label: "Все" }, { value: "day", label: "24 часа" }, { value: "week", label: "7 дней" }], "freshness");
    var instrumentInput = document.createElement("input"); instrumentInput.className = "filter-select"; instrumentInput.placeholder = "Инструмент или тема"; controls.appendChild(instrumentInput);
    var apply = document.createElement("button"); apply.type = "button"; apply.className = "action-button compact-button"; apply.textContent = "Применить"; apply.addEventListener("click", function () { var query = new URLSearchParams({ section: sectionSelect.value, freshness: freshnessSelect.value, limit: "50" }); if (instrumentInput.value.trim()) query.set("instrument", instrumentInput.value.trim()); setBusy(true); load("/api/web/research?" + query.toString()).then(renderResearch).catch(function () { errorState(container, "Не удалось загрузить исследование"); }).finally(function () { setBusy(false); }); }); controls.appendChild(apply);
    var run = document.createElement("button"); run.type = "button"; run.className = "action-button secondary compact-button"; run.textContent = "Запустить раздел";
    var actionResult = document.createElement("article"); actionResult.className = "card"; actionResult.hidden = true;
    run.addEventListener("click", function () {
      var action = sectionSelect.value;
      if (action === "news") action = "web";
      if (action === "financials" && !instrumentInput.value.trim()) { actionResult.hidden = false; actionResult.replaceChildren(); text(actionResult, "p", "Укажите тикер отчётности: MGNT, PHOR, PLZL, GMKN, HYDR или YDEX.", "muted"); return; }
      run.disabled = true;
      fetch("/api/web/research/action", { method: "POST", headers: { "Content-Type": "application/json", "X-Telegram-Init-Data": telegram.initData }, credentials: "same-origin", body: JSON.stringify({ action: action, instrument: instrumentInput.value.trim() || null }) })
        .then(function (response) { if (!response.ok) throw new Error("research action failed"); return response.json(); })
        .then(function (result) { actionResult.replaceChildren(); actionResult.hidden = false; text(actionResult, "h3", result.state || "Результат", "card-title"); appendSafeTelegramMarkup(actionResult, result.message || "Нет результата"); })
        .catch(function () { actionResult.replaceChildren(); actionResult.hidden = false; text(actionResult, "p", "Раздел не удалось запустить.", "muted"); })
        .finally(function () { run.disabled = false; });
    });
    controls.appendChild(run); container.appendChild(controls); container.appendChild(actionResult);
    if (data.message) { var message = document.createElement("div"); message.className = "notice is-warning"; text(message, "strong", data.state || "UNAVAILABLE"); text(message, "span", " " + data.message); container.appendChild(message); }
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
      var title = document.createElement("h3");
      title.className = "news-title";
      var url = typeof item.url === "string" && /^https:\/\/www\.moex\.com\/n[1-9][0-9]*$/.test(item.url) ? item.url : null;
      if (url) {
        var link = document.createElement("a");
        link.href = url;
        link.target = "_blank";
        link.rel = "noopener noreferrer";
        link.textContent = item.title || "Без заголовка";
        title.appendChild(link);
      } else {
        title.textContent = item.title || "Без заголовка";
      }
      card.appendChild(title);
      text(card, "p", dateLabel(item.publishedAt), "news-date");
      list.appendChild(card);
    });
    container.appendChild(list);
  }

  function appendSafeTelegramMarkup(parent, markup) {
    var parsed = new DOMParser().parseFromString("<div>" + String(markup) + "</div>", "text/html");
    var root = parsed.body.firstElementChild;
    function copy(node, target) {
      if (node.nodeType === 3) { target.appendChild(document.createTextNode(node.nodeValue || "")); return; }
      if (node.nodeType !== 1) return;
      var tag = node.tagName.toLowerCase();
      var allowed = ["b", "strong", "i", "em", "u", "s", "code", "pre", "br", "p", "div", "a"].indexOf(tag) >= 0;
      var child = document.createElement(allowed ? tag : "span");
      if (tag === "a") {
        var href = node.getAttribute("href") || "";
        if (/^https:\/\//i.test(href)) { child.href = href; child.target = "_blank"; child.rel = "noopener noreferrer"; }
        else child = document.createElement("span");
      }
      Array.prototype.forEach.call(node.childNodes, function (nested) { copy(nested, child); });
      target.appendChild(child);
    }
    if (root) Array.prototype.forEach.call(root.childNodes, function (node) { copy(node, parent); });
  }

  function renderShadow(data) {
    var container = panels.shadow;
    container.replaceChildren();
    var execution = data.execution || {};
    var allHistory = Array.isArray(data.history) ? data.history : [];
    var history = allHistory.filter(function (order) {
      var instrument = order.instrument || "Неизвестно";
      var orderStatus = order.status || "UNKNOWN";
      return (shadowView.instrument === "all" || instrument === shadowView.instrument) &&
        (shadowView.status === "all" || orderStatus === shadowView.status);
    });
    sectionHeading(container, "ТЕСТОВЫЙ КОНТУР", "Sandbox", "Автоматический эксперимент отделён от production-счёта.", data.from + " — " + data.through);
    filterBar(container, "Фильтры Sandbox", [
      { id: "sandbox-instrument-filter", label: "Инструмент", value: shadowView.instrument, options: filterOptions(allHistory.map(function (order) { return order.instrument || "Неизвестно"; })), change: function (value) { shadowView.instrument = value; renderShadow(data); } },
      { id: "sandbox-status-filter", label: "Статус", value: shadowView.status, options: filterOptions(allHistory.map(function (order) { return order.status || "UNKNOWN"; })), change: function (value) { shadowView.status = value; renderShadow(data); } },
    ]);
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
    var analytics = document.createElement("article");
    analytics.className = "card sandbox-analytics";
    text(analytics, "h3", "Аналитика Sandbox", "card-title");
    var charts = document.createElement("div");
    charts.className = "chart-grid";
    chartCard(charts, "График P&L", [
      { label: "Realized", value: pnl.realized ? pnl.realized.amount : 0 },
      { label: "Unrealized", value: pnl.unrealized ? pnl.unrealized.amount : 0 },
    ], formatAmount);
    chartCard(charts, "График исполнения", [
      { label: "Filled", value: execution.filled || 0 },
      { label: "Partial", value: execution.partial || 0 },
      { label: "Rejected", value: execution.rejected || 0 },
      { label: "Unknown", value: execution.unknown || 0 },
      { label: "Planned", value: execution.planned || 0 },
    ], function (value) { return String(value); });
    analytics.appendChild(charts);
    card.appendChild(analytics);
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
    var generation = reviewState.begin();
    setBusy(true);
    setStatus("Обновление сохранённого снимка…");
    var requests = [load("/api/web/portfolio"), load("/api/web/market"), load("/api/web/calendar"), load("/api/web/ideas"), load("/api/web/review/latest"), load("/api/web/cost"), load("/api/web/digest/latest"), loadIncome(), load("/api/web/evaluation"), load("/api/web/research"), load("/api/web/shadow"), load("/api/web/status")];
    Promise.allSettled(requests).then(function (results) {
      var renderers = [renderPortfolio, renderMarket, renderCalendar, renderIdeas, renderReview, renderAssistantCost, renderDigest, renderIncome, renderEvaluation, renderResearch, renderShadow, renderStatus];
      var failures = 0;
      results.forEach(function (result, index) {
        var renderer = renderers[index];
        if (renderer === renderStatus) {
          if (result.status !== "fulfilled") failures += 1;
          reviewState.acceptStatus(generation, result.value);
          return;
        }
        if (renderer === renderReview) {
          if (result.status !== "fulfilled") failures += 1;
          reviewState.acceptReport(generation, result.value || { message: "Ревью временно недоступно" });
          return;
        }
        if (result.status === "fulfilled") renderer(result.value);
        else {
          failures += 1;
          panels[tabs[index]].replaceChildren();
          errorState(panels[tabs[index]], "Раздел временно недоступен");
        }
      });
      if (!reviewState.isCurrent(generation)) return;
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

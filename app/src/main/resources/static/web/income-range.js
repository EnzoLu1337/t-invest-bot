(function (root) {
  "use strict";

  function incomeQuery(state) {
    var params = new URLSearchParams();
    for (const key of ["view", "page", "from", "through", "account", "assetClass", "status", "instrument"]) {
      const value = state[key];
      if (value != null && value !== "" && value !== "all") params.set(key, String(value));
    }
    return params.toString();
  }

  function setPreset(state, preset, through) {
    state.page = 1;
    if (preset === "all") {
      state.from = state.through = "";
      return;
    }
    const start = new Date(through + "T00:00:00Z");
    if (preset === "year") start.setUTCMonth(0, 1);
    else start.setUTCDate(start.getUTCDate() - Number(preset) + 1);
    state.from = start.toISOString().slice(0, 10);
    state.through = through;
  }

  function setVerifiedRange(state, range) {
    state.from = range.from;
    state.through = range.through;
    state.page = 1;
  }

  var api = { incomeQuery, setPreset, setVerifiedRange };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.IncomeRange = api;
})(globalThis);

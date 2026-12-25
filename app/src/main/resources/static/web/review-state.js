(function (root) {
  "use strict";

  function acceptsStatus(generation, latest, observedAt, reviewAt) {
    return generation === latest && (!reviewAt || (Number.isFinite(observedAt) && observedAt >= reviewAt));
  }

  function createReviewState(load, renderReport, renderStatus, stale, onAccepted) {
    var generation = 0;
    var current = null;

    function begin() { return ++generation; }
    function isCurrent(id) { return id === generation; }

    function superseded(report) {
      return current && (!report.runId || report.runId < current.runId ||
          Date.parse(report.capturedAt) < Date.parse(current.capturedAt));
    }

    function acceptReport(id, report) {
      if (!isCurrent(id) || superseded(report)) return false;
      if (report.runId) current = report;
      renderReport(report);
      return true;
    }

    function acceptStatus(id, status) {
      if (!isCurrent(id)) return;
      var review = status && status.review;
      if (!status || !acceptsStatus(id, generation, Date.parse(review && review.observedAt),
          current && Date.parse(current.capturedAt)) ||
          (current && (!review || !review.runId || review.runId < current.runId))) {
        stale();
        return;
      }
      renderStatus(status);
    }

    async function refresh() {
      var id = begin();
      try {
        acceptStatus(id, await load("/api/web/status"));
      } catch (_) {
        if (isCurrent(id)) stale();
      }
    }

    function afterReview(report) {
      if (superseded(report)) return;
      if (acceptReport(begin(), report)) {
        if (onAccepted) onAccepted(report);
        return refresh();
      }
    }

    return { begin: begin, isCurrent: isCurrent, acceptReport: acceptReport, acceptStatus: acceptStatus,
      refresh: refresh, afterReview: afterReview };
  }

  var api = { acceptsStatus: acceptsStatus, createReviewState: createReviewState };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.ReviewState = api;
})(globalThis);

import { useCallback, useEffect, useState } from "react";
import {
  ApiError,
  api,
  type PeriodResult,
  type PeriodSummary,
  type Reconciliation,
} from "./api";
import { PeriodResultView } from "./components/PeriodResultView";
import { ReconciliationView } from "./components/ReconciliationView";
import { SimulatorView } from "./components/SimulatorView";
import { StatementsView } from "./components/StatementsView";
import { Pill } from "./components/Pill";
import { titleCase } from "./format";

/**
 * Sovereign's read-only console.
 *
 * Read-only is a property of the thing, not a label on it: there is no control here that opens a
 * period, strikes a NAV, submits a request or moves money. Those are operations with an
 * `Idempotency-Key` and an audit trail, and they belong to the people and systems that own them.
 * What this console does is make a decision the engine already made legible — to an operator
 * explaining a result, and to an advisor explaining it to a client.
 *
 * The single exception is running a simulation, which the engine performs in memory and never
 * writes to the event store.
 */

type Tab = "result" | "statements" | "reconciliation" | "simulator";

const TABS: ReadonlyArray<{ id: Tab; label: string }> = [
  { id: "result", label: "Period result" },
  { id: "statements", label: "Statements" },
  { id: "reconciliation", label: "Reconciliation" },
  { id: "simulator", label: "Simulator" },
];

export function App() {
  const [periods, setPeriods] = useState<readonly PeriodSummary[]>([]);
  const [periodId, setPeriodId] = useState<string>("");
  const [result, setResult] = useState<PeriodResult | null>(null);
  const [reconciliation, setReconciliation] = useState<Reconciliation | null>(null);
  const [tab, setTab] = useState<Tab>("result");
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);

  // Theme follows the OS unless the reader says otherwise, and the choice survives a reload.
  const [theme, setTheme] = useState<"system" | "light" | "dark">(() => {
    try {
      const stored = localStorage.getItem("sovereign.theme");
      return stored === "light" || stored === "dark" ? stored : "system";
    } catch {
      return "system";
    }
  });

  useEffect(() => {
    if (theme === "system") {
      document.documentElement.removeAttribute("data-theme");
    } else {
      document.documentElement.setAttribute("data-theme", theme);
    }
    try {
      localStorage.setItem("sovereign.theme", theme);
    } catch {
      // A private window with storage blocked is not a reason to lose the page.
    }
  }, [theme]);

  useEffect(() => {
    api
      .periods()
      .then((loaded) => {
        setPeriods(loaded);
        // The most recent dealing date is the one an operator is looking at.
        const latest = [...loaded].sort((a, b) => b.dealingDate.localeCompare(a.dealingDate))[0];
        setPeriodId(latest?.periodId ?? "");
        if (loaded.length === 0) {
          setError(
            "No dealing period has been opened yet. Run ./scripts/smoke-test.sh to set up the " +
              "worked example, then reload.",
          );
        }
      })
      .catch((cause: unknown) =>
        setError(cause instanceof ApiError ? cause.message : String(cause)),
      )
      .finally(() => setLoading(false));
  }, []);

  const load = useCallback((id: string) => {
    if (!id) {
      return;
    }
    setError(null);
    Promise.all([api.result(id), api.reconciliation(id).catch(() => null)])
      .then(([loadedResult, loadedReconciliation]) => {
        setResult(loadedResult);
        setReconciliation(loadedReconciliation);
      })
      .catch((cause: unknown) => {
        setResult(null);
        // A period that has not been run has no result yet, which is a state rather than a fault.
        setError(
          cause instanceof ApiError && cause.status === 404
            ? `Period ${id} has not produced a result yet — it has not been run.`
            : cause instanceof ApiError
              ? cause.message
              : String(cause),
        );
      });
  }, []);

  useEffect(() => load(periodId), [periodId, load]);

  const selected = periods.find((period) => period.periodId === periodId);

  return (
    <div className="shell">
      <header className="masthead">
        <div>
          <h1>Sovereign</h1>
          <p>Redemption gating engine · Northbank Private Credit Fund I</p>
        </div>
        <div style={{ display: "flex", gap: 10, alignItems: "center" }}>
          <span className="readonly">Read only</span>
          <label>
            <span className="muted">Theme</span>{" "}
            <select
              value={theme}
              onChange={(event) => setTheme(event.target.value as "system" | "light" | "dark")}
              aria-label="Colour theme"
            >
              <option value="system">System</option>
              <option value="light">Light</option>
              <option value="dark">Dark</option>
            </select>
          </label>
        </div>
      </header>

      <div className="controls">
        <label>
          Dealing period
          <select
            value={periodId}
            onChange={(event) => setPeriodId(event.target.value)}
            disabled={periods.length === 0}
          >
            {periods.length === 0 && <option value="">none</option>}
            {periods.map((period) => (
              <option key={period.periodId} value={period.periodId}>
                {period.periodId} · {period.dealingDate}
              </option>
            ))}
          </select>
        </label>
        {selected !== undefined && (
          <>
            <Pill tone={selected.state === "CLOSED" ? "good" : "neutral"} glyph={selected.state === "CLOSED" ? "✓" : "·"}>
              {titleCase(selected.state)}
            </Pill>
            <span className="muted">policy v{selected.policyVersion}</span>
          </>
        )}
      </div>

      <nav className="tabs" role="tablist" aria-label="Views">
        {TABS.map((entry) => (
          <button
            key={entry.id}
            type="button"
            role="tab"
            aria-selected={tab === entry.id}
            onClick={() => setTab(entry.id)}
          >
            {entry.label}
          </button>
        ))}
      </nav>

      {loading && <p className="muted" style={{ marginTop: 20 }}>Loading…</p>}

      {error !== null && tab !== "simulator" && (
        <p className="message" style={{ marginTop: 16 }}>
          {error}
        </p>
      )}

      <main role="tabpanel">
        {tab === "result" && result !== null && <PeriodResultView result={result} />}
        {tab === "statements" && result !== null && (
          <StatementsView periodId={periodId} result={result} />
        )}
        {tab === "reconciliation" &&
          (reconciliation !== null ? (
            <ReconciliationView reconciliation={reconciliation} />
          ) : (
            !loading && <p className="muted" style={{ marginTop: 16 }}>
              No reconciliation has run for this period yet.
            </p>
          ))}
        {tab === "simulator" && <SimulatorView />}
      </main>
    </div>
  );
}

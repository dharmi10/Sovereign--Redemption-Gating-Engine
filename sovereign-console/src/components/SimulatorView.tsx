import { useEffect, useState } from "react";
import { ApiError, api, type Simulation } from "../api";
import {
  compactDollars,
  compactUnits,
  coverageTone,
  dollars,
  gateTone,
  percent,
  ratio,
  titleCase,
  units,
} from "../format";
import { LineChart } from "./LineChart";
import { Pill } from "./Pill";

/**
 * The multi-period trajectory.
 *
 * Two charts, not one. Demand and capacity share a scale (units) and belong together — the gap
 * between them *is* the unmet demand. The coverage ratio is a multiple on a completely different
 * scale, so it gets its own chart with the policy's own warn and gate thresholds drawn on it. A
 * dual axis would have fitted all three in one frame and invited the reader to read a crossing
 * that only the scales created.
 *
 * Running a scenario is a POST, and it is the one write this console makes. The simulator drives
 * the same engine the live API does but entirely in memory: it never touches the event store, so
 * nothing here can change the fund.
 */
export function SimulatorView() {
  const [scenarios, setScenarios] = useState<readonly string[]>([]);
  const [scenario, setScenario] = useState("adverse");
  const [simulation, setSimulation] = useState<Simulation | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    api
      .scenarios()
      .then(setScenarios)
      .catch(() => setScenarios(["baseline", "adverse", "severe"]));
  }, []);

  const run = (name: string) => {
    setLoading(true);
    setError(null);
    api
      .simulate(name)
      .then(setSimulation)
      .catch((cause: unknown) =>
        setError(cause instanceof ApiError ? cause.message : String(cause)),
      )
      .finally(() => setLoading(false));
  };

  useEffect(() => {
    run(scenario);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [scenario]);

  const periods = simulation?.periods ?? [];
  const labels = periods.map((period) => period.periodId.replace("SIM-", ""));

  return (
    <>
      {/* Filters: one row, above everything they scope. */}
      <div className="controls">
        <label>
          Scenario
          <select value={scenario} onChange={(event) => setScenario(event.target.value)}>
            {(scenarios.length ? scenarios : [scenario]).map((name) => (
              <option key={name} value={name}>
                {titleCase(name)}
              </option>
            ))}
          </select>
        </label>
        <button type="button" onClick={() => run(scenario)} disabled={loading}>
          {loading ? "Running…" : "Re-run"}
        </button>
        {simulation !== null && (
          <span className="muted">
            {periods.length} periods · policy v{simulation.policyVersion}
          </span>
        )}
      </div>

      {error !== null && <p className="message">{error}</p>}

      {/* While a re-run is in flight the previous render is held at reduced opacity: no skeleton,
          no layout jump. */}
      {simulation !== null && (
        <div style={{ opacity: loading ? 0.55 : 1, transition: "opacity 120ms" }}>
          <section className="card">
            <h2>Summary</h2>
            <p className="note">
              Private credit is cash-generative: coupons and repayments refill the sleeve every
              period. Whether a fund gates depends on demand outrunning that refill rate.
            </p>
            <dl className="grid">
              <div className="tile">
                <dt>Final coverage ratio</dt>
                <dd className="hero">{ratio(simulation.summary.finalCoverageRatio)}</dd>
              </div>
              <div className="tile">
                <dt>First warning</dt>
                <dd>
                  {simulation.summary.firstWarnPeriod === undefined
                    ? "never"
                    : `period ${simulation.summary.firstWarnPeriod}`}
                </dd>
              </div>
              <div className="tile">
                <dt>First gate signalled</dt>
                <dd>
                  {simulation.summary.firstGatedNextPeriod === undefined
                    ? "never"
                    : `period ${simulation.summary.firstGatedNextPeriod}`}
                </dd>
              </div>
              <div className="tile">
                <dt>Cumulative haircut cost</dt>
                <dd>
                  {dollars(simulation.summary.cumulativeHaircutCost)}
                  {simulation.summary.cumulativeLevyCharged.cents > 0 && (
                    <small>
                      {dollars(simulation.summary.cumulativeLevyCharged)} recovered by levy
                    </small>
                  )}
                </dd>
              </div>
              <div className="tile">
                <dt>Cumulative unmet demand</dt>
                <dd>{compactUnits(simulation.summary.cumulativeUnmetDemand.micro)} units</dd>
              </div>
              <div className="tile">
                <dt>Queue at the end</dt>
                <dd>
                  {compactUnits(simulation.summary.finalQueueSize.micro)} units
                  <small>carry-forward mode only</small>
                </dd>
              </div>
            </dl>
          </section>

          <section className="card">
            <h2>Demand against capacity</h2>
            <p className="note">
              The gap between the two lines is the demand the fund could not meet. Both are units,
              so they share one axis.
            </p>
            <LineChart
              labels={labels}
              caption="Redemption demand and the capacity available to meet it, by dealing period."
              series={[
                {
                  name: "Demand",
                  token: "--series-1",
                  values: periods.map((period) => period.demandUnits.micro),
                  format: (value) => `${compactUnits(value)}u`,
                },
                {
                  name: "Capacity",
                  token: "--series-2",
                  values: periods.map((period) => period.capacityUnits.micro),
                  format: (value) => `${compactUnits(value)}u`,
                },
              ]}
            />
          </section>

          <section className="card">
            <h2>Liquidity coverage ratio</h2>
            <p className="note">
              Next period's fundable amount divided by next period's cap. Below 1.00 the fund
              cannot meet a full cap; below 0.50 the policy gates and the board is asked to look.
              Its own chart, because a multiple and a unit count do not belong on one axis.
            </p>
            <LineChart
              labels={labels}
              height={230}
              caption="Liquidity coverage ratio by dealing period, against the policy's warn and gate thresholds."
              series={[
                {
                  name: "Coverage ratio",
                  token: "--series-1",
                  values: periods.map((period) => period.coverageRatio.raw / 1_000_000),
                  format: (value) => value.toFixed(2),
                },
              ]}
              thresholds={[
                { at: 1, label: "warn 1.00", token: "--status-warning" },
                { at: 0.5, label: "gate 0.50", token: "--status-critical" },
              ]}
            />
          </section>

          <section className="card">
            <h2>Period by period</h2>
            <p className="note">
              The table view: every number the charts plot, reachable without hovering.
            </p>
            <div className="scroll">
              <table>
                <thead>
                  <tr>
                    <th>Period</th>
                    <th>Gate</th>
                    <th className="num">Demand</th>
                    <th className="num">Capacity</th>
                    <th className="num">Fill</th>
                    <th className="num">Coverage</th>
                    <th className="num">Cash</th>
                    <th className="num">Haircut cost</th>
                    <th className="num">Queue</th>
                  </tr>
                </thead>
                <tbody>
                  {periods.map((period) => {
                    const gate = gateTone(period.gateState, period.gateSignal);
                    const coverage = coverageTone(period.coverageRatio.raw);
                    return (
                      <tr key={period.periodId}>
                        <td>{period.periodId.replace("SIM-", "")}</td>
                        <td>
                          <Pill tone={gate.tone} glyph={gate.glyph}>
                            {titleCase(period.gateState)}
                          </Pill>
                        </td>
                        <td className="num">{units(period.demandUnits)}</td>
                        <td className="num">{units(period.capacityUnits)}</td>
                        <td className="num">{percent(period.fillFraction)}</td>
                        <td className="num">
                          <Pill tone={coverage.tone} glyph={coverage.glyph}>
                            {ratio(period.coverageRatio)}
                          </Pill>
                        </td>
                        <td className="num">{compactDollars(period.cash.cents)}</td>
                        <td className="num">{dollars(period.haircutCost)}</td>
                        <td className="num">{compactUnits(period.queueSize.micro)}</td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
            <p style={{ marginTop: 12, marginBottom: 0 }}>
              <span className="muted">Run digest</span>
              <br />
              <span className="digest">{simulation.digest}</span>
            </p>
          </section>
        </div>
      )}
    </>
  );
}

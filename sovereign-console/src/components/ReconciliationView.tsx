import type { Reconciliation } from "../api";
import { titleCase } from "../format";
import { Pill } from "./Pill";

/**
 * The close-time checks and any breaks they raised.
 *
 * A failing check is why a period is not closed, so the detail line matters more than the tick:
 * an operator looking at this screen is trying to find out what does not balance, and by how much.
 */
export function ReconciliationView({ reconciliation }: { reconciliation: Reconciliation }) {
  const failed = reconciliation.checks.filter((check) => !check.passed);

  return (
    <>
      <section className="card">
        <h2>Checks</h2>
        <p className="note">
          Run automatically at close, tolerance zero. A failure blocks the period from reaching
          CLOSED — a fund that cannot prove its units and cash balance has no business declaring a
          period final.
        </p>

        <p>
          {reconciliation.allPassed ? (
            <Pill tone="good" glyph="✓">
              {`All ${reconciliation.checks.length} checks passed`}
            </Pill>
          ) : (
            <Pill tone="critical" glyph="▲">
              {`${failed.length} of ${reconciliation.checks.length} checks failed`}
            </Pill>
          )}
        </p>

        <div className="scroll">
          <table>
            <thead>
              <tr>
                <th>Check</th>
                <th>Result</th>
                <th className="num">Expected</th>
                <th className="num">Actual</th>
                <th>Detail</th>
              </tr>
            </thead>
            <tbody>
              {reconciliation.checks.map((check) => (
                <tr key={check.name}>
                  <td>{titleCase(check.name.replace(/([a-z])([A-Z])/g, "$1_$2"))}</td>
                  <td>
                    {check.passed ? (
                      <Pill tone="good" glyph="✓">
                        pass
                      </Pill>
                    ) : (
                      <Pill tone="critical" glyph="▲">
                        fail
                      </Pill>
                    )}
                  </td>
                  <td className="num">{check.expected}</td>
                  <td className="num">{check.actual}</td>
                  <td style={{ whiteSpace: "normal" }}>{check.detail}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>

      <section className="card">
        <h2>Breaks</h2>
        <p className="note">
          Differences are classified, not merely counted. A <code>TIMING</code> break is fully
          explained by something instructed but not yet settled; it ages by business day and clears
          itself.
        </p>

        {reconciliation.breaks.length === 0 ? (
          <p className="muted">
            No breaks. The internal register agrees with the transfer agent, and settled payments
            agree with the rail.
          </p>
        ) : (
          <div className="scroll">
            <table>
              <thead>
                <tr>
                  <th>Type</th>
                  <th>Source</th>
                  <th>Investor</th>
                  <th className="num">Internal</th>
                  <th className="num">External</th>
                  <th className="num">Difference</th>
                  <th>Status</th>
                  <th className="num">Age</th>
                </tr>
              </thead>
              <tbody>
                {reconciliation.breaks.map((item) => (
                  <tr key={item.breakId}>
                    <td>
                      <Pill tone={item.type === "TIMING" ? "warning" : "serious"} glyph="◆">
                        {titleCase(item.type)}
                      </Pill>
                    </td>
                    <td>{titleCase(item.source)}</td>
                    <td>{item.investorId}</td>
                    <td className="num">{item.internalValue.toLocaleString("en-US")}</td>
                    <td className="num">{item.externalValue.toLocaleString("en-US")}</td>
                    <td className="num">{item.difference.toLocaleString("en-US")}</td>
                    <td>
                      {item.status === "CLEARED" ? (
                        <Pill tone="good" glyph="✓">
                          Cleared
                        </Pill>
                      ) : (
                        <Pill tone="warning" glyph="●">
                          Open
                        </Pill>
                      )}
                    </td>
                    <td className="num">
                      {item.ageDays} day{item.ageDays === 1 ? "" : "s"}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </>
  );
}

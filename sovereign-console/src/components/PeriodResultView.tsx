import type { PeriodResult } from "../api";
import { compactUnits, coverageTone, dollars, gateTone, percent, ratio, titleCase, units } from "../format";
import { Pill } from "./Pill";

/**
 * What one dealing period decided.
 *
 * The order on screen is the order the engine ran in — capacity, then allocation, then funding,
 * then the gate for next period — because an operator explaining a result traces it the same way,
 * and a layout that matches the computation is one fewer thing to hold in your head.
 */
export function PeriodResultView({ result }: { result: PeriodResult }) {
  const gate = gateTone(result.gate.state, result.gate.signal);
  const coverage = coverageTone(result.gate.coverageRatio.raw);
  const levied = result.levyCharged.cents > 0;

  return (
    <>
      <section className="card">
        <h2>Capacity and the gate</h2>
        <p className="note">
          Capacity is struck <em>before</em> allocation, so nothing downstream can discover the
          fund cannot fund what it allocated.
        </p>

        <dl className="grid">
          <div className="tile">
            <dt>Fill fraction</dt>
            <dd className="hero">{percent(result.fillFraction)}</dd>
          </div>
          <div className="tile">
            <dt>Gate</dt>
            <dd>
              <Pill tone={gate.tone} glyph={gate.glyph}>
                {titleCase(result.gate.state)}
              </Pill>
              {result.gate.signal !== "NONE" && (
                <small>signal: {titleCase(result.gate.signal)}</small>
              )}
            </dd>
          </div>
          <div className="tile">
            <dt>Capacity</dt>
            <dd>
              {dollars(result.capacity.amount)}
              <small>
                limited by {result.capacity.limitedBy.toLowerCase()} · {units(result.capacity.units)}{" "}
                units
              </small>
            </dd>
          </div>
          <div className="tile">
            <dt>Cap · buffer · fundable</dt>
            <dd>
              {dollars(result.capacity.capAmount)}
              <small>
                buffer {dollars(result.capacity.bufferAmount)} · fundable{" "}
                {dollars(result.capacity.fundable)}
              </small>
            </dd>
          </div>
          <div className="tile">
            <dt>Demand</dt>
            <dd>
              {units(result.demandUnits)}
              <small>allocated {units(result.allocatedUnits)}</small>
            </dd>
          </div>
          <div className="tile">
            <dt>Coverage next period</dt>
            <dd>
              <Pill tone={coverage.tone} glyph={coverage.glyph}>
                {ratio(result.gate.coverageRatio)}
              </Pill>
              <small>
                {dollars(result.gate.nextFundable)} fundable against{" "}
                {dollars(result.gate.nextCapAmount)} of cap
              </small>
            </dd>
          </div>
        </dl>
      </section>

      <section className="card">
        <h2>Allocations</h2>
        <p className="note">
          Pro-rata to the micro-unit, leftover micro-units to the largest discarded fractions with
          ties broken by investor id. Payouts are floored to the cent and the sub-cent remainders
          add up to the rounding residual below — nothing is lost.
        </p>

        <div className="scroll">
          <table>
            <caption>
              {result.allocations.length} request{result.allocations.length === 1 ? "" : "s"}, in
              request-id order
            </caption>
            <thead>
              <tr>
                <th>Investor</th>
                <th className="num">Requested</th>
                <th className="num">Allocated</th>
                <th className="num">Payout</th>
                {levied && <th className="num">Levy</th>}
                {levied && <th className="num">Paid</th>}
                <th className="num">Remainder</th>
                <th>Disposition</th>
                <th>Tier</th>
              </tr>
            </thead>
            <tbody>
              {result.allocations.map((allocation) => (
                <tr key={allocation.requestId}>
                  <td>
                    {allocation.investorId}
                    {allocation.compulsoryCandidate && (
                      <>
                        {" "}
                        <Pill tone="serious" glyph="◆">
                          below minimum
                        </Pill>
                      </>
                    )}
                  </td>
                  <td className="num">{units(allocation.requestedUnits)}</td>
                  <td className="num">{units(allocation.allocatedUnits)}</td>
                  <td className="num">{dollars(allocation.payout)}</td>
                  {levied && <td className="num">{dollars(allocation.levy)}</td>}
                  {levied && <td className="num">{dollars(allocation.netPayout)}</td>}
                  <td className="num">{units(allocation.remainderUnits)}</td>
                  <td>{titleCase(allocation.disposition)}</td>
                  <td>{titleCase(allocation.tier)}</td>
                </tr>
              ))}
            </tbody>
            <tfoot>
              <tr>
                <th>Total</th>
                <th className="num">{units(result.demandUnits)}</th>
                <th className="num">{units(result.allocatedUnits)}</th>
                <th className="num">{dollars(result.totalPayout)}</th>
                {levied && <th className="num">{dollars(result.levyCharged)}</th>}
                {levied && <th className="num">{dollars(result.totalNetPayout)}</th>}
                <th className="num" colSpan={3}>
                  residual {dollars(result.roundingResidual)}
                </th>
              </tr>
            </tfoot>
          </table>
        </div>
      </section>

      <section className="card">
        <h2>Funding</h2>
        <p className="note">
          The waterfall raised exactly the payouts, in policy order, without drawing cash below the
          buffer. Market value sold is grossed up with a ceiling and proceeds are floored, so a sale
          always covers the need and the fund never books a cent it could not realise.
        </p>

        <div className="scroll">
          <table>
            <thead>
              <tr>
                <th>Asset class</th>
                <th className="num">Market value sold</th>
                <th className="num">Haircut</th>
                <th className="num">Proceeds</th>
                <th className="num">Cost</th>
              </tr>
            </thead>
            <tbody>
              {result.fundingTrades.length === 0 && (
                <tr>
                  <td colSpan={5} className="muted">
                    No sale was needed — cash above the buffer covered the payouts.
                  </td>
                </tr>
              )}
              {result.fundingTrades.map((trade) => (
                <tr key={trade.tradeId}>
                  <td>{titleCase(trade.assetClass)}</td>
                  <td className="num">{dollars(trade.marketValueSold)}</td>
                  <td className="num">{percent(trade.haircut)}</td>
                  <td className="num">{dollars(trade.proceeds)}</td>
                  <td className="num">{dollars(trade.haircutCost)}</td>
                </tr>
              ))}
            </tbody>
            <tfoot>
              <tr>
                <th>Cash drawn {dollars(result.cashDrawn)}</th>
                <th className="num" colSpan={2}>
                  proceeds {dollars(result.saleProceeds)}
                </th>
                <th className="num" colSpan={2}>
                  haircut cost {dollars(result.haircutCost)}
                </th>
              </tr>
            </tfoot>
          </table>
        </div>
      </section>

      <section className="card">
        <h2>Who paid for the liquidity</h2>
        <p className="note">
          Redeemers were paid at a NAV struck before the sale, so unless the policy charges a levy
          the realised haircut lands on the investors who stayed.
        </p>

        <dl className="grid">
          <div className="tile">
            <dt>Haircut cost</dt>
            <dd>
              {dollars(result.dilution.haircutCost)}
              <small>{percent(result.dilution.costAsShareOfPaid)} of redemptions paid</small>
            </dd>
          </div>
          <div className="tile">
            <dt>Recovered by levy</dt>
            <dd>
              {dollars(result.dilution.levyCharged)}
              <small>{levied ? "charged to redeemers" : "no levy under this policy"}</small>
            </dd>
          </div>
          <div className="tile">
            <dt>Borne by remaining investors</dt>
            <dd>
              {dollars(result.dilution.costBorneByRemainingInvestors)}
              <small>${result.dilution.navPerUnitImpact} per unit</small>
            </dd>
          </div>
          <div className="tile">
            <dt>NAV per unit</dt>
            <dd>
              ${result.dilution.navPerUnitAfter}
              <small>from ${result.dilution.navPerUnitBefore} at the strike</small>
            </dd>
          </div>
        </dl>

        <p className="muted" style={{ marginTop: 10 }}>
          Borne by: {result.dilution.borneBy}.
        </p>
      </section>

      <section className="card">
        <h2>Audit</h2>
        <p className="note">
          Replaying this period from its recorded inputs must reproduce both digests. CI proves it
          on every run.
        </p>
        <dl className="grid">
          <div className="tile">
            <dt>Policy version</dt>
            <dd>{result.policyVersion}</dd>
          </div>
          <div className="tile">
            <dt>Strike NAV</dt>
            <dd>
              {dollars(result.strikeNav)}
              <small>${result.navPerUnit} per unit</small>
            </dd>
          </div>
          <div className="tile">
            <dt>Units outstanding after</dt>
            <dd>{compactUnits(result.closingUnitsOutstanding.micro)}</dd>
          </div>
          <div className="tile">
            <dt>Sub-cent dust</dt>
            <dd>
              {result.subCentDust}
              <small>numerator over 1,000,000</small>
            </dd>
          </div>
        </dl>
        <p style={{ marginTop: 12, marginBottom: 0 }}>
          <span className="muted">Input digest</span>
          <br />
          <span className="digest">{result.inputDigest}</span>
          <br />
          <span className="muted">Result digest</span>
          <br />
          <span className="digest">{result.resultDigest}</span>
        </p>
      </section>
    </>
  );
}

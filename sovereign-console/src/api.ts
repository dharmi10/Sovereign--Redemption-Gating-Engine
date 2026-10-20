/**
 * The console's view of Sovereign's API.
 *
 * These types mirror the `ApiDtos` records in `sovereign-app` field for field. The service sends
 * every quantity as an integer plus a pre-formatted string — `{ "cents": 24999687, "formatted":
 * "249996.87" }` — so the browser never does money arithmetic and never sees a float. The console
 * renders `formatted` and charts the integer. That is the whole reason the API is shaped that way,
 * and it is why there is no decimal library in this package.
 *
 * Every call here is a GET, except running a simulation, which the engine performs in memory and
 * never writes to the event store. The console cannot open a period, strike a NAV or move money.
 */

export interface Money {
  readonly cents: number;
  readonly formatted: string;
}

export interface Units {
  readonly micro: number;
  readonly formatted: string;
}

export interface Rate {
  readonly raw: number;
  readonly percent: string;
}

export interface Capacity {
  readonly capAmount: Money;
  readonly bufferAmount: Money;
  readonly fundable: Money;
  readonly amount: Money;
  readonly units: Units;
  readonly limitedBy: string;
}

export interface Gate {
  readonly state: string;
  readonly signal: string;
  readonly nextFundable: Money;
  readonly nextCapAmount: Money;
  readonly coverageRatio: Rate;
}

export interface Allocation {
  readonly requestId: string;
  readonly investorId: string;
  readonly requestedUnits: Units;
  readonly allocatedUnits: Units;
  readonly payout: Money;
  readonly levy: Money;
  readonly netPayout: Money;
  readonly remainderUnits: Units;
  readonly disposition: string;
  readonly tier: string;
  readonly compulsoryCandidate: boolean;
}

export interface FundingTrade {
  readonly tradeId: string;
  readonly assetClass: string;
  readonly marketValueSold: Money;
  readonly haircut: Rate;
  readonly proceeds: Money;
  readonly haircutCost: Money;
}

export interface Dilution {
  readonly haircutCost: Money;
  readonly levyCharged: Money;
  readonly costBorneByRemainingInvestors: Money;
  readonly redemptionsPaid: Money;
  readonly costAsShareOfPaid: Rate;
  readonly navPerUnitBefore: string;
  readonly navPerUnitAfter: string;
  readonly navPerUnitImpact: string;
  readonly remainingUnits: Units;
  readonly borneBy: string;
}

export interface SubscriptionIssuance {
  readonly requestId: string;
  readonly investorId: string;
  readonly cash: Money;
  readonly unitsIssued: Units;
}

export interface PeriodResult {
  readonly periodId: string;
  readonly policyVersion: number;
  readonly strikeNav: Money;
  readonly navPerUnit: string;
  readonly capacity: Capacity;
  readonly gate: Gate;
  readonly demandUnits: Units;
  readonly allocatedUnits: Units;
  readonly fillFraction: Rate;
  readonly totalPayout: Money;
  readonly levyCharged: Money;
  readonly totalNetPayout: Money;
  readonly roundingResidual: Money;
  readonly subCentDust: string;
  readonly allocations: readonly Allocation[];
  readonly fundingTrades: readonly FundingTrade[];
  readonly subscriptions: readonly SubscriptionIssuance[];
  readonly cashDrawn: Money;
  readonly saleProceeds: Money;
  readonly haircutCost: Money;
  readonly dilution: Dilution;
  readonly closingUnitsOutstanding: Units;
  readonly inputDigest: string;
  readonly resultDigest: string;
}

export interface Statement {
  readonly periodId: string;
  readonly investorId: string;
  readonly navPerUnit: string;
  readonly requestedUnits: Units;
  readonly allocatedUnits: Units;
  readonly payout: Money;
  readonly levy: Money;
  readonly netPayout: Money;
  readonly remainderUnits: Units;
  readonly disposition: string;
  readonly demandUnits: Units;
  readonly capacityUnits: Units;
  readonly fillFraction: Rate;
  readonly gateState: string;
  readonly closingHolding: Units;
  readonly closingHoldingValue: Money;
  readonly compulsoryCandidate: boolean;
  readonly explanation: string;
}

export interface Check {
  readonly name: string;
  readonly passed: boolean;
  readonly expected: string;
  readonly actual: string;
  readonly detail: string;
}

export interface Break {
  readonly breakId: string;
  readonly type: string;
  readonly source: string;
  readonly investorId: string;
  readonly reference: string;
  readonly internalValue: number;
  readonly externalValue: number;
  readonly difference: number;
  readonly status: string;
  readonly firstSeenDate: string;
  readonly ageDays: number;
}

export interface Reconciliation {
  readonly periodId: string;
  readonly allPassed: boolean;
  readonly checks: readonly Check[];
  readonly breaks: readonly Break[];
}

export interface SimulationPeriod {
  readonly period: number;
  readonly periodId: string;
  readonly strikeNav: Money;
  readonly navPerUnit: string;
  readonly demandUnits: Units;
  readonly capacityUnits: Units;
  readonly capacityAmount: Money;
  readonly fillFraction: Rate;
  readonly gateState: string;
  readonly gateSignal: string;
  readonly cash: Money;
  readonly tbills: Money;
  readonly liquidLoans: Money;
  readonly illiquidBook: Money;
  readonly haircutCost: Money;
  readonly couponInflow: Money;
  readonly principalInflow: Money;
  readonly subscriptionInflow: Money;
  readonly payouts: Money;
  readonly levyCharged: Money;
  readonly dilutionBorneByRemaining: Money;
  readonly coverageRatio: Rate;
  readonly queueSize: Units;
  readonly unmetDemand: Units;
  readonly resultDigest: string;
}

export interface SimulationSummary {
  // The service runs Jackson with `default-property-inclusion: non_null`, so an absent value is
  // an absent *key* rather than an explicit null. These are optional for that reason, and every
  // read of them goes through `??` — a `=== null` check would silently render "undefined".
  readonly firstWarnPeriod?: number;
  readonly firstGatedNextPeriod?: number;
  readonly cumulativeHaircutCost: Money;
  readonly cumulativeLevyCharged: Money;
  readonly cumulativeUnmetDemand: Units;
  readonly finalQueueSize: Units;
  readonly finalCoverageRatio: Rate;
  readonly finalNav: Money;
  readonly finalNavPerUnit: string;
}

export interface Simulation {
  readonly scenario: string;
  readonly policyVersion: number;
  readonly periods: readonly SimulationPeriod[];
  readonly summary: SimulationSummary;
  readonly digest: string;
  readonly comparedWith?: Simulation;
}

export interface PeriodSummary {
  readonly periodId: string;
  readonly fundId: string;
  readonly dealingDate: string;
  readonly cutoffAt: string;
  readonly paymentDate: string;
  readonly state: string;
  readonly policyVersion: number;
  readonly strikeNav?: Money;
  readonly navPerUnit?: string;
  readonly navLocked: boolean;
}

export interface Policy {
  readonly version: number;
  readonly redemptionCap: Rate;
  readonly cashBuffer: Rate;
  readonly waterfall: readonly string[];
  readonly fairnessMode: string;
  readonly minimumHolding: Money;
  readonly antiDilutionLevy: Rate;
}

/** An RFC 9457 problem document, which is how every Sovereign error arrives. */
export interface Problem {
  readonly title?: string;
  readonly detail?: string;
  readonly code?: string;
  readonly status?: number;
}

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
  ) {
    super(message);
    this.name = "ApiError";
  }
}

/**
 * The service is same-origin in the built image and proxied in development, so the base is empty
 * in both. `VITE_API_BASE` exists only for pointing a local console at a deployed service.
 */
const BASE: string = (import.meta.env.VITE_API_BASE as string | undefined) ?? "";

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`${BASE}${path}`, {
      ...init,
      headers: { Accept: "application/json", ...init?.headers },
    });
  } catch (cause) {
    // A network failure is the common case in a demo — the service is simply not running — so it
    // gets its own message rather than surfacing "Failed to fetch".
    throw new ApiError(0, "UNREACHABLE", `Could not reach Sovereign at ${BASE || "this origin"}.`);
  }

  if (!response.ok) {
    const problem = (await response.json().catch(() => ({}))) as Problem;
    throw new ApiError(
      response.status,
      problem.code ?? String(response.status),
      problem.detail ?? problem.title ?? `${response.status} ${response.statusText}`,
    );
  }

  return (await response.json()) as T;
}

export const api = {
  periods: () => request<PeriodSummary[]>("/funds/northbank-pc-1/periods"),
  policies: () => request<Policy[]>("/policies"),
  result: (periodId: string) => request<PeriodResult>(`/periods/${encodeURIComponent(periodId)}/result`),
  statement: (periodId: string, investorId: string) =>
    request<Statement>(
      `/periods/${encodeURIComponent(periodId)}/statements/${encodeURIComponent(investorId)}`,
    ),
  dilution: (periodId: string) => request<Dilution>(`/periods/${encodeURIComponent(periodId)}/dilution`),
  reconciliation: (periodId: string) =>
    request<Reconciliation>(`/reconciliations/${encodeURIComponent(periodId)}`),
  scenarios: () => request<string[]>("/simulations/scenarios"),

  /**
   * Runs a bundled scenario. In-memory and read-only: the simulator drives the same engine the
   * live API does but never touches the event store, which is why a read-only console may do it.
   */
  simulate: (scenario: string, comparePolicyVersion?: number) => {
    const query = comparePolicyVersion === undefined ? "" : `?comparePolicyVersion=${comparePolicyVersion}`;
    return request<Simulation>(`/simulations/${encodeURIComponent(scenario)}${query}`, {
      method: "POST",
    });
  },
};

import type { Money, Rate, Units } from "./api";

/**
 * Presentation only.
 *
 * The service already sent every quantity formatted — `formatted: "249996.87"` beside
 * `cents: 24999687` — so nothing here recomputes a value. These helpers add grouping and a
 * currency mark for display, and convert integers to plain numbers for the charts' geometry,
 * which is the one place a float is harmless because it only ever becomes a pixel.
 */

const GROUPED = new Intl.NumberFormat("en-US", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

const COMPACT = new Intl.NumberFormat("en-US", {
  notation: "compact",
  maximumFractionDigits: 1,
});

export function dollars(money: Money): string {
  return `$${GROUPED.format(Number(money.formatted))}`;
}

/** For axis ticks, where "$1.2M" beats "1,200,000.00". */
export function compactDollars(cents: number): string {
  return `$${COMPACT.format(cents / 100)}`;
}

export function units(value: Units): string {
  return new Intl.NumberFormat("en-US", {
    minimumFractionDigits: 6,
    maximumFractionDigits: 6,
  }).format(Number(value.formatted));
}

export function compactUnits(micro: number): string {
  return COMPACT.format(micro / 1_000_000);
}

export function percent(rate: Rate): string {
  return `${rate.percent}%`;
}

/** A rate as a plain multiple, which is how a coverage ratio reads: 0.57, not 57%. */
export function ratio(rate: Rate): string {
  return (rate.raw / 1_000_000).toFixed(3);
}

export type Tone = "good" | "warning" | "serious" | "critical" | "neutral";

/**
 * A gate state's tone and glyph. The glyph is not decoration: a status colour never carries
 * meaning alone, so every pill ships a mark and a word that survive greyscale and forced colours.
 */
export function gateTone(state: string, signal?: string): { tone: Tone; glyph: string } {
  if (signal === "GATED_NEXT") {
    return { tone: "critical", glyph: "▲" };
  }
  switch (state) {
    case "OPEN":
      return signal === "WARN"
        ? { tone: "warning", glyph: "●" }
        : { tone: "good", glyph: "✓" };
    case "PRORATED_BY_CAP":
      return { tone: "warning", glyph: "●" };
    case "LIMITED_BY_LIQUIDITY":
      return { tone: "serious", glyph: "◆" };
    case "SUSPENDED":
      return { tone: "critical", glyph: "▲" };
    default:
      return { tone: "neutral", glyph: "·" };
  }
}

/** Coverage below 1.0 warns and below 0.5 gates, which are the policy's own thresholds. */
export function coverageTone(raw: number): { tone: Tone; glyph: string } {
  if (raw < 500_000) {
    return { tone: "critical", glyph: "▲" };
  }
  if (raw < 1_000_000) {
    return { tone: "warning", glyph: "●" };
  }
  return { tone: "good", glyph: "✓" };
}

export function titleCase(value: string): string {
  return value
    .toLowerCase()
    .split("_")
    .map((word) => word.charAt(0).toUpperCase() + word.slice(1))
    .join(" ");
}

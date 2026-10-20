import { useId, useMemo, useRef, useState } from "react";

/**
 * A small inline-SVG line chart over a handful of dealing periods.
 *
 * Inline SVG rather than a charting library: eight periods and two series do not justify a
 * dependency, and the mark specs here — 2px strokes, >=8px markers with a 2px surface ring,
 * recessive grid, direct labels on the last point, a crosshair that snaps to the nearest period —
 * are easier to honour directly than to talk a library out of.
 *
 * Two rules shape the API. There is no second y-axis: a caller with two measures of different
 * scale renders two charts, because a dual axis lets the reader infer a crossing that is an
 * artefact of the scales. And every value the tooltip shows is also in the table the parent
 * renders, so the hover layer enhances and never gates.
 */

export interface Series {
  readonly name: string;
  /** A CSS custom property name, e.g. `--series-1`; colour never arrives as a literal. */
  readonly token: string;
  readonly values: readonly number[];
  /** Renders one value for the tooltip, the axis and the direct label. */
  readonly format: (value: number) => string;
}

export interface Threshold {
  readonly at: number;
  readonly label: string;
  readonly token: string;
}

interface Props {
  readonly labels: readonly string[];
  readonly series: readonly Series[];
  readonly thresholds?: readonly Threshold[];
  /** Forces the y-axis to include zero. On by default: a truncated axis exaggerates change. */
  readonly includeZero?: boolean;
  readonly height?: number;
  readonly caption: string;
}

const PAD = { top: 18, right: 58, bottom: 30, left: 66 } as const;
const WIDTH = 760;

function niceCeiling(value: number): number {
  if (value <= 0) {
    return 1;
  }
  const magnitude = 10 ** Math.floor(Math.log10(value));
  for (const step of [1, 1.5, 2, 2.5, 3, 4, 5, 7.5, 10]) {
    if (value <= step * magnitude) {
      return step * magnitude;
    }
  }
  return 10 * magnitude;
}

export function LineChart({
  labels,
  series,
  thresholds = [],
  includeZero = true,
  height = 260,
  caption,
}: Props) {
  const clipId = useId();
  const frame = useRef<HTMLDivElement>(null);
  const [active, setActive] = useState<number | null>(null);

  const plotWidth = WIDTH - PAD.left - PAD.right;
  const plotHeight = height - PAD.top - PAD.bottom;

  const { min, max } = useMemo(() => {
    const all = [...series.flatMap((one) => [...one.values]), ...thresholds.map((one) => one.at)];
    const highest = all.length ? Math.max(...all) : 1;
    const lowest = includeZero ? 0 : Math.min(...all, 0);
    return { min: lowest, max: niceCeiling(highest) || 1 };
  }, [series, thresholds, includeZero]);

  const span = max - min || 1;
  const x = (index: number) =>
    PAD.left + (labels.length <= 1 ? plotWidth / 2 : (index * plotWidth) / (labels.length - 1));
  const y = (value: number) => PAD.top + plotHeight - ((value - min) / span) * plotHeight;

  const ticks = useMemo(() => {
    const count = 4;
    return Array.from({ length: count + 1 }, (_, step) => min + (span * step) / count);
  }, [min, span]);

  // The pointer only has to be closest to a period, not on a line: the crosshair snaps to the
  // nearest x, so a 2px stroke is never the hit target.
  const snap = (event: React.PointerEvent<SVGSVGElement> | React.MouseEvent<SVGSVGElement>) => {
    const bounds = event.currentTarget.getBoundingClientRect();
    const scale = WIDTH / bounds.width;
    const position = (event.clientX - bounds.left) * scale;
    const ratio = (position - PAD.left) / plotWidth;
    const index = Math.round(ratio * Math.max(labels.length - 1, 1));
    setActive(Math.min(Math.max(index, 0), labels.length - 1));
  };

  const activeLabel = active === null ? null : labels[active];

  return (
    <figure className="chart" ref={frame} style={{ margin: 0 }}>
      <ul className="legend">
        {series.map((one) => (
          <li key={one.name}>
            <span className="swatch" style={{ background: `var(${one.token})` }} aria-hidden="true" />
            {one.name}
          </li>
        ))}
        {thresholds.map((one) => (
          <li key={one.label}>
            <span
              aria-hidden="true"
              style={{
                width: 14,
                height: 0,
                borderTop: `2px dashed var(${one.token})`,
              }}
            />
            {one.label}
          </li>
        ))}
      </ul>

      <svg
        viewBox={`0 0 ${WIDTH} ${height}`}
        role="img"
        aria-label={caption}
        onPointerMove={snap}
        onPointerLeave={() => setActive(null)}
        onFocus={() => setActive(0)}
        onBlur={() => setActive(null)}
        tabIndex={0}
      >
        <defs>
          <clipPath id={clipId}>
            <rect x={PAD.left} y={PAD.top - 8} width={plotWidth} height={plotHeight + 8} />
          </clipPath>
        </defs>

        {/* Grid and axis are recessive: hairlines that locate a value without competing with it. */}
        {ticks.map((tick) => (
          <g key={tick}>
            <line
              x1={PAD.left}
              x2={PAD.left + plotWidth}
              y1={y(tick)}
              y2={y(tick)}
              stroke="var(--grid)"
              strokeWidth={1}
            />
            <text
              x={PAD.left - 8}
              y={y(tick)}
              textAnchor="end"
              dominantBaseline="middle"
              fill="var(--text-muted)"
              fontSize={11}
              style={{ fontVariantNumeric: "tabular-nums" }}
            >
              {series[0]?.format(tick) ?? tick.toFixed(0)}
            </text>
          </g>
        ))}

        <line
          x1={PAD.left}
          x2={PAD.left + plotWidth}
          y1={PAD.top + plotHeight}
          y2={PAD.top + plotHeight}
          stroke="var(--axis)"
          strokeWidth={1}
        />

        {labels.map((label, index) => (
          <text
            key={label}
            x={x(index)}
            y={height - 10}
            textAnchor="middle"
            fill={active === index ? "var(--text-primary)" : "var(--text-muted)"}
            fontSize={11}
          >
            {label}
          </text>
        ))}

        {/*
         * A threshold is a reference, not a series: dashed, labelled, never a solid stroke.
         *
         * Its label sits at the left, above the line, rather than in the right gutter. The right
         * gutter belongs to the series' direct labels, and the last data point is exactly where a
         * line tends to meet the threshold it is crossing — which is precisely when the two
         * labels would collide, and precisely the moment the reader most needs both.
         */}
        {thresholds.map((threshold) => (
          <g key={threshold.label}>
            <line
              x1={PAD.left}
              x2={PAD.left + plotWidth}
              y1={y(threshold.at)}
              y2={y(threshold.at)}
              stroke={`var(${threshold.token})`}
              strokeWidth={2}
              strokeDasharray="5 4"
            />
            {/*
             * The dashed line carries the colour; the label wears text ink. Status yellow is
             * 1.79:1 on the light surface — fine for a 2px rule the eye only has to locate, not
             * for 10px type anyone has to read.
             */}
            <text
              x={PAD.left + 4}
              y={y(threshold.at) - 5}
              fill="var(--text-secondary)"
              fontSize={10}
              fontWeight={600}
            >
              {threshold.label}
            </text>
          </g>
        ))}

        {active !== null && (
          <line
            x1={x(active)}
            x2={x(active)}
            y1={PAD.top - 8}
            y2={PAD.top + plotHeight}
            stroke="var(--axis)"
            strokeWidth={1}
          />
        )}

        <g clipPath={`url(#${clipId})`}>
          {series.map((one) => (
            <polyline
              key={one.name}
              points={one.values.map((value, index) => `${x(index)},${y(value)}`).join(" ")}
              fill="none"
              stroke={`var(${one.token})`}
              strokeWidth={2}
              strokeLinejoin="round"
              strokeLinecap="round"
            />
          ))}
        </g>

        {series.map((one) =>
          one.values.map((value, index) => (
            <circle
              key={`${one.name}-${index}`}
              cx={x(index)}
              cy={y(value)}
              r={active === index ? 5 : 4}
              fill={`var(${one.token})`}
              stroke="var(--surface-1)"
              strokeWidth={2}
            />
          )),
        )}

        {/* Direct labels on the last point only — never a number on every point. */}
        {series.map((one) => {
          const last = one.values.length - 1;
          const value = one.values[last];
          if (value === undefined || last < 0) {
            return null;
          }
          return (
            <text
              key={`${one.name}-label`}
              x={x(last) + 9}
              y={y(value)}
              dominantBaseline="middle"
              fill="var(--text-secondary)"
              fontSize={11}
              fontWeight={600}
              style={{ fontVariantNumeric: "tabular-nums" }}
            >
              {one.format(value)}
            </text>
          );
        })}
      </svg>

      {active !== null && activeLabel !== undefined && (
        <div
          className="tooltip"
          style={{
            left: `${(x(active) / WIDTH) * 100}%`,
            top: `${(PAD.top / height) * 100}%`,
          }}
        >
          <strong>{activeLabel}</strong>
          {series.map((one) => (
            <div className="tooltip-row" key={one.name}>
              <span>
                <span
                  aria-hidden="true"
                  style={{
                    display: "inline-block",
                    width: 10,
                    marginRight: 6,
                    borderTop: `2px solid var(${one.token})`,
                    verticalAlign: "middle",
                  }}
                />
                {one.name}
              </span>
              <span>
                <strong>{one.format(one.values[active] ?? 0)}</strong>
              </span>
            </div>
          ))}
        </div>
      )}

      <figcaption className="muted" style={{ marginTop: 6 }}>
        {caption}
      </figcaption>
    </figure>
  );
}

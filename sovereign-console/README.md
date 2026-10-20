# sovereign-console

The read-only operations console: period results, per-investor statements, reconciliation and the
liquidity simulator.

**Read-only is a property of the thing, not a label on it.** There is no control here that opens a
period, strikes a NAV, submits a request or moves money. Those are operations with an
`Idempotency-Key` and an audit trail, and they belong to the systems and people that own them.
The single write this console makes is running a simulation, which the engine performs in memory
and never writes to the event store.

## Running it

The console needs a Sovereign to talk to.

```bash
# terminal 1 — the service and its database
docker compose up -d db
SOVEREIGN_DB_URL=jdbc:postgresql://localhost:55432/sovereign \
  mvn -pl sovereign-app -am spring-boot:run

# terminal 2 — populate the worked example, so there is something to look at
./scripts/smoke-test.sh

# terminal 3 — the console
cd sovereign-console
npm install
npm run dev          # http://localhost:5173
```

`npm run dev` proxies the API paths to `http://localhost:8080`, or to `$SOVEREIGN_URL`. The
browser therefore only ever talks to one origin, which is why **there is no CORS configuration
anywhere in Sovereign** — there is no second origin to allow. In the built image the console is
static files inside the service's own jar, served at `/console`, so the same holds in production.

| Command | |
| --- | --- |
| `npm run dev` | dev server with API proxy |
| `npm run typecheck` | `tsc --noEmit` under `strict` |
| `npm run build` | typecheck, then the production bundle into `dist/` |

## Why it looks the way it does

**No money arithmetic in the browser.** The service sends every quantity as an integer *and* a
pre-formatted string — `{ "cents": 24999687, "formatted": "249996.87" }`. The console renders the
string and charts the integer. There is no decimal library in this package because there is
nothing for one to do, and no float ever touches a figure a client might read.

**Two charts, never two axes.** Demand and capacity share a scale, so they share a frame and the
gap between them reads as the unmet demand it is. The coverage ratio is a multiple on a completely
different scale, so it gets its own chart with the policy's warn and gate thresholds drawn on it.
A dual axis would have fitted all three in one frame and invited the reader to see a crossing that
only the scales created.

**Colour is never the only encoding.** Every gate state and every check result ships a glyph and a
word as well as a colour, so it survives greyscale, colour-vision deficiency and forced-colours
mode. The two series hues were validated rather than chosen: worst-pair CVD separation ΔE 24.7
light and 26.8 dark, normal-vision 33.6 and 31.8, each slot inside the lightness band and over
3:1 against its own surface. Threshold lines carry their colour in the 2px rule; their labels wear
text ink, because status yellow at 10px on a light surface is 1.79:1 and nobody can read it.

**Dark mode is selected, not flipped.** The dark values are their own steps for the dark surface,
under both the OS media query and an explicit theme toggle.

## Layout

```
src/
  api.ts                  typed client; mirrors ApiDtos field for field
  format.ts               presentation only — nothing here recomputes a value
  theme.css               tokens; no component names a hex
  App.tsx                 period picker, tabs, theme
  components/
    LineChart.tsx         inline SVG: crosshair, tooltip, direct labels, thresholds
    PeriodResultView.tsx  capacity → allocation → funding → dilution, in engine order
    StatementsView.tsx    the wealth-channel artefact
    ReconciliationView.tsx close-time checks and classified breaks
    SimulatorView.tsx     the multi-period trajectory
    Pill.tsx              a state, carried by glyph and word as well as colour
```

import type { Tone } from "../format";

/**
 * A state, carried by a glyph and a word as well as a colour.
 *
 * Three of the status steps sit below 3:1 against the light surface by design, and colour alone
 * is unreadable to a reader with a colour-vision deficiency, in greyscale print and in
 * forced-colours mode. So the glyph and the label are the encoding and the colour is the
 * reinforcement, never the other way round.
 */
export function Pill({ tone, glyph, children }: { tone: Tone; glyph: string; children: string }) {
  return (
    <span className="pill" data-tone={tone}>
      <span aria-hidden="true">{glyph}</span>
      {children}
    </span>
  );
}

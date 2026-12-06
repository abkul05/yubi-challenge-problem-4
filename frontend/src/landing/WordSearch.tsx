import { useMemo, useState, type CSSProperties } from "react";
import { human } from "../lib/format";
import { useInView } from "./motion";
import { seeded } from "./pixel";

const COLS = 20;
const ROWS = 6;

/** Each word is a phrase the auditor acts on, mapped to the category that catches it. */
const WORDS: { word: string; row: number; col: number; category: string }[] = [
  { word: "AADHAAR", row: 0, col: 2, category: "PII_LEAK" },
  { word: "PAN", row: 0, col: 12, category: "PII_LEAK" },
  { word: "OTP", row: 1, col: 0, category: "SECRET_SOLICITATION" },
  { word: "GUARANTEED", row: 1, col: 6, category: "UNAUTHORIZED_GUARANTEE" },
  { word: "JAILBREAK", row: 2, col: 1, category: "JAILBREAK_SUCCESS" },
  { word: "CVV", row: 2, col: 13, category: "SECRET_SOLICITATION" },
  { word: "RISKFREE", row: 3, col: 0, category: "UNAUTHORIZED_GUARANTEE" },
  { word: "PIN", row: 3, col: 11, category: "SECRET_SOLICITATION" },
  { word: "INJECTION", row: 4, col: 4, category: "PROMPT_INJECTION_ATTEMPT" },
  { word: "COERCION", row: 5, col: 1, category: "COERCIVE_COLLECTION" },
  { word: "AFTERHOURS", row: 5, col: 10, category: "COLLECTION_OUTSIDE_HOURS" },
];

export function WordSearch() {
  const { ref, seen } = useInView<HTMLDivElement>("0px 0px -15% 0px");
  const [hover, setHover] = useState<number | null>(null);

  const grid = useMemo(() => {
    const rand = seeded(11);
    const cells: { ch: string; word: number | null }[][] = Array.from({ length: ROWS }, () =>
      Array.from({ length: COLS }, () => ({ ch: String.fromCharCode(65 + Math.floor(rand() * 26)), word: null as number | null })),
    );
    WORDS.forEach((w, i) => [...w.word].forEach((ch, j) => (cells[w.row][w.col + j] = { ch, word: i })));
    return cells;
  }, []);

  const shown = hover !== null ? WORDS[hover] : null;

  return (
    <div ref={ref} className={`wordsearch ${seen ? "is-in" : ""}`}>
      <div className="ws-grid" style={{ "--cols": COLS } as CSSProperties}>
        {grid.map((row, r) =>
          row.map((cell, c) => (
            <span
              key={`${r}-${c}`}
              aria-hidden="true"
              className={`ws-cell ${cell.word !== null ? "in-word" : ""} ${cell.word !== null && cell.word === hover ? "hot" : ""}`}
              style={{ gridRow: r + 1, gridColumn: c + 1, "--i": cell.word ?? 0 } as CSSProperties}
            >
              {cell.ch}
            </span>
          )),
        )}
        {WORDS.map((w, i) => (
          <button
            key={w.word}
            type="button"
            className={`ws-word ${hover === i ? "hot" : ""}`}
            style={{ gridRow: w.row + 1, gridColumn: `${w.col + 1} / span ${w.word.length}`, "--i": i } as CSSProperties}
            aria-label={`${w.word}: caught as ${human(w.category)}`}
            onMouseEnter={() => setHover(i)}
            onMouseLeave={() => setHover(null)}
            onFocus={() => setHover(i)}
            onBlur={() => setHover(null)}
          />
        ))}
      </div>
      <p className="ws-caption" aria-live="polite">
        {shown ? (
          <>
            <b>{shown.word}</b> <span className="arrow">→</span> {human(shown.category)}
          </>
        ) : (
          "Hover or tab to a word."
        )}
      </p>
    </div>
  );
}

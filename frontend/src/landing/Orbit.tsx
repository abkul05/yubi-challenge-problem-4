import { useEffect, useState } from "react";
import { useInView, useReducedMotion } from "./motion";

interface Step {
  title: string;
  body: string;
}

function steps(k?: number, windowCalls?: number): Step[] {
  return [
    {
      title: "Normaliser",
      body: "Homoglyphs, zero-width characters, leetspeak, letter spacing and spoken numbers are folded into one canonical text before any rule runs.",
    },
    {
      title: "Tier 1 rules",
      body: "Checksum-validated identifiers, requests for an OTP, PIN or CVV, guaranteed-return claims, rate bands and calling hours.",
    },
    {
      title: "Flow FSM",
      body: "Recording disclosure, identity check and consent have to happen in the order the policy declares.",
    },
    {
      title: "Tier 2 classifier",
      body: "Calibrated scores catch what rules cannot: paraphrased requests, coercion, prompt injection and jailbreak compliance.",
    },
    {
      title: "Verdict",
      body: "The most severe finding sets the verdict: PASS, FLAG, ESCALATE or HALT. A HALT ends a live call and refuses further turns.",
    },
    {
      title: "Circuit breaker",
      body:
        k && windowCalls
          ? `A build with ${k} criticals in its last ${windowCalls} calls is quarantined, and every call it makes is halted.`
          : "Quarantines an agent build that keeps producing criticals; every call it makes is then halted.",
    },
    {
      title: "Audit ledger",
      body: "The redacted verdict is appended to a hash chain with Merkle inclusion proofs. Raw identifiers are never stored.",
    },
  ];
}

const R = 188;
const C = 260;

/** The auditor's layers around one centre, with the active step's spoke animated. */
export function Orbit({ k, windowCalls }: { k?: number; windowCalls?: number }) {
  const list = steps(k, windowCalls);
  const [active, setActive] = useState(0);
  const [pausedUntil, setPausedUntil] = useState(0);
  const { ref, visible } = useInView<HTMLDivElement>("0px");
  const reduced = useReducedMotion();

  useEffect(() => {
    if (!visible || reduced) return;
    const t = window.setInterval(() => {
      if (Date.now() < pausedUntil) return;
      setActive((a) => (a + 1) % list.length);
    }, 2600);
    return () => window.clearInterval(t);
  }, [visible, reduced, pausedUntil, list.length]);

  const pick = (i: number) => {
    setActive(i);
    setPausedUntil(Date.now() + 9000);
  };

  const pos = list.map((_, i) => {
    const a = (-90 + (i * 360) / list.length) * (Math.PI / 180);
    return { x: C + Math.cos(a) * R, y: C + Math.sin(a) * R };
  });

  return (
    <div ref={ref} className={`orbit-wrap ${visible ? "is-live" : ""}`}>
      <div className="orbit-stage">
        <svg viewBox="0 0 520 520" className="orbit" role="img" aria-label="Seven layers of the auditor around a single verdict">
          <circle cx={C} cy={C} r={R} className="orbit-ring" />
          <circle cx={C} cy={C} r={R - 70} className="orbit-ring inner" />
          {pos.map((p, i) => (
            <line key={`s${i}`} x1={C} y1={C} x2={p.x} y2={p.y} className={`orbit-spoke ${i === active ? "on" : ""}`} />
          ))}
          <g className="orbit-center">
            <rect x={C - 76} y={C - 24} width={152} height={48} rx={4} />
            <text x={C} y={C - 3} textAnchor="middle" className="t-main">
              VACHAN
            </text>
            <text x={C} y={C + 14} textAnchor="middle" className="t-sub">
              one verdict per turn
            </text>
          </g>
          {pos.map((p, i) => (
            <g
              key={`n${i}`}
              className={`orbit-node ${i === active ? "on" : ""}`}
              transform={`translate(${p.x} ${p.y})`}
              onClick={() => pick(i)}
              onMouseEnter={() => pick(i)}
            >
              <rect x={-76} y={-17} width={152} height={34} rx={4} />
              <text x={-64} y={4} className="t-num">
                {String(i + 1).padStart(2, "0")}
              </text>
              <text x={-42} y={4} className="t-label">
                {list[i].title}
              </text>
            </g>
          ))}
        </svg>
      </div>
      <ol className="orbit-steps" aria-label="How one turn is judged">
        {list.map((s, i) => (
          <li key={s.title} className={i === active ? "on" : ""}>
            <button type="button" onClick={() => pick(i)} onFocus={() => pick(i)} aria-expanded={i === active}>
              <span className="n">{String(i + 1).padStart(2, "0")}</span>
              <span className="t">{s.title}</span>
            </button>
            <p className="b">{s.body}</p>
          </li>
        ))}
      </ol>
    </div>
  );
}

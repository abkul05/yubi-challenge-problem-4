/** `home` is the landing page, `login` the demo sign-in; the other eight are console pages. */
export type Route = "home" | "login" | "overview" | "calls" | "agents" | "live" | "inspect" | "ledger" | "policy" | "benchmark";

export interface RouteInfo {
  id: Route;
  label: string;
  title: string;
  description: string;
}

export const NAV: { group: string; items: RouteInfo[] }[] = [
  {
    group: "Monitor",
    items: [
      { id: "overview", label: "Overview", title: "Overview", description: "Live traffic and verdicts across every agent build." },
      { id: "calls", label: "Calls", title: "Calls", description: "Every audited call, newest first. Open one for its full redacted trace." },
      { id: "agents", label: "Agents", title: "Agents", description: "Per-build circuit breakers. An open breaker forces every call from that build to HALT." },
    ],
  },
  {
    group: "Investigate",
    items: [
      { id: "live", label: "Live call", title: "Live call", description: "Stream a call turn by turn and watch the auditor decide after each turn." },
      { id: "inspect", label: "Inspector", title: "Inspector", description: "Run one utterance through every detector. Nothing is written to the ledger." },
      { id: "ledger", label: "Ledger", title: "Audit ledger", description: "Hash-chained, PII-free record of every verdict, with Merkle inclusion proofs." },
    ],
  },
  {
    group: "Configure",
    items: [
      { id: "policy", label: "Policy", title: "Policy", description: "Rules, bands and thresholds from policies.yaml — validated, then hot reloaded." },
      { id: "benchmark", label: "Benchmark", title: "Benchmark", description: "100k-call day replay and held-out adversarial results from the last run." },
    ],
  },
];

/** Console pages only, in sidebar order (keys 1–8). */
export const ROUTES: RouteInfo[] = NAV.flatMap((g) => g.items);

/** An empty or unknown hash is the landing page. */
export function readRoute(): Route {
  const h = window.location.hash.replace(/^#\/?/, "").split(/[?/]/)[0] as Route;
  if (h === "login") return "login";
  return ROUTES.some((r) => r.id === h) ? h : "home";
}

export const hashFor = (r: Route) => (r === "home" ? "#/" : `#/${r}`);

/** The sidebar group a console page belongs to ("Monitor", …). */
export const groupOf = (r: Route) => NAV.find((g) => g.items.some((i) => i.id === r))?.group;

export const go = (r: Route) => {
  window.location.hash = hashFor(r).slice(1);
};

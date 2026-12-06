import { useSyncExternalStore } from "react";

/*
 * Demo sign-in. It stores the name shown in the console, in this browser
 * only. It is NOT access control: the API is open (DESIGN.md §23), and the
 * console must never be the place where permissions are enforced.
 */

export interface Session {
  name: string;
  since: number;
}

const KEY = "vg.session";
const EVENT = "vg-session";

function raw(): string | null {
  try {
    return window.localStorage.getItem(KEY);
  } catch {
    return null;
  }
}

function parse(v: string | null): Session | null {
  if (!v) return null;
  try {
    const s = JSON.parse(v) as Partial<Session>;
    return typeof s.name === "string" && s.name.trim() && typeof s.since === "number" ? { name: s.name, since: s.since } : null;
  } catch {
    return null;
  }
}

let lastRaw = raw();
let last = parse(lastRaw);

function snapshot(): Session | null {
  const r = raw();
  if (r !== lastRaw) {
    lastRaw = r;
    last = parse(r);
  }
  return last;
}

function subscribe(cb: () => void): () => void {
  window.addEventListener("storage", cb);
  window.addEventListener(EVENT, cb);
  return () => {
    window.removeEventListener("storage", cb);
    window.removeEventListener(EVENT, cb);
  };
}

export function useSession(): Session | null {
  return useSyncExternalStore(subscribe, snapshot);
}

export function signIn(name: string): void {
  try {
    window.localStorage.setItem(KEY, JSON.stringify({ name: name.trim().slice(0, 40), since: Date.now() }));
  } catch {
    /* storage unavailable: the session lasts until reload */
  }
  window.dispatchEvent(new Event(EVENT));
}

export function signOut(): void {
  try {
    window.localStorage.removeItem(KEY);
  } catch {
    /* nothing stored */
  }
  window.dispatchEvent(new Event(EVENT));
}

export function initials(name: string): string {
  const parts = name.trim().split(/\s+/).filter(Boolean);
  return (parts.slice(0, 2).map((w) => w[0]?.toUpperCase() ?? "").join("") || "?").slice(0, 2);
}

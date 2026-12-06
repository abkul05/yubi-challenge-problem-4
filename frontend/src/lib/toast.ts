import { useEffect, useState } from "react";

export type ToastKind = "info" | "error";
export interface ToastMsg {
  id: number;
  text: string;
  kind: ToastKind;
  durationMs: number;
}

type Listener = (list: ToastMsg[]) => void;

const TOAST_TTL_MS = 2000;

let current: ToastMsg | null = null;
let activeTimer: number | null = null;
let listeners: Listener[] = [];
let seq = 0;

const emit = () => {
  const snapshot = current ? [current] : [];
  listeners.forEach((l) => l(snapshot));
};

function clearActiveTimer() {
  if (activeTimer !== null) {
    window.clearTimeout(activeTimer);
    activeTimer = null;
  }
}

export function dismissToast(id?: number) {
  if (id !== undefined && current?.id !== id) return;
  clearActiveTimer();
  current = null;
  emit();
}

/** Show a single non-stacking notification that auto-dismisses after 2 seconds. */
export function toast(text: string, kind: ToastKind = "info") {
  clearActiveTimer();
  const m: ToastMsg = { id: ++seq, text, kind, durationMs: TOAST_TTL_MS };
  current = m;
  emit();
  activeTimer = window.setTimeout(() => dismissToast(m.id), TOAST_TTL_MS);
}

export function useToasts(): ToastMsg[] {
  const [list, setList] = useState<ToastMsg[]>(() => (current ? [current] : []));
  useEffect(() => {
    listeners.push(setList);
    return () => {
      listeners = listeners.filter((l) => l !== setList);
    };
  }, []);
  return list;
}

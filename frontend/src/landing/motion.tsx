import { useEffect, useRef, useState, type CSSProperties, type ReactNode } from "react";

/** True when the user asked the OS for less motion. Live-updates if they change it. */
export function useReducedMotion(): boolean {
  const [reduced, setReduced] = useState(() => window.matchMedia("(prefers-reduced-motion: reduce)").matches);
  useEffect(() => {
    const mq = window.matchMedia("(prefers-reduced-motion: reduce)");
    const on = () => setReduced(mq.matches);
    mq.addEventListener("change", on);
    return () => mq.removeEventListener("change", on);
  }, []);
  return reduced;
}

export const prefersReducedMotion = () => window.matchMedia("(prefers-reduced-motion: reduce)").matches;

/**
 * Observe an element: `visible` follows the viewport, `seen` latches true the
 * first time it enters (used to start work only when a section is reached).
 */
export function useInView<T extends Element>(rootMargin = "0px 0px -10% 0px") {
  const ref = useRef<T | null>(null);
  const [visible, setVisible] = useState(false);
  const [seen, setSeen] = useState(false);
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    if (!("IntersectionObserver" in window)) {
      setVisible(true);
      setSeen(true);
      return;
    }
    const io = new IntersectionObserver(
      (entries) => {
        const on = entries.some((e) => e.isIntersecting);
        setVisible(on);
        if (on) setSeen(true);
      },
      { rootMargin, threshold: 0.08 },
    );
    io.observe(el);
    return () => io.disconnect();
  }, [rootMargin]);
  return { ref, visible, seen };
}

/** Fades and lifts its children in the first time they scroll into view. */
export function Reveal({ children, delay = 0, className = "", id }: { children: ReactNode; delay?: number; className?: string; id?: string }) {
  const { ref, seen } = useInView<HTMLDivElement>();
  return (
    <div ref={ref} id={id} className={`reveal ${seen ? "is-in" : ""} ${className}`} style={{ "--d": delay } as CSSProperties}>
      {children}
    </div>
  );
}

const NAV_OFFSET = 72;

/**
 * Smooth-scroll to a section without touching the hash (the hash is the
 * router). Live previews load as they come into view, so sections above the
 * target can grow mid-scroll; once scrolling stops we settle on the real spot.
 */
export function scrollToId(id: string): void {
  const el = document.getElementById(id);
  if (!el) return;
  const target = () => el.getBoundingClientRect().top + window.scrollY - NAV_OFFSET;
  const smooth = !prefersReducedMotion();
  window.scrollTo({ top: target(), behavior: smooth ? "smooth" : "auto" });
  if (!smooth) return;
  // `scrollend` is not in every browser yet; fall back to a timer.
  const hasEnd = (window as { onscrollend?: unknown }).onscrollend !== undefined;
  let tries = 0;
  let timer = 0;
  const settle = () => {
    window.clearTimeout(timer);
    const off = el.getBoundingClientRect().top - NAV_OFFSET;
    if (Math.abs(off) > 4 && tries++ < 3) {
      window.scrollTo({ top: target(), behavior: "smooth" });
      if (!hasEnd) timer = window.setTimeout(settle, 900);
    } else {
      window.removeEventListener("scrollend", settle);
    }
  };
  if (hasEnd) window.addEventListener("scrollend", settle);
  else timer = window.setTimeout(settle, 900);
}

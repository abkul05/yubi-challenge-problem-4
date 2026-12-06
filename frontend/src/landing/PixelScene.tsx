import { useEffect, useLayoutEffect, useRef, useState, type CSSProperties, type ReactNode } from "react";
import { useReducedMotion } from "./motion";
import { drawBand, drawFooterCard, drawGrassFringe, drawHero, LAYERS, type LaptopGeo, type LayerName, type Rect } from "./scenes";

/** Scroll factor per layer: far layers sink faster, so they appear to move less. */
const PARALLAX: Partial<Record<LayerName, number>> = { sky: 0.5, clouds: 0.42, far: 0.3, near: 0.12 };

interface Geo {
  W: number;
  H: number;
  px: number;
  screen?: Rect;
  laptop?: LaptopGeo;
}

/**
 * A procedurally drawn pixel-art backdrop. Layers are low-resolution canvases
 * scaled with `image-rendering: pixelated`; the hero variant parallaxes on
 * scroll, snapped to the pixel grid so the art stays crisp.
 */
export function PixelScene({ variant, className = "", children }: { variant: "hero" | "band"; className?: string; children?: ReactNode }) {
  const box = useRef<HTMLDivElement>(null);
  const canvases = useRef<Partial<Record<LayerName, HTMLCanvasElement | null>>>({});
  const layerEls = useRef<Partial<Record<LayerName, HTMLDivElement | null>>>({});
  const [geo, setGeo] = useState<Geo | null>(null);
  const reduced = useReducedMotion();

  useLayoutEffect(() => {
    const el = box.current;
    if (!el) return;
    let timer = 0;
    let last = "";
    const draw = () => {
      const { width, height } = el.getBoundingClientRect();
      if (width < 1 || height < 1) return;
      const mobile = width < 700;
      const px = mobile ? 3 : 4;
      const W = Math.ceil(width / px);
      const H = Math.ceil(height / px);
      const key = `${W}x${H}`;
      if (key === last) return;
      last = key;
      const scene = variant === "hero" ? drawHero(W, H, px, mobile) : drawBand(W, H, px, mobile);
      for (const name of LAYERS) {
        const c = canvases.current[name];
        const r = scene.layers[name];
        if (c && r) r.paint(c);
      }
      setGeo({ W, H, px, screen: scene.screen, laptop: scene.laptop });
    };
    draw();
    const ro = new ResizeObserver(() => {
      window.clearTimeout(timer);
      timer = window.setTimeout(draw, 120);
    });
    ro.observe(el);
    return () => {
      ro.disconnect();
      window.clearTimeout(timer);
    };
  }, [variant]);

  useEffect(() => {
    if (variant !== "hero" || reduced || !geo) return;
    let raf = 0;
    const apply = () => {
      raf = 0;
      const el = box.current;
      if (!el) return;
      const y = Math.max(0, window.scrollY);
      if (y > el.offsetHeight + 200) return;
      for (const [name, f] of Object.entries(PARALLAX) as [LayerName, number][]) {
        const layer = layerEls.current[name];
        // snap to whole art pixels so the scaled-up pixels never shimmer
        if (layer) layer.style.transform = `translate3d(0, ${Math.round((y * f) / geo.px) * geo.px}px, 0)`;
      }
      el.style.setProperty("--scroll", String(Math.min(1, y / Math.max(1, el.offsetHeight * 0.7))));
    };
    const on = () => {
      if (!raf) raf = requestAnimationFrame(apply);
    };
    apply();
    window.addEventListener("scroll", on, { passive: true });
    return () => {
      window.removeEventListener("scroll", on);
      if (raf) cancelAnimationFrame(raf);
    };
  }, [variant, reduced, geo]);

  const size = geo ? { width: geo.W * geo.px, height: geo.H * geo.px } : undefined;
  const present = variant === "hero" ? LAYERS : LAYERS.filter((l) => l !== "far");

  return (
    <div ref={box} className={`px-scene px-${variant} ${className}`}>
      <div className="px-layers" aria-hidden="true">
        {present.map((name) => (
          <div
            key={name}
            ref={(e) => {
              layerEls.current[name] = e;
            }}
            className={`px-layer px-${name}`}
          >
            <canvas
              ref={(e) => {
                canvases.current[name] = e;
              }}
              style={size}
            />
            {name === "near" && geo?.laptop && (
              <>
                <div
                  className="px-laptop-screen"
                  style={
                    {
                      left: geo.laptop.screen.x * geo.px,
                      top: geo.laptop.screen.y * geo.px,
                      width: geo.laptop.screen.w * geo.px,
                      height: geo.laptop.screen.h * geo.px,
                      "--px": `${geo.px}px`,
                    } as CSSProperties
                  }
                >
                  <div className="px-scanline" />
                  <div className="px-scr-top">
                    <span className="px-led" />
                    <span className="px-scr-title" />
                    <span className="px-cursor" />
                  </div>
                  <div className="px-scr-body">
                    <div className="px-wave">
                      {[0, 1, 2, 3, 4].map((i) => (
                        <i key={i} style={{ "--i": i } as CSSProperties} />
                      ))}
                    </div>
                    <div className="px-audit-rows">
                      {[0, 1, 2].map((i) => (
                        <div key={i} className="px-audit-row" style={{ "--r": i } as CSSProperties}>
                          <span className="px-r-dot" />
                          <span className="px-r-bar" />
                        </div>
                      ))}
                    </div>
                  </div>
                </div>
                <div
                  className="px-laptop-deck"
                  style={
                    {
                      left: geo.laptop.deck.x * geo.px,
                      top: geo.laptop.deck.y * geo.px,
                      width: geo.laptop.deck.w * geo.px,
                      height: geo.laptop.deck.h * geo.px,
                      "--px": `${geo.px}px`,
                    } as CSSProperties
                  }
                >
                  <span className="px-key px-key-a" />
                  <span className="px-key px-key-b" />
                  <span className="px-chassis-led" />
                </div>
                <div
                  className="px-signals"
                  style={
                    {
                      left: (geo.laptop.lid.x + geo.laptop.lid.w - 6) * geo.px,
                      top: (geo.laptop.lid.y - 6) * geo.px,
                      "--px": `${geo.px}px`,
                    } as CSSProperties
                  }
                >
                  {[0, 1, 2].map((i) => (
                    <span key={i} className="px-sig" style={{ "--s": i } as CSSProperties} />
                  ))}
                </div>
              </>
            )}
          </div>
        ))}
      </div>
      {children}
    </div>
  );
}

/** Single-layer responsive pixel-art canvas (sunflower card or bottom grass fringe). */
export function PixelGraphic({ kind, px = 4, className = "" }: { kind: "footerCard" | "grassFringe"; px?: number; className?: string }) {
  const box = useRef<HTMLDivElement>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const [size, setSize] = useState<{ width: number; height: number } | undefined>(undefined);

  useLayoutEffect(() => {
    const el = box.current;
    if (!el) return;
    let timer = 0;
    let last = "";
    const draw = () => {
      const { width, height } = el.getBoundingClientRect();
      if (width < 1 || height < 1) return;
      const step = width < 700 ? Math.max(3, px - 1) : px;
      const W = Math.ceil(width / step);
      const H = Math.ceil(height / step);
      const key = `${W}x${H}`;
      if (key === last) return;
      last = key;
      const raster = kind === "footerCard" ? drawFooterCard(W, H) : drawGrassFringe(W, H);
      if (canvas.current) raster.paint(canvas.current);
      setSize({ width: W * step, height: H * step });
    };
    draw();
    const ro = new ResizeObserver(() => {
      window.clearTimeout(timer);
      timer = window.setTimeout(draw, 120);
    });
    ro.observe(el);
    return () => {
      ro.disconnect();
      window.clearTimeout(timer);
    };
  }, [kind, px]);

  return (
    <div ref={box} className={`px-graphic ${className}`} aria-hidden="true">
      <canvas ref={canvas} style={size} />
    </div>
  );
}

/**
 * 12×12 pixel icons drawn from text bitmaps.
 * `#` ink · `b` accent · `l` light accent · `w` white · `.` transparent
 */
const ICONS = {
  lens: [
    "............",
    "...####.....",
    "..#llll#....",
    ".#lwwlll#...",
    ".#lwllll#...",
    ".#llllll#...",
    ".#llllll#...",
    "..#llll#....",
    "...####b#...",
    ".......#bb#.",
    "........#bb#",
    ".........##.",
  ],
  phone: [
    "...######...",
    "..#bbbbbb#..",
    "..#b####b#..",
    "..#b#ll#b#..",
    "..#b#lw#b#..",
    "..#b#ll#b#..",
    "..#b#wl#b#..",
    "..#b#ll#b#..",
    "..#b####b#..",
    "..#bb##bb#..",
    "..#bbbbbb#..",
    "...######...",
  ],
  chain: [
    "#####.......",
    "#lll#.......",
    "#lbl#.......",
    "#####.......",
    "..#.........",
    "..#.#####...",
    "..###lll#...",
    "....#lbl#...",
    "....#####...",
    "......#.....",
    "......#####.",
    "......#lbl#.",
  ],
  file: [
    ".#######....",
    ".#lllll##...",
    ".#lllll#l#..",
    ".#lllll####.",
    ".#l####lll#.",
    ".#llllllll#.",
    ".#l######l#.",
    ".#llllllll#.",
    ".#l#####ll#.",
    ".#llllllll#.",
    ".#lbbbbbbl#.",
    ".##########.",
  ],
} as const;

export type PixelIconName = keyof typeof ICONS;

const FILL: Record<string, string> = { "#": "var(--ink-1)", b: "var(--accent)", l: "#d9e6f6", w: "#ffffff" };

export function PixelIcon({ name, size = 40 }: { name: PixelIconName; size?: number }) {
  const rows = ICONS[name];
  return (
    <svg width={size} height={size} viewBox="0 0 12 12" shapeRendering="crispEdges" aria-hidden="true">
      {rows.flatMap((row, y) =>
        [...row].map((ch, x) => (FILL[ch] ? <rect key={`${x}-${y}`} x={x} y={y} width={1} height={1} fill={FILL[ch]} /> : null)),
      )}
    </svg>
  );
}

// A handful of 16 px line icons. Decorative unless given a title.

import type { SVGProps } from "react";

type P = SVGProps<SVGSVGElement> & { size?: number };

function Svg({ size = 14, children, ...rest }: P) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 16 16"
      fill="none"
      stroke="currentColor"
      strokeWidth={1.5}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      focusable="false"
      {...rest}
    >
      {children}
    </svg>
  );
}

export const IconCopy = (p: P) => (
  <Svg {...p}>
    <rect x="5.5" y="5.5" width="8" height="8" rx="1.5" />
    <path d="M10.5 3.5v-.5a1 1 0 0 0-1-1h-6a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h.5" />
  </Svg>
);

export const IconCheck = (p: P) => (
  <Svg {...p}>
    <path d="M3 8.5l3 3 7-7" />
  </Svg>
);

export const IconSearch = (p: P) => (
  <Svg {...p}>
    <circle cx="7" cy="7" r="4.5" />
    <path d="M10.5 10.5L14 14" />
  </Svg>
);

export const IconClose = (p: P) => (
  <Svg {...p}>
    <path d="M4 4l8 8M12 4l-8 8" />
  </Svg>
);

export const IconAlert = (p: P) => (
  <Svg {...p}>
    <circle cx="8" cy="8" r="6" />
    <path d="M8 4.8v3.6M8 10.9v.1" />
  </Svg>
);

export const IconInbox = (p: P) => (
  <Svg {...p}>
    <path d="M2.5 9.5l1.6-5.2a1 1 0 0 1 1-.8h5.8a1 1 0 0 1 1 .8l1.6 5.2v3a1 1 0 0 1-1 1h-9a1 1 0 0 1-1-1z" />
    <path d="M2.5 9.5h3l1 1.5h3l1-1.5h3" />
  </Svg>
);

export const IconOffline = (p: P) => (
  <Svg {...p}>
    <path d="M2 2l12 12" />
    <path d="M5.2 8.6a4 4 0 0 1 3.3-1.1M2.7 6.1A7.5 7.5 0 0 1 6 4.6M10.8 7.4a4 4 0 0 1 .5.4M13.3 6.1a7.5 7.5 0 0 0-4.1-1.9" />
    <circle cx="8" cy="12" r="0.6" fill="currentColor" />
  </Svg>
);

export const IconArrowRight = (p: P) => (
  <Svg {...p}>
    <path d="M3 8h10M9 4l4 4-4 4" />
  </Svg>
);

export const IconPlay = (p: P) => (
  <Svg {...p}>
    <path d="M5 3.5v9l7-4.5z" fill="currentColor" stroke="none" />
  </Svg>
);

export const IconPause = (p: P) => (
  <Svg {...p}>
    <path d="M5.5 3.5v9M10.5 3.5v9" strokeWidth={2} />
  </Svg>
);

export const IconStep = (p: P) => (
  <Svg {...p}>
    <path d="M4 3.5v9l6-4.5z" fill="currentColor" stroke="none" />
    <path d="M12 3.5v9" strokeWidth={1.8} />
  </Svg>
);

export const IconReset = (p: P) => (
  <Svg {...p}>
    <path d="M3 8a5 5 0 1 0 1.5-3.5" />
    <path d="M3 2.5V5h2.5" />
  </Svg>
);

// ---- navigation and account icons ----------------------------------------

export const IconGrid = (p: P) => (
  <Svg {...p}>
    <rect x="2" y="2" width="5" height="5" rx="1.2" />
    <rect x="9" y="2" width="5" height="5" rx="1.2" />
    <rect x="2" y="9" width="5" height="5" rx="1.2" />
    <rect x="9" y="9" width="5" height="5" rx="1.2" />
  </Svg>
);

export const IconRows = (p: P) => (
  <Svg {...p}>
    <path d="M5.5 4h8M5.5 8h8M5.5 12h8" />
    <path d="M2.5 4h.01M2.5 8h.01M2.5 12h.01" strokeWidth={2} />
  </Svg>
);

export const IconShield = (p: P) => (
  <Svg {...p}>
    <path d="M8 1.75 13 3.5v4c0 3.1-2.1 5.5-5 6.75C5.1 13 3 10.6 3 7.5v-4L8 1.75Z" />
    <path d="m5.75 8 1.5 1.5 3-3" />
  </Svg>
);

export const IconWave = (p: P) => (
  <Svg {...p}>
    <path d="M2 8h.5M4.75 5.5v5M7.75 2.75v10.5M10.75 5v6M13.75 7v2" />
  </Svg>
);

export const IconScan = (p: P) => (
  <Svg {...p}>
    <circle cx="7" cy="7" r="4.25" />
    <path d="m10.25 10.25 3.5 3.5M5.25 7h3.5" />
  </Svg>
);

export const IconChain = (p: P) => (
  <Svg {...p}>
    <path d="M6.5 9.5 9.5 6.5" />
    <path d="M7 4.5 8.5 3a2.5 2.5 0 0 1 3.5 3.5L10.5 8" />
    <path d="M9 11.5 7.5 13A2.5 2.5 0 0 1 4 9.5L5.5 8" />
  </Svg>
);

export const IconFile = (p: P) => (
  <Svg {...p}>
    <path d="M9.5 1.75H4.25a1 1 0 0 0-1 1v10.5a1 1 0 0 0 1 1h7.5a1 1 0 0 0 1-1V4.75l-3.25-3Z" />
    <path d="M9.5 1.75v3h3.25M5.5 8.25h5M5.5 11h3.5" />
  </Svg>
);

export const IconBars = (p: P) => (
  <Svg {...p}>
    <path d="M2.5 13.5h11M4.5 11V8M8 11V4.5M11.5 11V6.5" />
  </Svg>
);

export const IconChevronLeft = (p: P) => (
  <Svg {...p}>
    <path d="m10 3.5-4.5 4.5 4.5 4.5" />
  </Svg>
);

export const IconChevronDown = (p: P) => (
  <Svg {...p}>
    <path d="m4 6 4 4 4-4" />
  </Svg>
);

export const IconLogout = (p: P) => (
  <Svg {...p}>
    <path d="M6 13.5H3.5a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1H6" />
    <path d="M10.5 11 13.5 8l-3-3M13.5 8H6" />
  </Svg>
);

export const IconGlobe = (p: P) => (
  <Svg {...p}>
    <circle cx="8" cy="8" r="6" />
    <path d="M2 8h12M8 2c1.7 1.7 2.5 3.7 2.5 6S9.7 12.3 8 14C6.3 12.3 5.5 10.3 5.5 8S6.3 3.7 8 2Z" />
  </Svg>
);

export function BrandMark({ size = 19 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" aria-hidden="true" focusable="false">
      <path
        d="M12 2.25 19.75 5.6v5.95c0 4.65-3.25 8.15-7.75 9.7-4.5-1.55-7.75-5.05-7.75-9.7V5.6L12 2.25Z"
        stroke="#fffefb"
        strokeWidth="1.55"
        fill="none"
        strokeLinejoin="round"
      />
      <path d="M9.1 7.6v1.6M12 6.3v3.3M14.9 7.6v1.6" stroke="#fffefb" strokeWidth="1.5" strokeLinecap="round" />
      <path d="M7.75 10.6 12 17.1l4.25-6.5" stroke="#fffefb" strokeWidth="2.1" fill="none" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

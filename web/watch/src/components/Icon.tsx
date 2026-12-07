import type { ReactNode } from "react";

const S = { fill: "none", stroke: "currentColor", strokeLinecap: "round" as const, strokeLinejoin: "round" as const };

const ICONS: Record<string, ReactNode> = {
  play: <path d="M8 5.3v13.4a1 1 0 0 0 1.52.85l10.9-6.7a1 1 0 0 0 0-1.7L9.52 4.45A1 1 0 0 0 8 5.3z" />,
  pause: (
    <>
      <rect x="5.5" y="4.5" width="5" height="15" rx="1.4" />
      <rect x="13.5" y="4.5" width="5" height="15" rx="1.4" />
    </>
  ),
  backward: (
    <path d="M11.6 6.4v11.2a.8.8 0 0 1-1.26.66l-8-5.6a.8.8 0 0 1 0-1.32l8-5.6a.8.8 0 0 1 1.26.66zm10.4 0v11.2a.8.8 0 0 1-1.26.66l-8-5.6a.8.8 0 0 1 0-1.32l8-5.6A.8.8 0 0 1 22 6.4z" />
  ),
  forward: (
    <path d="M12.4 6.4v11.2a.8.8 0 0 0 1.26.66l8-5.6a.8.8 0 0 0 0-1.32l-8-5.6a.8.8 0 0 0-1.26.66zM2 6.4v11.2a.8.8 0 0 0 1.26.66l8-5.6a.8.8 0 0 0 0-1.32l-8-5.6A.8.8 0 0 0 2 6.4z" />
  ),
  list: (
    <>
      <circle cx="4.6" cy="6.5" r="1.7" />
      <circle cx="4.6" cy="12" r="1.7" />
      <circle cx="4.6" cy="17.5" r="1.7" />
      <rect x="8.6" y="5.4" width="12.6" height="2.2" rx="1.1" />
      <rect x="8.6" y="10.9" width="12.6" height="2.2" rx="1.1" />
      <rect x="8.6" y="16.4" width="12.6" height="2.2" rx="1.1" />
    </>
  ),
  repeat: (
    <g {...S} strokeWidth="2.3">
      <path d="M4 11.2V9.8A3.8 3.8 0 0 1 7.8 6H18" />
      <path d="M15.2 3 18.4 6l-3.2 3" />
      <path d="M20 12.8v1.4a3.8 3.8 0 0 1-3.8 3.8H6" />
      <path d="M8.8 15 5.6 18l3.2 3" />
    </g>
  ),
  repeat1: (
    <g {...S} strokeWidth="2.3">
      <path d="M4 11.2V9.8A3.8 3.8 0 0 1 7.8 6H18" />
      <path d="M15.2 3 18.4 6l-3.2 3" />
      <path d="M20 12.8v1.4a3.8 3.8 0 0 1-3.8 3.8H6" />
      <path d="M8.8 15 5.6 18l3.2 3" />
      <path d="M11 10.8l1.5-.9v4.6" strokeWidth="1.9" />
    </g>
  ),
  shuffle: (
    <g {...S} strokeWidth="2.3">
      <path d="M3 7h2.8c1.6 0 3 .8 3.9 2.1l4.1 5.8c.9 1.3 2.3 2.1 3.9 2.1H20" />
      <path d="M3 17h2.8c1.6 0 3-.8 3.9-2.1l.5-.7" />
      <path d="M13.6 9.6l.2-.5c.9-1.3 2.3-2.1 3.9-2.1H20" />
      <path d="M17.6 4.2 20.4 7l-2.8 2.8" />
      <path d="M17.6 14.2l2.8 2.8-2.8 2.8" />
    </g>
  ),
  chevronLeft: <path {...S} strokeWidth="2.8" d="M14.6 5.2 7.8 12l6.8 6.8" />,
  chevronRight: <path {...S} strokeWidth="2.8" d="M9.4 5.2 16.2 12l-6.8 6.8" />,
  heart: (
    <path {...S} strokeWidth="2.1" d="M12 20s-7.6-4.5-7.6-10.2a4.3 4.3 0 0 1 7.6-2.7 4.3 4.3 0 0 1 7.6 2.7C19.6 15.5 12 20 12 20z" />
  ),
  heartFill: <path d="M12 20.6s-8.4-4.9-8.4-11A5 5 0 0 1 12 6.2a5 5 0 0 1 8.4 3.4c0 6.1-8.4 11-8.4 11z" />,
  ellipsis: (
    <>
      <circle cx="5" cy="12" r="2" />
      <circle cx="12" cy="12" r="2" />
      <circle cx="19" cy="12" r="2" />
    </>
  ),
  output: (
    <>
      <path {...S} strokeWidth="2.1" d="M6.6 17h-1A2.6 2.6 0 0 1 3 14.4V6.6A2.6 2.6 0 0 1 5.6 4h12.8A2.6 2.6 0 0 1 21 6.6v7.8a2.6 2.6 0 0 1-2.6 2.6h-1" />
      <path d="M12 13.8l4.9 6a.5.5 0 0 1-.4.8h-9a.5.5 0 0 1-.4-.8z" />
    </>
  ),
  moon: <path d="M19.7 14.4A8 8 0 0 1 9.6 4.3a.7.7 0 0 0-.9-.9A9.3 9.3 0 1 0 20.6 15.3a.7.7 0 0 0-.9-.9z" />,
  note: (
    <path d="M9 17.6V6.5a1.1 1.1 0 0 1 .87-1.08l8-1.7A1.1 1.1 0 0 1 19.2 4.8v10.8a3 3 0 1 1-2-2.83V8L11 9.3v8.3a3 3 0 1 1-2-2.83z" />
  ),
  library: (
    <g {...S} strokeWidth="2.1">
      <rect x="3.5" y="8.5" width="17" height="12" rx="3.2" />
      <path d="M6.5 5.2h11M9 2.4h6" />
    </g>
  ),
  radio: (
    <>
      <circle cx="12" cy="12" r="2.3" />
      <g {...S} strokeWidth="2.1">
        <path d="M8 8a5.7 5.7 0 0 0 0 8M16 8a5.7 5.7 0 0 1 0 8" />
        <path d="M5 5a9.9 9.9 0 0 0 0 14M19 5a9.9 9.9 0 0 1 0 14" />
      </g>
    </>
  ),
  search: (
    <g {...S} strokeWidth="2.5">
      <circle cx="10.5" cy="10.5" r="6.2" />
      <path d="M15.4 15.4 20.2 20.2" />
    </g>
  ),
  gear: (
    <g fill="none" stroke="currentColor">
      <circle cx="12" cy="12" r="7.6" strokeWidth="3.2" strokeDasharray="3.3 2.67" />
      <circle cx="12" cy="12" r="4.9" strokeWidth="2.2" />
    </g>
  ),
  download: <path {...S} strokeWidth="2.3" d="M12 4v11M7.4 10.6 12 15.2l4.6-4.6M5 19.6h14" />,
  check: <path {...S} strokeWidth="2.8" d="M5 12.6 10 17.6 19.2 7" />,
  lyrics: (
    <g {...S} strokeWidth="2.1">
      <path d="M5.6 4h12.8A2.6 2.6 0 0 1 21 6.6v7.8a2.6 2.6 0 0 1-2.6 2.6H11l-4.4 3.4V17h-1A2.6 2.6 0 0 1 3 14.4V6.6A2.6 2.6 0 0 1 5.6 4z" />
      <path d="M7.6 9h8.8M7.6 12.4h5.6" />
    </g>
  ),
  speaker: (
    <>
      <path d="M4 9.4h2.8l4.3-3.6a.7.7 0 0 1 1.15.54v11.32a.7.7 0 0 1-1.15.54L6.8 14.6H4a1 1 0 0 1-1-1v-3.2a1 1 0 0 1 1-1z" />
      <path {...S} strokeWidth="2" d="M15.6 9a4.3 4.3 0 0 1 0 6M18.2 6.4a8 8 0 0 1 0 11.2" />
    </>
  ),
  speakerOff: (
    <>
      <path d="M4 9.4h2.8l4.3-3.6a.7.7 0 0 1 1.15.54v11.32a.7.7 0 0 1-1.15.54L6.8 14.6H4a1 1 0 0 1-1-1v-3.2a1 1 0 0 1 1-1z" />
      <path {...S} strokeWidth="2.1" d="M16 9.5l5 5M21 9.5l-5 5" />
    </>
  ),
  person: (
    <>
      <circle cx="12" cy="8" r="3.9" />
      <path d="M4.4 20a7.6 7.6 0 0 1 15.2 0 .6.6 0 0 1-.6.6H5a.6.6 0 0 1-.6-.6z" />
    </>
  ),
  album: (
    <>
      <rect {...S} strokeWidth="2.1" x="3.8" y="3.8" width="16.4" height="16.4" rx="4.2" />
      <circle {...S} strokeWidth="2" cx="12" cy="12" r="3.6" />
      <circle cx="12" cy="12" r="1.1" />
    </>
  ),
  clock: (
    <g {...S} strokeWidth="2.1">
      <circle cx="12" cy="12" r="8.4" />
      <path d="M12 7.4V12l3.1 2" />
    </g>
  ),
  xmark: <path {...S} strokeWidth="2.6" d="M6.2 6.2l11.6 11.6M17.8 6.2 6.2 17.8" />,
  watch: (
    <g {...S} strokeWidth="2.1">
      <rect x="6.6" y="6.4" width="10.8" height="11.2" rx="3.2" />
      <path d="M9 6.2 9.6 3h4.8l.6 3.2M9 17.8l.6 3.2h4.8l.6-3.2" />
    </g>
  ),
  arrowRight: <path {...S} strokeWidth="2.6" d="M4.5 12h14M12.8 6.2 18.6 12l-5.8 5.8" />,
  sequence: <path {...S} strokeWidth="2.3" d="M4.5 7H19M14.5 3L19 7l-4.5 4M4.5 17H19M14.5 13L19 17l-4.5 4" />,
  minus: <path {...S} strokeWidth="2.8" d="M6 12h12" />,
  plus: <path {...S} strokeWidth="2.8" d="M12 6v12M6 12h12" />,
  waveform: (
    <>
      <rect x="2.4" y="9" width="2.4" height="6" rx="1.2" />
      <rect x="6.6" y="5.5" width="2.4" height="13" rx="1.2" />
      <rect x="10.8" y="2.5" width="2.4" height="19" rx="1.2" />
      <rect x="15" y="6.5" width="2.4" height="11" rx="1.2" />
      <rect x="19.2" y="9.5" width="2.4" height="5" rx="1.2" />
    </>
  ),
  tap: (
    <>
      <circle cx="12" cy="12" r="3.4" />
      <circle cx="12" cy="12" r="6.8" fill="none" stroke="currentColor" strokeWidth="1.9" />
      <circle cx="12" cy="12" r="10.2" fill="none" stroke="currentColor" strokeWidth="1.5" opacity="0.5" />
    </>
  ),
  bell: <path d="M12 3.2A5.6 5.6 0 0 0 6.4 8.8v3.3L4.9 15a.9.9 0 0 0 .8 1.3h12.6a.9.9 0 0 0 .8-1.3l-1.5-2.9V8.8A5.6 5.6 0 0 0 12 3.2zM9.7 17.8a2.4 2.4 0 0 0 4.6 0z" />,
  bellSlash: (
    <>
      <path d="M12 3.2A5.6 5.6 0 0 0 6.4 8.8v3.3L4.9 15a.9.9 0 0 0 .8 1.3h12.6a.9.9 0 0 0 .8-1.3l-1.5-2.9V8.8A5.6 5.6 0 0 0 12 3.2zM9.7 17.8a2.4 2.4 0 0 0 4.6 0z" opacity="0.55" />
      <path {...S} strokeWidth="2.3" d="M4.2 3.8l15.6 16.4" />
    </>
  ),
  theater: (
    <path
      fillRule="evenodd"
      d="M5 4.6h14V12a7 7 0 0 1-14 0zm2.7 4.1a1.4 1.4 0 1 0 2.8 0 1.4 1.4 0 1 0-2.8 0zm5.8 0a1.4 1.4 0 1 0 2.8 0 1.4 1.4 0 1 0-2.8 0zM9 13.1a3.2 3.2 0 0 0 6 0z"
    />
  ),
  flashlight: <path d="M8 3.4h8v3.2l-1.8 3V19a1.6 1.6 0 0 1-1.6 1.6h-1.2A1.6 1.6 0 0 1 9.8 19V9.6L8 6.6z" />,
  drop: <path d="M12 2.8c3.1 4 5.8 7.2 5.8 10.6a5.8 5.8 0 0 1-11.6 0C6.2 10 8.9 6.8 12 2.8z" />,
  battery: (
    <>
      <rect {...S} strokeWidth="1.8" x="2.4" y="7.6" width="17.4" height="8.8" rx="2.8" />
      <rect x="4.4" y="9.6" width="11" height="4.8" rx="1.3" />
      <path {...S} strokeWidth="2" d="M21.6 10.8v2.4" />
    </>
  ),
  bolt: <path d="M13.6 2.6 5.4 13.2a.6.6 0 0 0 .5 1h4.9l-1.3 6.9a.5.5 0 0 0 .9.4l8.2-10.6a.6.6 0 0 0-.5-1h-4.9l1.3-6.9a.5.5 0 0 0-.9-.4z" />,
  folder: (
    <path {...S} strokeWidth="2.1" d="M3.2 7.4A2.6 2.6 0 0 1 5.8 4.8h3.5c.8 0 1.5.35 2 1l.9 1.2h5.9a2.6 2.6 0 0 1 2.6 2.6v7.1a2.6 2.6 0 0 1-2.6 2.6H5.8a2.6 2.6 0 0 1-2.6-2.6z" />
  ),
  sparkle: (
    <path d="M12 2.6l1.9 5.1a3 3 0 0 0 1.8 1.8l5.1 1.9-5.1 1.9a3 3 0 0 0-1.8 1.8L12 20.2l-1.9-5.1a3 3 0 0 0-1.8-1.8L3.2 11.4l5.1-1.9a3 3 0 0 0 1.8-1.8z" />
  ),
  sliders: (
    <g {...S} strokeWidth="2.2">
      <path d="M5 4.5v4M5 12.5v7M12 4.5v8M12 16.5v3M19 4.5v2M19 10.5v9" />
      <circle cx="5" cy="10.5" r="2" />
      <circle cx="12" cy="14.5" r="2" />
      <circle cx="19" cy="8.5" r="2" />
    </g>
  ),
  exchange: (
    <g {...S} strokeWidth="2.2">
      <path d="M4 8.4h13M13.4 4.6 17.4 8.4l-4 3.8" />
      <path d="M20 15.6H7M10.6 11.8 6.6 15.6l4 3.8" />
    </g>
  ),
  wifi: (
    <g {...S} strokeWidth="2.1">
      <path d="M2.9 9.2a13 13 0 0 1 18.2 0" />
      <path d="M6.3 12.7a8.2 8.2 0 0 1 11.4 0" />
      <path d="M9.6 16.1a3.6 3.6 0 0 1 4.8 0" />
      <circle cx="12" cy="19.4" r="1.5" fill="currentColor" stroke="none" />
    </g>
  ),
  help: (
    <>
      <circle {...S} strokeWidth="2.1" cx="12" cy="12" r="8.6" />
      <path {...S} strokeWidth="2.1" d="M9.6 9.4a2.5 2.5 0 1 1 3.7 2.2c-.8.5-1.3 1-1.3 2" />
      <circle cx="12" cy="17.1" r="1.25" />
    </>
  ),
  pencil: (
    <path d="M4.4 19.6l.9-4 10.2-10.2a2.1 2.1 0 0 1 3 3L8.3 18.6z" />
  ),
  eye: (
    <>
      <path {...S} strokeWidth="2.1" d="M2.4 12S5.9 6.2 12 6.2 21.6 12 21.6 12 18.1 17.8 12 17.8 2.4 12 2.4 12z" />
      <circle cx="12" cy="12" r="2.9" />
    </>
  ),
  upload: (
    <g {...S} strokeWidth="2.2">
      <path d="M12 16.2V4.4M8.1 8.3 12 4.4l3.9 3.9" />
      <path d="M4.4 15.2v2.6a2.4 2.4 0 0 0 2.4 2.4h10.4a2.4 2.4 0 0 0 2.4-2.4v-2.6" />
    </g>
  ),
  music: (
    <path d="M9 17.6V6.5a1.1 1.1 0 0 1 .87-1.08l8-1.7A1.1 1.1 0 0 1 19.2 4.8v10.8a3 3 0 1 1-2-2.83V8L11 9.3v8.3a3 3 0 1 1-2-2.83z" />
  ),
  trash: (
    <g {...S} strokeWidth="2.1">
      <path d="M4.6 7.2h14.8M9.4 7.2V5a1.4 1.4 0 0 1 1.4-1.4h2.4A1.4 1.4 0 0 1 14.6 5v2.2" />
      <path d="M6.6 7.2l.9 11.2a2 2 0 0 0 2 1.9h5a2 2 0 0 0 2-1.9l.9-11.2" />
      <path d="M10.4 11v5.6M13.6 11v5.6" />
    </g>
  ),
  headphones: (
    <>
      <path {...S} strokeWidth="2.1" d="M4.6 15.4v-3.2a7.4 7.4 0 0 1 14.8 0v3.2" />
      <rect x="3.4" y="13.2" width="4.6" height="7.2" rx="2" />
      <rect x="16" y="13.2" width="4.6" height="7.2" rx="2" />
    </>
  ),
};

export type IconName = keyof typeof ICONS;

export function Icon({ name, size = 18, className }: { name: string; size?: number; className?: string }) {
  return (
    <svg className={className} width={size} height={size} viewBox="0 0 24 24" fill="currentColor" aria-hidden="true" style={{ flex: "none" }}>
      {ICONS[name]}
    </svg>
  );
}

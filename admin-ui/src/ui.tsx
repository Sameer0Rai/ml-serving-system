// Small presentational pieces shared by the three pages. Deliberately
// dumb: no data fetching, no state.

import type { ReactNode } from "react";

export type Tone = "neutral" | "ok" | "warn" | "err" | "accent";

const toneClass: Record<Tone, string> = {
  neutral: "",
  ok: "pill--ok",
  warn: "pill--warn",
  err: "pill--err",
  accent: "pill--accent",
};

export function Pill({
  tone = "neutral",
  dot = false,
  children,
}: {
  tone?: Tone;
  dot?: boolean;
  children: ReactNode;
}) {
  return (
    <span className={`pill ${toneClass[tone]}`}>
      {dot && <span className="dot" />}
      {children}
    </span>
  );
}

/** free/pro today; anything else falls back to neutral rather than guessing. */
export function TierPill({ tier }: { tier: string }) {
  return <Pill tone={tier === "pro" ? "accent" : "neutral"}>{tier}</Pill>;
}

export function StatusPill({ status }: { status: string }) {
  const tone: Tone =
    status === "active" ? "ok" : status === "shadow" ? "warn" : "neutral";
  return <Pill tone={tone}>{status}</Pill>;
}

/** A value's magnitude under the value itself -- 0..1 in, clamped. */
export function MicroBar({ value, tone = "accent" }: { value: number; tone?: "accent" | "err" | "warn" }) {
  const width = `${Math.min(100, Math.max(0, value * 100))}%`;
  const cls = tone === "err" ? "bar bar--err" : tone === "warn" ? "bar bar--warn" : "bar";
  return (
    <div className={cls}>
      <span style={{ width }} />
    </div>
  );
}

export function Skeleton({ rows = 3 }: { rows?: number }) {
  return (
    <div className="skeleton" aria-hidden>
      {Array.from({ length: rows }, (_, i) => (
        <span key={i} />
      ))}
    </div>
  );
}

export function EmptyState({ children }: { children: ReactNode }) {
  return <div className="empty">{children}</div>;
}

export function formatTimestamp(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toLocaleString(undefined, {
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  });
}

export function pct(value: number): string {
  return `${(value * 100).toFixed(1)}%`;
}

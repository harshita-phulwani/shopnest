import type { Locale } from "./types";

/** Paise to rupees with Indian digit grouping. Paise appear only when there are any. */
export function rupees(paise: number): string {
  const whole = Math.trunc(paise / 100);
  const part = paise % 100;
  const text = whole.toLocaleString("en-IN");
  return part ? `₹${text}.${String(part).padStart(2, "0")}` : `₹${text}`;
}

const tag = (locale: Locale) => (locale === "hi" ? "hi-IN" : "en-IN");

export function day(iso: string, locale: Locale = "en"): string {
  return new Intl.DateTimeFormat(tag(locale), { day: "numeric", month: "short", timeZone: "Asia/Kolkata" }).format(new Date(iso));
}

export function dayTime(iso: string, locale: Locale = "en"): string {
  return new Intl.DateTimeFormat(tag(locale), {
    weekday: "short",
    day: "numeric",
    month: "short",
    hour: "numeric",
    minute: "2-digit",
    timeZone: "Asia/Kolkata",
  }).format(new Date(iso));
}

export function title(item: { titleEn: string; titleHi: string }, locale: Locale): string {
  return locale === "hi" ? item.titleHi : item.titleEn;
}

/** Whole minutes left, never negative. */
export function minutesLeft(iso: string, now: number): number {
  return Math.max(0, Math.ceil((Date.parse(iso) - now) / 60_000));
}

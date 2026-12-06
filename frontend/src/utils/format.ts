export function roundN(value: number, factor: number): number {
  if (!Number.isFinite(value)) return 0;
  const r = Math.round(value * factor) / factor;
  return Object.is(r, -0) ? 0 : r;
}

export const round1 = (value: number): number => roundN(value, 10);
export const round2 = (value: number): number => roundN(value, 100);
export const round3 = (value: number): number => roundN(value, 1000);

export function toFiniteNum(value: unknown, fallback = 0): number {
  const n = Number(value);
  return Number.isFinite(n) ? n : fallback;
}

export function clampNum(value: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, value));
}

export function formatTs(ts: number | string | null | undefined, locale = 'zh-CN'): string {
  if (!ts) return '—';
  const d = typeof ts === 'number' ? new Date(ts) : new Date(ts);
  return Number.isNaN(d.getTime()) ? String(ts) : d.toLocaleString(locale, { hour12: false });
}

export function formatErrorMessage(err: unknown, fallback: string): string {
  return err instanceof Error && err.message ? err.message : fallback;
}

export function generateSecretHex(byteLen = 16): string {
  const bytes = new Uint8Array(byteLen);
  if (typeof crypto !== 'undefined' && crypto.getRandomValues) {
    crypto.getRandomValues(bytes);
  } else {
    for (let i = 0; i < bytes.length; i += 1) {
      bytes[i] = Math.floor(Math.random() * 256);
    }
  }
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

export function formatInstant(value: string | null | undefined): string {
  if (!value) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value;
  return new Intl.DateTimeFormat('ru-RU', {
    dateStyle: 'short',
    timeStyle: 'medium',
    timeZone: 'UTC',
  }).format(date);
}

export function formatNanos(value: number | string | null | undefined): string {
  const nanos = Number(value ?? 0);
  if (!Number.isFinite(nanos)) return '—';
  if (nanos < 1_000) return `${nanos} нс`;
  if (nanos < 1_000_000) return `${(nanos / 1_000).toFixed(1)} мкс`;
  if (nanos < 1_000_000_000) return `${(nanos / 1_000_000).toFixed(1)} мс`;
  return `${(nanos / 1_000_000_000).toFixed(3)} с`;
}

export function parseDuration(value: string | null | undefined): number {
  if (!value) return 0;
  const match = /^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?)?$/.exec(value);
  if (!match) return 0;
  const [, days, hours, minutes, seconds] = match;
  return ((Number(days ?? 0) * 24 + Number(hours ?? 0)) * 3600 + Number(minutes ?? 0) * 60 + Number(seconds ?? 0)) * 1_000_000_000;
}

export function toIsoUtc(value: string): string | undefined {
  if (!value) return undefined;
  const withSeconds = value.length === 16 ? `${value}:00` : value;
  return new Date(`${withSeconds}Z`).toISOString();
}

export function formatAttributeValue(value: unknown): string {
  if (value === null) return 'null';
  if (typeof value === 'string') return value;
  return JSON.stringify(value);
}

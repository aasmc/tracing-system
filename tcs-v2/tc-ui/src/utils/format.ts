export function formatInstant(value: string | null | undefined): string {
  if (!value) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value;
  return new Intl.DateTimeFormat('ru-RU', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    fractionalSecondDigits: 3,
    hour12: false,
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

export function formatWindow(value: string): string {
  const match = /^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?$/.exec(value);
  if (!match) return value;
  const [, days, hours, minutes, seconds] = match;
  const parts: string[] = [];
  const add = (raw: string | undefined, forms: [string, string, string]) => {
    const count = Number(raw ?? 0);
    if (!count) return;
    const mod100 = count % 100;
    const form = mod100 >= 11 && mod100 <= 14 ? forms[2] : count % 10 === 1 ? forms[0] : count % 10 >= 2 && count % 10 <= 4 ? forms[1] : forms[2];
    parts.push(`${count} ${form}`);
  };
  add(days, ['день', 'дня', 'дней']);
  add(hours, ['час', 'часа', 'часов']);
  add(minutes, ['минута', 'минуты', 'минут']);
  add(seconds, ['секунда', 'секунды', 'секунд']);
  return parts.join(' ') || value;
}

export function toDateTimeLocal(value: string | undefined): string {
  return value ? value.slice(0, 19) : '';
}

export function formatAttributeValue(value: unknown): string {
  if (value === null) return 'null';
  if (typeof value === 'string') return value;
  return JSON.stringify(value);
}

export function encodeTraceCursor(traceId: string): string {
  return btoa(traceId).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
}

export function decodeTraceCursor(cursor: string): string | null {
  if (!/^[A-Za-z0-9_-]{43}$/.test(cursor)) return null;
  try {
    const traceId = atob(cursor.replaceAll('-', '+').replaceAll('_', '/'));
    return /^[0-9a-f]{32}$/.test(traceId) ? traceId : null;
  } catch {
    return null;
  }
}

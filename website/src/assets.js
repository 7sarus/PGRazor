// Resolve a path inside /public against Vite's configured base (e.g. /PGRazor/),
// so links work relative to the configured base path.
const base = import.meta.env.BASE_URL;

export function asset(path) {
  return `${base}${String(path).replace(/^\/+/, '')}`;
}

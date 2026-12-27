export type PageToken = { type: "page"; page: number } | { type: "ellipsis"; key: string };

/** 智能页码折叠：总页数 <= 7 全展示；否则首尾常驻、当前页前后各 1 页、超出用省略号。 */
export function buildPageTokens(current: number, totalPages: number): PageToken[] {
  if (!Number.isFinite(totalPages) || totalPages <= 0) return [];
  const cur = Math.max(1, Math.min(totalPages, Math.floor(current)));
  if (totalPages <= 7) {
    return Array.from({ length: totalPages }, (_, i) => ({ type: "page", page: i + 1 }));
  }
  if (cur <= 4) {
    return [
      ...[1, 2, 3, 4, 5].map((p) => ({ type: "page", page: p } as const)),
      { type: "ellipsis", key: "end" },
      { type: "page", page: totalPages },
    ];
  }
  if (cur >= totalPages - 3) {
    const start = totalPages - 4;
    return [
      { type: "page", page: 1 },
      { type: "ellipsis", key: "start" },
      ...[start, start + 1, start + 2, start + 3, totalPages].map((p) => ({ type: "page", page: p } as const)),
    ];
  }
  return [
    { type: "page", page: 1 },
    { type: "ellipsis", key: "start" },
    { type: "page", page: cur - 1 },
    { type: "page", page: cur },
    { type: "page", page: cur + 1 },
    { type: "ellipsis", key: "end" },
    { type: "page", page: totalPages },
  ];
}

/** 将分钟数格式化为易读周期文案（优先天、再小时、最后分钟）。 */
export function formatIntervalMinutes(minutes?: number | null): string {
  const m = Math.round(Number(minutes ?? 0));
  if (m <= 0) return "已关闭";
  if (m % 1440 === 0) return `${m / 1440} 天`;
  if (m % 60 === 0) return `${m / 60} 小时`;
  return `${m} 分钟`;
}

export function formatDateTime(ts?: number | null): string {
  if (!ts) return "尚未同步";
  const d = new Date(ts);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

export function formatShortDateTime(ts?: number | null): string {
  if (!ts) return "待排期";
  const d = new Date(ts);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

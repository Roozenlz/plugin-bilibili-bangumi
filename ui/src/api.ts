import { axiosInstance } from "@halo-dev/api-client";

const BASE = "/apis/console.api.bangumi.roozen.top/v1alpha1";

export interface BangumiAdminItem {
  id: string;
  typeNum: number;
  title: string;
  type?: string;
  area?: string;
  cover?: string;
  totalCount?: string;
  score?: string;
  follow?: string;
  view?: string;
  status: number;
  url?: string;
  des?: string;
  myScore?: string | null;
  myRemark?: string | null;
  hidden: boolean;
  updatedAt?: number | null;
}

export interface BangumiAdminListResponse {
  items: BangumiAdminItem[];
  page: number;
  size: number;
  total: number;
  totalPages: number;
}

export interface BangumiAdminStats {
  total: number;
  visibleTotal: number;
  hiddenTotal: number;
  watchingTotal: number;
  animeTotal: number;
  tvTotal: number;
  lastSyncAt?: number | null;
  syncing: boolean;
  storageAvailable: boolean;
  syncIntervalMinutes: number;
  syncEnabled?: boolean;
  nextSyncAt?: number | null;
}

export interface BangumiMarkPayload {
  typeNum: number;
  mediaId: string;
  myScore: string;
  myRemark: string;
  hidden: boolean;
}

export interface BangumiSyncReport {
  triggered: boolean;
  outcomes: { typeNum: number; success: boolean; count: number; message: string; errorKind?: string | null }[];
  durationMs: number;
  message: string;
}

export interface BangumiListQuery {
  typeNum: number;
  status: number;
  visibility: string;
  sort: string;
  keyword: string;
  page: number;
  size: number;
}

export async function fetchAdminItems(query: BangumiListQuery): Promise<BangumiAdminListResponse> {
  const res = await axiosInstance.get<BangumiAdminListResponse>(`${BASE}/bangumis`, { params: query });
  return res.data;
}

export async function fetchAdminStats(): Promise<BangumiAdminStats> {
  const res = await axiosInstance.get<BangumiAdminStats>(`${BASE}/bangumis/admin-stats`);
  return res.data;
}

export async function saveBangumiMark(payload: BangumiMarkPayload): Promise<BangumiAdminItem> {
  const res = await axiosInstance.put<BangumiAdminItem>(`${BASE}/bangumis/mark`, payload);
  return res.data;
}

export async function triggerBangumiSync(): Promise<BangumiSyncReport> {
  const res = await axiosInstance.post<BangumiSyncReport>(`${BASE}/bangumis/-/sync`, null, { timeout: 240000 });
  return res.data;
}

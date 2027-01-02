<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import { Toast, VButton, VPageHeader, VSpace } from "@halo-dev/components";
import {
  fetchAdminItems,
  fetchAdminStats,
  triggerBangumiSync,
  type BangumiAdminItem,
  type BangumiAdminStats,
} from "../api";
import type { FilterOption } from "../types";
import { formatDateTime, formatIntervalMinutes, formatShortDateTime } from "../utils/format";
import MarkEditModal from "../components/MarkEditModal.vue";
import FilterDropdown from "../components/FilterDropdown.vue";
import PaginationBar from "../components/PaginationBar.vue";

import IconBilibili from "~icons/tabler/brand-bilibili";
import IconRefresh from "~icons/tabler/refresh";
import IconCloudDownload from "~icons/tabler/cloud-download";
import IconSearch from "~icons/tabler/search";
import IconX from "~icons/tabler/x";
import IconExternalLink from "~icons/tabler/external-link";
import IconStar from "~icons/tabler/star";
import IconLayoutGrid from "~icons/tabler/layout-grid";
import IconList from "~icons/tabler/list";
import IconEye from "~icons/tabler/eye";
import IconTrendingUp from "~icons/tabler/trending-up";
import IconMovie from "~icons/tabler/movie";
import IconBookmark from "~icons/tabler/bookmark";
import IconFilter from "~icons/tabler/filter";
import IconRotate from "~icons/tabler/rotate";
import IconArrowsSort from "~icons/tabler/arrows-sort";
import IconAdjustments from "~icons/tabler/adjustments-horizontal";
import IconPencil from "~icons/tabler/pencil";
import IconTag from "~icons/tabler/tag";
import IconDatabase from "~icons/tabler/database";

const items = ref<BangumiAdminItem[]>([]);
const total = ref(0);
const totalPages = ref(0);
const loading = ref(true);
const loadError = ref("");
const manualSyncing = ref(false);
const statsLoading = ref(false);
const stats = ref<BangumiAdminStats | null>(null);
const brokenCovers = ref<Record<string, boolean>>({});

const viewMode = ref<"grid" | "table">("grid");
const editingItem = ref<BangumiAdminItem | null>(null);

const keywordInput = ref("");
const keyword = ref("");
const typeFilter = ref("all");
const statusFilter = ref("0");
const visibilityFilter = ref("all");
const sortFilter = ref("default");
const page = ref(1);
const size = ref(24);

const typeOptions: FilterOption[] = [
  { value: "all", label: "全部" },
  { value: "1", label: "追番" },
  { value: "2", label: "追剧" },
];
const statusOptions: FilterOption[] = [
  { value: "0", label: "全部", dotColor: "#94a3b8" },
  { value: "1", label: "想看", dotColor: "#f59e0b" },
  { value: "2", label: "在看", dotColor: "#10b981" },
  { value: "3", label: "已看", dotColor: "#6366f1" },
];
const visibilityOptions: FilterOption[] = [
  { value: "all", label: "全部", dotColor: "#94a3b8" },
  { value: "visible", label: "前台展示中", dotColor: "#10b981" },
  { value: "hidden", label: "前台已隐藏", dotColor: "#ef4444" },
];
const sortOptions: FilterOption[] = [
  { value: "default", label: "默认顺序" },
  { value: "score", label: "评分最高" },
  { value: "updated", label: "最近同步" },
  { value: "title", label: "标题排序" },
];

const syncing = computed(() => manualSyncing.value || Boolean(stats.value?.syncing));
const syncEnabled = computed(() => {
  if (typeof stats.value?.syncEnabled === "boolean") return stats.value.syncEnabled;
  return (stats.value?.syncIntervalMinutes ?? 30) > 0;
});
const intervalText = computed(() => formatIntervalMinutes(stats.value?.syncIntervalMinutes ?? 30));

const hasActiveFilters = computed(
  () => keyword.value.trim() !== "" || typeFilter.value !== "all" || statusFilter.value !== "0" || visibilityFilter.value !== "all" || sortFilter.value !== "default",
);

let requestSeq = 0;
let debounceTimer: number | null = null;
let pollTimer: number | null = null;

function statusMeta(status: number) {
  if (status === 1) return { text: "想看", cls: "bgm-badge--wish" };
  if (status === 2) return { text: "在看", cls: "bgm-badge--watching" };
  if (status === 3) return { text: "已看", cls: "bgm-badge--watched" };
  return { text: "未知", cls: "bgm-badge--neutral" };
}

function errText(err: unknown): string {
  const resp = (err as { response?: { data?: { detail?: string; title?: string } } })?.response;
  return resp?.data?.detail || resp?.data?.title || (err instanceof Error ? err.message : "请求失败");
}

async function loadList(silent = false) {
  const seq = ++requestSeq;
  if (!silent) loading.value = true;
  loadError.value = "";
  try {
    const res = await fetchAdminItems({
      typeNum: typeFilter.value === "all" ? 0 : Number(typeFilter.value),
      status: Number(statusFilter.value) || 0,
      visibility: visibilityFilter.value,
      sort: sortFilter.value,
      keyword: keyword.value,
      page: page.value,
      size: size.value,
    });
    if (seq !== requestSeq) return;
    items.value = Array.isArray(res.items) ? res.items : [];
    total.value = res.total ?? 0;
    totalPages.value = res.totalPages ?? 0;
  } catch (err) {
    if (seq !== requestSeq) return;
    loadError.value = errText(err);
  } finally {
    if (seq === requestSeq) loading.value = false;
  }
}

async function loadStats(silent = true) {
  if (!silent) statsLoading.value = true;
  try {
    stats.value = await fetchAdminStats();
  } catch {
    // 统计失败不打断主列表展示
  } finally {
    statsLoading.value = false;
  }
}

function applyFilterChange() {
  page.value = 1;
  void loadList();
}

function clearDebounce() {
  if (debounceTimer !== null) {
    window.clearTimeout(debounceTimer);
    debounceTimer = null;
  }
}

function applyKeywordNow() {
  clearDebounce();
  const next = keywordInput.value.trim();
  if (next !== keyword.value) {
    keyword.value = next;
    applyFilterChange();
  }
}

function clearKeyword() {
  clearDebounce();
  keywordInput.value = "";
  if (keyword.value !== "") {
    keyword.value = "";
    applyFilterChange();
  }
}

function resetFilters() {
  clearDebounce();
  keywordInput.value = "";
  keyword.value = "";
  typeFilter.value = "all";
  statusFilter.value = "0";
  visibilityFilter.value = "all";
  sortFilter.value = "default";
  applyFilterChange();
}

function handlePageChange(payload: { page: number; size: number }) {
  page.value = payload.page;
  size.value = payload.size;
  void loadList();
}

function openFrontendPage() {
  window.open("/bangumis", "_blank", "noopener,noreferrer");
}

function openSyncSettings() {
  window.open("/console/plugins/plugin-bilibili-bangumi?tab=base", "_blank", "noopener,noreferrer");
}

function handleRefreshAll() {
  void loadList();
  void loadStats(false);
}

function quickStatFilter(kind: "anime" | "tv" | "watching" | "hidden") {
  typeFilter.value = "all";
  statusFilter.value = "0";
  visibilityFilter.value = "all";
  if (kind === "anime") typeFilter.value = "1";
  if (kind === "tv") typeFilter.value = "2";
  if (kind === "watching") statusFilter.value = "2";
  if (kind === "hidden") visibilityFilter.value = "hidden";
  applyFilterChange();
}

async function handleSyncNow() {
  if (syncing.value) return;
  manualSyncing.value = true;
  try {
    const report = await triggerBangumiSync();
    if (!report.triggered) {
      Toast.info(report.message || "同步正在进行中，本次触发已合并跳过");
      return;
    }
    const outcomes = Array.isArray(report.outcomes) ? report.outcomes : [];
    const allOk = outcomes.length > 0 && outcomes.every((o) => o.success);
    if (allOk) {
      Toast.success(`同步完成（${(report.durationMs / 1000).toFixed(1)}s），个人标记已保留`);
    } else {
      const anyOk = outcomes.some((o) => o.success);
      const detail =
        report.message ||
        outcomes
          .filter((o) => !o.success)
          .map((o) => o.message)
          .filter(Boolean)
          .join("；") ||
        "同步未完成，已保留原有本地缓存";
      if (anyOk) {
        Toast.warning(detail);
      } else {
        Toast.error(detail);
      }
    }
    await Promise.all([loadList(true), loadStats(true)]);
  } catch (err) {
    Toast.error("同步失败：" + errText(err));
  } finally {
    manualSyncing.value = false;
  }
}

function openEdit(item: BangumiAdminItem) {
  editingItem.value = item;
}

function handleMarkSaved() {
  editingItem.value = null;
  void Promise.all([loadList(true), loadStats(true)]);
}

function markCoverBroken(key: string) {
  brokenCovers.value[key] = true;
}

watch([typeFilter, statusFilter, visibilityFilter, sortFilter], applyFilterChange);
watch(keywordInput, (val) => {
  clearDebounce();
  debounceTimer = window.setTimeout(() => {
    if (val.trim() !== keyword.value) {
      keyword.value = val.trim();
      applyFilterChange();
    }
  }, 320);
});

onMounted(() => {
  void loadList();
  void loadStats();
  pollTimer = window.setInterval(async () => {
    if (document.hidden) return;
    const prevSyncing = Boolean(stats.value?.syncing);
    await loadStats(true);
    if (prevSyncing && !stats.value?.syncing) {
      void loadList(true);
    }
  }, 4000);
});

onUnmounted(() => {
  clearDebounce();
  if (pollTimer !== null) window.clearInterval(pollTimer);
});
</script>

<template>
  <div class="bgm-root">
    <VPageHeader title="追番">
      <template #icon>
        <IconBilibili />
      </template>
      <template #actions>
        <VSpace>
          <VButton type="default" class="bgm-frontend-btn" @click="openFrontendPage">
            <template #icon>
              <IconExternalLink class="bgm-btn-icon" />
            </template>
            查看前台
          </VButton>
          <VButton type="default" :loading="statsLoading" @click="handleRefreshAll">
            <template #icon>
              <IconRefresh class="bgm-btn-icon" />
            </template>
            刷新
          </VButton>
          <VButton
            v-permission="['plugin:bangumi:manage']"
            type="primary"
            :loading="syncing"
            @click="handleSyncNow"
          >
            <template #icon>
              <IconCloudDownload class="bgm-btn-icon" />
            </template>
            {{ syncing ? "同步中…" : "立即同步" }}
          </VButton>
        </VSpace>
      </template>
    </VPageHeader>

    <div class="bgm-page-body">
      <!-- 同步状态条 -->
      <section class="bgm-sync-bar" aria-label="缓存与同步状态">
        <div class="bgm-sync-left">
          <span class="bgm-sync-icon-box" :class="syncing ? 'bgm-sync-icon-box--busy' : 'bgm-sync-icon-box--ok'">
            <IconDatabase v-if="!syncing" />
            <IconCloudDownload v-else />
          </span>
          <div class="bgm-sync-info">
            <div class="bgm-sync-title-row">
              <strong class="bgm-sync-title">
                {{ syncing ? "正在从哔哩哔哩同步到本地缓存…" : "本地缓存模式" }}
              </strong>
              <span class="bgm-sync-mode-pill" :class="{ 'bgm-sync-mode-pill--off': !syncEnabled && !syncing, 'bgm-sync-mode-pill--busy': syncing }">
                <span class="bgm-sync-dot"></span>
                {{ syncing ? "同步进行中" : syncEnabled ? `每 ${intervalText}自动同步` : "自动同步已关闭" }}
              </span>
            </div>
            <div class="bgm-sync-sub">
              <span>最近同步：{{ formatDateTime(stats?.lastSyncAt) }}</span>
              <template v-if="syncEnabled && !syncing">
                <span class="bgm-sync-sep">·</span>
                <span>下次预计：{{ formatShortDateTime(stats?.nextSyncAt) }}</span>
              </template>
              <span class="bgm-sync-sep">·</span>
              <span class="bgm-sync-safe">前台页面只读本地 SQLite，不受 B 站接口波动影响</span>
            </div>
          </div>
        </div>
        <div class="bgm-sync-actions">
          <VButton size="sm" type="default" title="按分钟 / 小时 / 天设置自动同步周期（在插件设置页修改）" @click="openSyncSettings">
            <template #icon>
              <IconAdjustments class="bgm-btn-icon" />
            </template>
            周期设置
          </VButton>
        </div>
      </section>

      <!-- 统计卡片 -->
      <div class="bgm-stats-grid">
        <button type="button" class="bgm-stat-card bgm-stat-card--blue" :class="{ 'bgm-stat-card--active': typeFilter === '1' && statusFilter === '0' }" @click="quickStatFilter('anime')">
          <span class="bgm-stat-icon"><IconBilibili /></span>
          <span class="bgm-stat-info">
            <span class="bgm-stat-label">追番总数</span>
            <span class="bgm-stat-value">{{ stats?.animeTotal ?? "—" }}</span>
            <span class="bgm-stat-sub">点击筛选追番条目</span>
          </span>
        </button>
        <button type="button" class="bgm-stat-card bgm-stat-card--green" :class="{ 'bgm-stat-card--active': statusFilter === '2' && typeFilter === 'all' }" @click="quickStatFilter('watching')">
          <span class="bgm-stat-icon"><IconTrendingUp /></span>
          <span class="bgm-stat-info">
            <span class="bgm-stat-label">正在追看</span>
            <span class="bgm-stat-value">{{ stats?.watchingTotal ?? "—" }}</span>
            <span class="bgm-stat-sub">状态为「在看」的番剧与剧集</span>
          </span>
        </button>
        <button type="button" class="bgm-stat-card bgm-stat-card--violet" :class="{ 'bgm-stat-card--active': typeFilter === '2' && statusFilter === '0' }" @click="quickStatFilter('tv')">
          <span class="bgm-stat-icon"><IconMovie /></span>
          <span class="bgm-stat-info">
            <span class="bgm-stat-label">追剧总数</span>
            <span class="bgm-stat-value">{{ stats?.tvTotal ?? "—" }}</span>
            <span class="bgm-stat-sub">点击筛选追剧条目</span>
          </span>
        </button>
        <button type="button" class="bgm-stat-card bgm-stat-card--amber" :class="{ 'bgm-stat-card--active': visibilityFilter === 'hidden' }" @click="quickStatFilter('hidden')">
          <span class="bgm-stat-icon"><IconEye /></span>
          <span class="bgm-stat-info">
            <span class="bgm-stat-label">前台可见 / 隐藏</span>
            <span class="bgm-stat-value">{{ stats?.visibleTotal ?? "—" }}<span class="bgm-stat-divider">/</span><span class="bgm-stat-value-sm">{{ stats?.hiddenTotal ?? 0 }}</span></span>
            <span class="bgm-stat-sub">点击查看被隐藏的条目</span>
          </span>
        </button>
      </div>

      <!-- 搜索与筛选工具栏 -->
      <section class="bgm-toolbar-panel" aria-label="搜索与筛选">
        <div class="bgm-toolbar-row bgm-search-row">
          <div class="bgm-search">
            <IconSearch class="bgm-search-lead" aria-hidden="true" />
            <input
              v-model="keywordInput"
              type="text"
              class="bgm-search-input"
              placeholder="搜索番剧标题、简介或我的短评…"
              aria-label="搜索追番"
              @keyup.enter="applyKeywordNow"
            />
            <button v-if="keywordInput" type="button" class="bgm-search-clear" title="清空搜索" aria-label="清空搜索" @click="clearKeyword">
              <IconX />
            </button>
            <span v-else class="bgm-search-scope">
              <IconTag class="bgm-search-scope-icon" aria-hidden="true" />
              标题 · 短评
            </span>
          </div>

          <div class="bgm-view-switch-wrap">
            <div class="bgm-segment" role="group" aria-label="视图切换">
              <button
                type="button"
                class="bgm-segment-btn"
                :class="{ 'bgm-segment-btn--active': viewMode === 'grid' }"
                :aria-pressed="viewMode === 'grid'"
                @click="viewMode = 'grid'"
              >
                <IconLayoutGrid class="bgm-segment-icon" />
                <span>海报</span>
              </button>
              <button
                type="button"
                class="bgm-segment-btn"
                :class="{ 'bgm-segment-btn--active': viewMode === 'table' }"
                :aria-pressed="viewMode === 'table'"
                @click="viewMode = 'table'"
              >
                <IconList class="bgm-segment-icon" />
                <span>列表</span>
              </button>
            </div>
          </div>
        </div>

        <div class="bgm-toolbar-sep" aria-hidden="true"></div>

        <div class="bgm-toolbar-row bgm-filter-row">
          <span class="bgm-filter-caption">
            <IconFilter class="bgm-filter-caption-icon" aria-hidden="true" />
            筛选
          </span>

          <div class="bgm-filter-items">
            <FilterDropdown
              v-model="typeFilter"
              label="类型"
              :icon="IconBilibili"
              :options="typeOptions"
              :active="typeFilter !== 'all'"
              menu-title="内容类型"
              aria-label="类型筛选"
            />
            <FilterDropdown
              v-model="statusFilter"
              label="状态"
              :icon="IconBookmark"
              :options="statusOptions"
              :active="statusFilter !== '0'"
              menu-title="追更状态"
              aria-label="状态筛选"
            />
            <FilterDropdown
              v-model="visibilityFilter"
              label="展示"
              :icon="IconEye"
              :options="visibilityOptions"
              :active="visibilityFilter !== 'all'"
              menu-title="前台可见范围"
              aria-label="展示范围筛选"
            />
            <FilterDropdown
              v-model="sortFilter"
              label="排序"
              :icon="IconArrowsSort"
              :options="sortOptions"
              :active="sortFilter !== 'default'"
              menu-title="排序方式"
              aria-label="排序方式"
            />
          </div>

          <div class="bgm-filter-right">
            <button v-if="hasActiveFilters" type="button" class="bgm-reset-btn" @click="resetFilters">
              <IconRotate class="bgm-reset-icon" />
              重置筛选
            </button>
          </div>
        </div>
      </section>

      <div v-if="loading" class="bgm-state-box">
        <span class="bgm-spinner"></span>
        <p>正在加载本地缓存…</p>
      </div>

      <div v-else-if="loadError" class="bgm-state-box bgm-state-box--error">
        <p>{{ loadError }}</p>
        <VButton type="default" @click="handleRefreshAll">重试</VButton>
      </div>

      <div v-else-if="items.length === 0" class="bgm-state-box">
        <IconBilibili class="bgm-empty-icon" />
        <h3>{{ hasActiveFilters ? "没有符合筛选条件的条目" : "本地缓存暂无数据" }}</h3>
        <p>{{ hasActiveFilters ? "尝试减少筛选条件、换个关键词或重置筛选" : "点击下方按钮立即从哔哩哔哩拉取数据，或等待后台自动同步" }}</p>
        <div class="bgm-empty-actions">
          <VButton v-if="hasActiveFilters" type="default" @click="resetFilters">重置筛选</VButton>
          <VButton v-permission="['plugin:bangumi:manage']" type="primary" :loading="syncing" @click="handleSyncNow">立即同步数据</VButton>
        </div>
      </div>

      <!-- 海报卡片视图 -->
      <div v-else-if="viewMode === 'grid'" class="bgm-card-grid">
        <article v-for="item in items" :key="`${item.typeNum}-${item.id}`" class="bgm-card" :class="{ 'bgm-card--hidden': item.hidden }">
          <div class="bgm-poster">
            <img
              v-if="item.cover && !brokenCovers[`${item.typeNum}-${item.id}`]"
              :src="item.cover"
              :alt="item.title"
              loading="lazy"
              referrerpolicy="no-referrer"
              @error="markCoverBroken(`${item.typeNum}-${item.id}`)"
            />
            <div v-else class="bgm-poster-fallback"><IconBilibili /></div>
            <div class="bgm-poster-top">
              <span class="bgm-badge" :class="statusMeta(item.status).cls">{{ statusMeta(item.status).text }}</span>
              <span v-if="item.hidden" class="bgm-badge bgm-badge--hidden">前台已隐藏</span>
            </div>
            <div class="bgm-poster-bottom">
              <span v-if="item.score" class="bgm-score-pill"><IconStar class="bgm-star-icon" />{{ item.score }}</span>
              <span v-if="item.totalCount" class="bgm-count-pill">{{ item.totalCount }}</span>
            </div>
          </div>
          <div class="bgm-card-body">
            <h3 class="bgm-card-title" :title="item.title">{{ item.title }}</h3>
            <div class="bgm-card-meta">
              <span>{{ item.type || (item.typeNum === 2 ? "剧集" : "番剧") }}</span>
              <span v-if="item.area">· {{ item.area }}</span>
            </div>
            <div v-if="item.myScore || item.myRemark" class="bgm-note-box">
              <div v-if="item.myScore" class="bgm-my-score">我的评分：<strong>{{ item.myScore }}</strong></div>
              <p v-if="item.myRemark" class="bgm-my-remark" :title="item.myRemark">“{{ item.myRemark }}”</p>
            </div>
            <div v-else class="bgm-note-empty">点击编辑添加个人评分与短评</div>
            <div class="bgm-card-footer">
              <VButton size="sm" type="default" v-permission="['plugin:bangumi:manage']" @click="openEdit(item)">
                <template #icon>
                  <IconPencil class="bgm-btn-icon-sm" />
                </template>
                编辑
              </VButton>
              <a v-if="item.url" class="bgm-ext-link" :href="item.url" target="_blank" rel="noopener noreferrer" title="在哔哩哔哩打开" aria-label="在哔哩哔哩打开">
                <IconExternalLink />
              </a>
            </div>
          </div>
        </article>
      </div>

      <!-- 列表表格视图 -->
      <div v-else class="bgm-table-wrap">
        <table class="bgm-table">
          <thead>
            <tr>
              <th class="bgm-th-title">标题 / 封面</th>
              <th>来源</th>
              <th>评分</th>
              <th>状态</th>
              <th>我的评分</th>
              <th>我的短评</th>
              <th>同步时间</th>
              <th class="bgm-th-action">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in items" :key="`${item.typeNum}-${item.id}`" :class="{ 'bgm-row--hidden': item.hidden }">
              <td>
                <div class="bgm-table-item">
                  <div class="bgm-table-cover">
                    <img v-if="item.cover && !brokenCovers[`${item.typeNum}-${item.id}`]" :src="item.cover" :alt="item.title" loading="lazy" referrerpolicy="no-referrer" @error="markCoverBroken(`${item.typeNum}-${item.id}`)" />
                    <IconBilibili v-else class="bgm-table-cover-icon" />
                  </div>
                  <div class="bgm-table-title-box">
                    <div class="bgm-table-title" :title="item.title">{{ item.title }}</div>
                    <div class="bgm-table-sub">{{ [item.type, item.area].filter(Boolean).join(" · ") || "—" }}</div>
                  </div>
                </div>
              </td>
              <td><span class="bgm-source-tag">{{ item.typeNum === 2 ? "追剧" : "追番" }}</span></td>
              <td><span v-if="item.score" class="bgm-table-score">{{ item.score }}</span><span v-else class="bgm-muted">—</span></td>
              <td>
                <div class="bgm-status-cell">
                  <span class="bgm-badge" :class="statusMeta(item.status).cls">{{ statusMeta(item.status).text }}</span>
                  <span v-if="item.hidden" class="bgm-hidden-text">前台隐藏</span>
                </div>
              </td>
              <td>
                <span v-if="item.myScore" class="bgm-my-score-inline">{{ item.myScore }}</span>
                <span v-else class="bgm-muted">—</span>
              </td>
              <td>
                <span v-if="item.myRemark" class="bgm-remark-clip" :title="item.myRemark">{{ item.myRemark }}</span>
                <span v-else class="bgm-muted">—</span>
              </td>
              <td><span class="bgm-time-cell">{{ formatDateTime(item.updatedAt) }}</span></td>
              <td>
                <div class="bgm-table-actions">
                  <VButton size="sm" type="default" v-permission="['plugin:bangumi:manage']" @click="openEdit(item)">编辑</VButton>
                  <a v-if="item.url" class="bgm-ext-link" :href="item.url" target="_blank" rel="noopener noreferrer" title="在哔哩哔哩打开" aria-label="在哔哩哔哩打开">
                    <IconExternalLink />
                  </a>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <PaginationBar
        v-if="!loading && !loadError && total > 0"
        :page="page"
        :size="size"
        :total="total"
        :total-pages="totalPages"
        :loading="loading"
        @change="handlePageChange"
      />
    </div>

    <MarkEditModal v-if="editingItem" :item="editingItem" @close="editingItem = null" @saved="handleMarkSaved" />
  </div>
</template>

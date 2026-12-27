<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { buildPageTokens } from "../utils/format";
import FilterDropdown from "./FilterDropdown.vue";
import type { FilterOption } from "../types";
import IconChevronLeft from "~icons/tabler/chevron-left";
import IconChevronRight from "~icons/tabler/chevron-right";
import IconStack2 from "~icons/tabler/stack-2";
import IconCornerDownLeft from "~icons/tabler/corner-down-left";

const props = withDefaults(
  defineProps<{
    page: number;
    size: number;
    total: number;
    totalPages: number;
    loading?: boolean;
    sizeOptions?: number[];
  }>(),
  {
    loading: false,
    sizeOptions: () => [12, 24, 36, 48, 72, 96],
  },
);

const emit = defineEmits<{ (event: "change", payload: { page: number; size: number }): void }>();

const pageTokens = computed(() => buildPageTokens(props.page, props.totalPages));
const rangeStart = computed(() => (props.total === 0 ? 0 : (props.page - 1) * props.size + 1));
const rangeEnd = computed(() => Math.min(props.total, props.page * props.size));
const canPrev = computed(() => props.page > 1 && !props.loading);
const canNext = computed(() => props.page < props.totalPages && !props.loading);

const sizeOpts = computed<FilterOption[]>(() =>
  props.sizeOptions.map((n) => ({ value: String(n), label: `${n} 条 / 页` })),
);
const sizeModel = computed({
  get: () => String(props.size),
  set: (val: string) => {
    const n = Number(val);
    if (Number.isFinite(n) && n > 0 && n !== props.size) {
      emit("change", { page: 1, size: n });
    }
  },
});

const jumpText = ref(String(props.page));

watch(() => props.page, (p) => {
  jumpText.value = String(p);
});

function go(target: number) {
  if (props.loading) return;
  const p = Math.max(1, Math.min(Math.max(1, props.totalPages), target));
  if (p !== props.page) emit("change", { page: p, size: props.size });
}

function handleJump() {
  const raw = jumpText.value.trim();
  const n = Number.parseInt(raw, 10);
  if (raw === "" || !Number.isFinite(n)) {
    jumpText.value = String(props.page);
    return;
  }
  const target = Math.max(1, Math.min(Math.max(1, props.totalPages), n));
  jumpText.value = String(target);
  go(target);
}
</script>

<template>
  <div class="bgm-pager-card">
    <div class="bgm-pager-summary">
      <span class="bgm-pager-summary-icon" aria-hidden="true"><IconStack2 /></span>
      <div class="bgm-pager-summary-text">
        <div class="bgm-pager-total-line">共 <strong>{{ total }}</strong> 条记录</div>
        <div class="bgm-pager-range">当前显示第 {{ rangeStart }}–{{ rangeEnd }} 条</div>
      </div>
      <FilterDropdown
        v-model="sizeModel"
        size="sm"
        align="left"
        direction="up"
        aria-label="每页显示条数"
        menu-title="每页显示条数"
        :options="sizeOpts"
        class="bgm-pager-size-dd"
      />
    </div>

    <div class="bgm-pager-controls" role="navigation" aria-label="分页导航">
      <button type="button" class="bgm-pg-btn bgm-pg-nav" :disabled="!canPrev" aria-label="上一页" @click="go(page - 1)">
        <IconChevronLeft class="bgm-pg-btn-icon" />
        <span class="bgm-pg-nav-text">上一页</span>
      </button>

      <div class="bgm-pg-numbers">
        <template v-for="token in pageTokens" :key="token.type === 'page' ? 'p-' + token.page : token.key">
          <span v-if="token.type === 'ellipsis'" class="bgm-pg-ellipsis" aria-hidden="true">…</span>
          <button
            v-else
            type="button"
            class="bgm-pg-btn bgm-pg-num"
            :class="{ 'bgm-pg-num--active': token.page === page }"
            :aria-current="token.page === page ? 'page' : undefined"
            :aria-label="`第 ${token.page} 页`"
            :disabled="loading"
            @click="go(token.page)"
          >{{ token.page }}</button>
        </template>
      </div>

      <button type="button" class="bgm-pg-btn bgm-pg-nav" :disabled="!canNext" aria-label="下一页" @click="go(page + 1)">
        <span class="bgm-pg-nav-text">下一页</span>
        <IconChevronRight class="bgm-pg-btn-icon" />
      </button>

      <div v-if="totalPages > 1" class="bgm-pg-jump">
        <label class="bgm-pg-jump-label">
          <span>跳至</span>
          <input
            v-model="jumpText"
            type="text"
            inputmode="numeric"
            class="bgm-pg-jump-input"
            aria-label="输入页码后回车跳转"
            @keyup.enter="handleJump"
          />
        </label>
        <button type="button" class="bgm-pg-jump-btn" title="跳转" aria-label="确认跳转页码" @click="handleJump">
          <IconCornerDownLeft />
        </button>
      </div>
    </div>
  </div>
</template>

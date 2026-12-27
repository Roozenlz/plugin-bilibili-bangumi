<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch, type Component } from "vue";
import type { FilterOption } from "../types";
import IconChevronDown from "~icons/tabler/chevron-down";
import IconCheck from "~icons/tabler/check";

const props = withDefaults(
  defineProps<{
    modelValue: string;
    label?: string;
    options: FilterOption[];
    icon?: Component;
    active?: boolean;
    align?: "left" | "right";
    direction?: "up" | "down";
    size?: "md" | "sm";
    menuTitle?: string;
    ariaLabel?: string;
  }>(),
  {
    label: "",
    active: undefined,
    align: "left",
    direction: "down",
    size: "md",
    menuTitle: "",
    ariaLabel: "",
  },
);

const emit = defineEmits<{ (event: "update:modelValue", value: string): void }>();

const open = ref(false);
const rootRef = ref<HTMLElement | null>(null);
const btnRef = ref<HTMLButtonElement | null>(null);
const optionRefs = ref<Array<HTMLElement | null>>([]);
const focusIndex = ref(0);

const currentLabel = computed(
  () => props.options.find((o) => o.value === props.modelValue)?.label ?? props.modelValue,
);
const isActive = computed(() => Boolean(props.active));

function setOptionRef(el: unknown, idx: number) {
  optionRefs.value[idx] = (el as HTMLElement | null) ?? null;
}

function scrollFocusedIntoView() {
  void nextTick(() => {
    optionRefs.value[focusIndex.value]?.scrollIntoView({ block: "nearest" });
  });
}

function openMenu(initialIndex?: number) {
  open.value = true;
  const curIdx = props.options.findIndex((o) => o.value === props.modelValue);
  focusIndex.value = initialIndex ?? (curIdx >= 0 ? curIdx : 0);
  scrollFocusedIntoView();
}

function closeMenu(restoreFocus = false) {
  open.value = false;
  if (restoreFocus) btnRef.value?.focus();
}

function toggleMenu() {
  if (open.value) closeMenu();
  else openMenu();
}

function choose(value: string) {
  if (value !== props.modelValue) emit("update:modelValue", value);
  closeMenu(true);
}

function moveFocus(delta: number) {
  if (!props.options.length) return;
  const n = props.options.length;
  focusIndex.value = ((focusIndex.value + delta) % n + n) % n;
  scrollFocusedIntoView();
}

function onRootKeydown(e: KeyboardEvent) {
  if (e.key === "ArrowDown") {
    e.preventDefault();
    if (!open.value) openMenu();
    else moveFocus(1);
    return;
  }
  if (e.key === "ArrowUp") {
    e.preventDefault();
    if (!open.value) openMenu();
    else moveFocus(-1);
    return;
  }
  if (e.key === "Escape" && open.value) {
    e.preventDefault();
    closeMenu(true);
    return;
  }
  if ((e.key === "Enter" || e.key === " ") && open.value && e.target === btnRef.value) {
    e.preventDefault();
    const opt = props.options[focusIndex.value];
    if (opt) choose(opt.value);
    else closeMenu(true);
  }
  if (e.key === "Home" && open.value) {
    e.preventDefault();
    focusIndex.value = 0;
    scrollFocusedIntoView();
  }
  if (e.key === "End" && open.value) {
    e.preventDefault();
    focusIndex.value = Math.max(0, props.options.length - 1);
    scrollFocusedIntoView();
  }
}

function onDocPointerDown(e: Event) {
  if (!open.value) return;
  const target = e.target as Node | null;
  if (target && rootRef.value && !rootRef.value.contains(target)) closeMenu();
}

watch(open, (val) => {
  if (val) {
    document.addEventListener("pointerdown", onDocPointerDown, true);
  } else {
    document.removeEventListener("pointerdown", onDocPointerDown, true);
  }
});

onMounted(() => {
  document.addEventListener("pointerdown", onDocPointerDown, true);
});

onBeforeUnmount(() => {
  document.removeEventListener("pointerdown", onDocPointerDown, true);
});
</script>

<template>
  <div
    ref="rootRef"
    class="bgm-dd"
    :class="[`bgm-dd--${size}`, { 'bgm-dd--open': open, 'bgm-dd--active': isActive }]"
    @keydown="onRootKeydown"
  >
    <button
      ref="btnRef"
      type="button"
      class="bgm-dd-trigger"
      :aria-label="ariaLabel || label || '筛选下拉'"
      aria-haspopup="listbox"
      :aria-expanded="open"
      @click="toggleMenu"
    >
      <component :is="icon" v-if="icon" class="bgm-dd-lead" aria-hidden="true" />
      <span v-if="label" class="bgm-dd-label">{{ label }}</span>
      <span class="bgm-dd-value">{{ currentLabel }}</span>
      <IconChevronDown class="bgm-dd-caret" aria-hidden="true" />
    </button>

    <Transition :name="direction === 'up' ? 'bgm-dd-fade-up' : 'bgm-dd-fade'">
      <div
        v-if="open"
        class="bgm-dd-menu"
        :class="{ 'bgm-dd-menu--right': align === 'right', 'bgm-dd-menu--up': direction === 'up' }"
        role="listbox"
        :aria-label="menuTitle || ariaLabel || label || '选项列表'"
      >
        <div v-if="menuTitle" class="bgm-dd-menu-title">{{ menuTitle }}</div>
        <button
          v-for="(opt, idx) in options"
          :key="opt.value"
          :ref="(el) => setOptionRef(el, idx)"
          type="button"
          role="option"
          :aria-selected="opt.value === modelValue"
          class="bgm-dd-option"
          :class="{ 'bgm-dd-option--selected': opt.value === modelValue, 'bgm-dd-option--focus': idx === focusIndex }"
          @click="choose(opt.value)"
          @mouseenter="focusIndex = idx"
        >
          <span v-if="opt.dotColor" class="bgm-dd-dot" :style="{ backgroundColor: opt.dotColor }"></span>
          <component :is="opt.icon" v-else-if="opt.icon" class="bgm-dd-opt-icon" aria-hidden="true" />
          <span class="bgm-dd-opt-label">{{ opt.label }}</span>
          <span v-if="opt.hint" class="bgm-dd-opt-hint">{{ opt.hint }}</span>
          <IconCheck v-if="opt.value === modelValue" class="bgm-dd-check" aria-hidden="true" />
        </button>
      </div>
    </Transition>
  </div>
</template>

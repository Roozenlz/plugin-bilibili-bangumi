import type { Component } from "vue";

export interface FilterOption {
  value: string;
  label: string;
  dotColor?: string;
  icon?: Component;
  hint?: string;
}

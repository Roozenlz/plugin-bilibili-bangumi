<script setup lang="ts">
import { ref } from "vue";
import { Toast, VButton, VModal, VSpace } from "@halo-dev/components";
import { saveBangumiMark, type BangumiAdminItem } from "../api";
import IconStar from "~icons/tabler/star";

const props = defineProps<{
  item: BangumiAdminItem;
}>();

const emit = defineEmits<{
  (event: "close"): void;
  (event: "saved", item: BangumiAdminItem): void;
}>();

const scorePresets = ["6.0", "7.0", "8.0", "8.5", "9.0", "9.5", "10"];

const myScore = ref(props.item.myScore ?? "");
const myRemark = ref(props.item.myRemark ?? "");
const visibleOnFrontend = ref(!props.item.hidden);
const saving = ref(false);
const errorMsg = ref("");

function togglePreset(p: string) {
  myScore.value = myScore.value.trim() === p ? "" : p;
}

function errorText(err: unknown): string {
  const resp = (err as { response?: { data?: { detail?: string; title?: string } } })?.response;
  return resp?.data?.detail || resp?.data?.title || (err instanceof Error ? err.message : "保存失败，请重试");
}

async function handleSubmit() {
  if (saving.value) return;
  const score = myScore.value.trim();
  const remark = myRemark.value.trim();
  if (score.length > 20) {
    errorMsg.value = "个人评分不能超过 20 个字符";
    return;
  }
  if (remark.length > 500) {
    errorMsg.value = "我的短评不能超过 500 个字符";
    return;
  }
  saving.value = true;
  errorMsg.value = "";
  try {
    const updated = await saveBangumiMark({
      typeNum: props.item.typeNum,
      mediaId: props.item.id,
      myScore: score,
      myRemark: remark,
      hidden: !visibleOnFrontend.value,
    });
    Toast.success("已保存本地标记");
    emit("saved", updated);
  } catch (err) {
    errorMsg.value = errorText(err);
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <VModal
    :title="`编辑 · ${item.title}`"
    :width="600"
    :layer-closable="false"
    @close="emit('close')"
  >
    <form class="bgm-form" @submit.prevent="handleSubmit">
      <div class="bgm-edit-summary">
        <div class="bgm-edit-cover">
          <img v-if="item.cover" :src="item.cover" :alt="item.title" referrerpolicy="no-referrer" />
        </div>
        <div class="bgm-edit-summary-body">
          <div class="bgm-edit-summary-title">{{ item.title }}</div>
          <div class="bgm-edit-summary-meta">
            <span>{{ item.typeNum === 2 ? "追剧" : "追番" }}</span>
            <span v-if="item.type">{{ item.type }}</span>
            <span v-if="item.area">{{ item.area }}</span>
            <span v-if="item.totalCount">{{ item.totalCount }}</span>
          </div>
          <p v-if="item.des" class="bgm-edit-des">{{ item.des }}</p>
        </div>
      </div>

      <div class="bgm-field">
        <label class="bgm-label" for="bgm-my-score">我的评分</label>
        <input
          id="bgm-my-score"
          v-model="myScore"
          class="bgm-input"
          type="text"
          inputmode="decimal"
          maxlength="20"
          placeholder="输入 0~10 评分或自定义档位，留空清除"
        />
        <div class="bgm-chip-row">
          <button
            v-for="preset in scorePresets"
            :key="preset"
            type="button"
            class="bgm-score-chip"
            :class="{ 'bgm-score-chip--active': myScore.trim() === preset }"
            @click="togglePreset(preset)"
          >
            <IconStar class="bgm-chip-icon" />{{ preset }}
          </button>
        </div>
      </div>

      <div class="bgm-field">
        <div class="bgm-label-row">
          <label class="bgm-label" for="bgm-my-remark">我的短评</label>
          <span class="bgm-counter">{{ myRemark.length }}/500</span>
        </div>
        <textarea
          id="bgm-my-remark"
          v-model="myRemark"
          class="bgm-input bgm-textarea"
          rows="4"
          maxlength="500"
          placeholder="记录观后感、推荐语或给主题访客的备注…"
        ></textarea>
      </div>

      <div class="bgm-switch-card">
        <div class="bgm-switch-text">
          <div class="bgm-switch-title">在主题前台展示</div>
          <div class="bgm-switch-desc">关闭后，此条目不会出现在主题首页小组件、状态计数与 /bangumis 列表中（后台仍保留）。</div>
        </div>
        <input v-model="visibleOnFrontend" type="checkbox" class="bgm-switch" aria-label="在主题前台展示" />
      </div>

      <div class="bgm-persist-note">这些修改保存在本地标记表中，后台同步 B 站数据时不会被覆盖。</div>
      <div v-if="errorMsg" class="bgm-error-box">{{ errorMsg }}</div>
    </form>

    <template #footer>
      <VSpace>
        <VButton type="default" :disabled="saving" @click="emit('close')">取消</VButton>
        <VButton type="primary" :loading="saving" @click="handleSubmit">保存修改</VButton>
      </VSpace>
    </template>
  </VModal>
</template>

<template>
  <div class="settings-text-container">
    <MenuPage>
      <!-- ========== 语料文档 ========== -->
      <MenuItem title="语料文档">
        <template #header>
          <Database :size="20" />
        </template>

        <div class="flex w-full flex-col gap-4">
          <div class="flex items-center justify-between gap-3">
            <p class="text-[11px] text-white/40">
              已导入 {{ docs.length }} 篇 / {{ chunkTotal }} 片段 / 向量模型 {{ modelLabel }}
            </p>
            <button class="btn-sm shrink-0" :disabled="loading" @click="load">
              {{ loading ? "刷新中..." : "刷新" }}
            </button>
          </div>

          <div v-if="loading && docs.length === 0" class="text-xs text-white/40">加载中...</div>

          <div v-else-if="docs.length > 0" class="flex flex-col gap-2">
            <div
              v-for="doc in docs"
              :key="doc.code"
              class="rounded-xl border border-white/10 bg-white/5"
            >
              <div class="flex items-center gap-3 p-3">
                <div class="min-w-0 flex-1">
                  <p class="truncate text-sm text-white/85">{{ doc.title }}</p>
                  <span class="text-[11px] text-white/35"
                    >{{ doc.code }} · {{ doc.category || "未分类" }} · {{ doc.chunkCount }} 片段 ·
                    向量 {{ doc.vectorCount }}</span
                  >
                </div>
                <button class="btn-sm shrink-0" @click="toggleChunks(doc.code)">
                  {{ expandedDoc === doc.code ? "收起" : "切块" }}
                </button>
                <button
                  class="btn-sm shrink-0"
                  :disabled="busyCode === doc.code"
                  @click="reindex(doc.code)"
                >
                  重新索引
                </button>
                <button
                  class="btn-sm shrink-0"
                  :disabled="busyCode === doc.code"
                  @click="removeDoc(doc)"
                >
                  删除
                </button>
              </div>

              <!-- 切块预览：导入后可检索的最小单位，答辩时用来解释「知识从哪一段来」 -->
              <div
                v-if="expandedDoc === doc.code"
                class="border-t border-white/10 px-3 py-2.5"
              >
                <p v-if="chunksLoading" class="text-[11px] text-white/40">读取切块中...</p>
                <div v-else class="flex max-h-72 flex-col gap-2 overflow-y-auto pr-1">
                  <div
                    v-for="chunk in docChunks"
                    :key="chunk.chunkIndex"
                    class="rounded-lg bg-black/20 p-2.5"
                  >
                    <p class="text-[11px] text-white/35">
                      第 {{ chunk.chunkIndex + 1 }} 段 · {{ chunk.charCount }} 字
                    </p>
                    <p class="text-[12px] text-white/75">{{ chunk.heading || "（无标题）" }}</p>
                    <p class="line-clamp-2 text-[11px] leading-relaxed text-white/45">
                      {{ chunk.text }}
                    </p>
                  </div>
                  <p v-if="docChunks.length === 0" class="text-[11px] text-white/40">
                    该文档还没有切块。
                  </p>
                </div>
              </div>
            </div>
          </div>

          <p v-else class="text-xs text-white/40">
            还没有语料。用下面的上传区导入一份 markdown，或运行 scripts/import_knowledge.py。
          </p>
        </div>
      </MenuItem>

      <!-- ========== 上传 Markdown ========== -->
      <MenuItem title="上传 Markdown">
        <template #header>
          <Upload :size="20" />
        </template>

        <div class="flex w-full flex-col gap-3">
          <input v-model="form.code" class="glass-input" placeholder="如 java-jvm-memory，唯一标识" />
          <input v-model="form.title" class="glass-input" placeholder="文档标题" />
          <input v-model="form.category" class="glass-input" placeholder="岗位编码：java / frontend" />
          <input
            ref="fileInput"
            type="file"
            accept=".md,.markdown,text/markdown"
            class="text-xs text-white/60"
            @change="onFileChange"
          />
          <div>
            <button class="btn-sm" :disabled="!canUpload" @click="submit">
              {{ uploading ? "上传中..." : "上传并切分" }}
            </button>
          </div>
          <p class="text-[11px] leading-relaxed text-white/40">
            切分规则与导入脚本一致（按 # / ## 切，超 900 字二次切）；内容没变的片段不会重算向量。
          </p>
        </div>
      </MenuItem>

      <!-- ========== 搜索 ========== -->
      <MenuItem title="搜索">
        <template #header>
          <Search :size="20" />
        </template>

        <div class="flex w-full flex-col gap-3">
          <input
            v-model="query"
            class="glass-input w-full"
            placeholder="输入一个问题，看看会命中哪些片段"
            @keydown.enter="runSearch"
          />
          <div class="flex items-center gap-2">
            <select
              v-model="scope"
              class="glass-input shrink-0 cursor-pointer"
              style="width: 5.5rem"
              title="检索范围：按语料岗位过滤"
            >
              <option value="">全部</option>
              <option value="java">Java</option>
              <option value="frontend">前端</option>
            </select>
            <select
              v-model="mode"
              class="glass-input shrink-0 cursor-pointer"
              style="width: 6rem"
              title="混合 = 向量 + 关键词融合；关键词 = 纯字面匹配；语义 = 纯向量"
            >
              <option value="hybrid">混合</option>
              <option value="bm25">关键词</option>
              <option value="vector">语义</option>
            </select>
            <label
              class="flex shrink-0 cursor-pointer items-center gap-1 text-[11px] text-white/50"
              title="调试用：展示未过注入阈值的候选；不影响对话里的实际注入"
            >
              <input v-model="loose" type="checkbox" />
              放开门槛
            </label>
            <button
              class="btn-sm ml-auto shrink-0"
              :disabled="searching || !query.trim()"
              @click="runSearch"
            >
              {{ searching ? "检索中..." : "搜索" }}
            </button>
          </div>
          <p class="text-[11px] leading-relaxed text-white/35">
            {{
              loose
                ? "调试模式：展示所有候选（含未过注入阈值的）；对话注入仍按 BM25 ≥ 8 / 向量 ≥ 0.30 过滤。"
                : "严格模式：只展示会真正注入的片段（BM25 ≥ 8 或向量 ≥ 0.30）。"
            }}
          </p>

          <p v-if="result" class="text-[11px] text-white/40">
            检索范围 {{ result.scopeSize }} 个片段
          </p>

          <div v-if="result && result.hits.length > 0" class="flex flex-col gap-2">
            <div
              v-for="hit in result.hits"
              :key="hit.chunkId"
              class="rounded-xl border border-white/10 bg-black/20 p-3"
            >
              <p class="text-[11px] text-white/35">
                第 {{ hit.chunkIndex + 1 }} 段 · {{ hit.docCode }} · {{ hit.docTitle }}
              </p>
              <p class="text-sm text-white/85">{{ hit.heading }}</p>
              <p class="line-clamp-3 text-[12px] leading-relaxed text-white/50">{{ hit.text }}</p>
              <span class="text-[11px] text-white/35"
                >RRF {{ hit.score.toFixed(4) }} · 向量 {{ hit.vectorScore.toFixed(3) }} · BM25
                {{ hit.bm25Score.toFixed(2) }}</span
              >
            </div>
          </div>

          <p v-else-if="result" class="text-xs text-white/40">
            没有命中（低于阈值就不注入，这是设计如此）。
          </p>
        </div>
      </MenuItem>
    </MenuPage>
  </div>
</template>

<script setup lang="ts">
/**
 * 知识库设置页（K5）：文档列表 / 上传 markdown / 试搜。
 *
 * 三个区块各占一个 MenuItem，排版沿用 SettingsText.vue 的容器 + 分组写法；
 * 视觉只用项目已有的 btn-sm / glass-input / 玻璃卡片，不引入新色值。
 */
import { computed, onMounted, reactive, ref } from "vue";
import { Database, Search, Upload } from "@lucide/vue";
import { MenuItem, MenuPage } from "../../ui";
import { notify } from "../../../store/appStore";
import { alertDialog, confirmDialog } from "../../../store/dialogStore";
import {
  deleteKnowledgeDoc,
  listDocChunks,
  listKnowledgeDocs,
  reindexDoc,
  searchKnowledge,
  uploadMarkdown,
  type KnowledgeChunkView,
  type KnowledgeDocView,
  type KnowledgeSearchResult,
} from "../../../api/knowledge";

// ---------- 语料文档 ----------

const docs = ref<KnowledgeDocView[]>([]);
const loading = ref(false);
/** 正在重建/删除的文档 code（同一时刻只允许一个文档操作） */
const busyCode = ref("");

const chunkTotal = computed(() => docs.value.reduce((sum, doc) => sum + doc.chunkCount, 0));
const modelLabel = computed(() => docs.value.find((doc) => doc.model)?.model ?? "—");

// ---------- 切块预览 ----------

/** 当前展开的文档 code；空串 = 全部收起 */
const expandedDoc = ref("");
const docChunks = ref<KnowledgeChunkView[]>([]);
const chunksLoading = ref(false);

const toggleChunks = async (code: string) => {
  if (expandedDoc.value === code) {
    expandedDoc.value = "";
    return;
  }
  expandedDoc.value = code;
  docChunks.value = [];
  chunksLoading.value = true;
  try {
    const chunks = await listDocChunks(code);
    // 请求期间可能又点了别的文档，只在仍然展开它时才写回
    if (expandedDoc.value === code) {
      docChunks.value = chunks;
    }
  } catch (e) {
    expandedDoc.value = "";
    void alertDialog("读取切块失败", e instanceof Error ? e.message : String(e));
  } finally {
    chunksLoading.value = false;
  }
};

const load = async () => {
  loading.value = true;
  try {
    docs.value = await listKnowledgeDocs();
  } catch (e) {
    docs.value = [];
    void alertDialog("读取知识库失败", e instanceof Error ? e.message : String(e));
  } finally {
    loading.value = false;
  }
};

const reindex = async (code: string) => {
  if (busyCode.value) return;
  busyCode.value = code;
  try {
    const result = await reindexDoc(code);
    notify(`已重建 ${result.count} 个向量`);
    await load();
  } catch (e) {
    void alertDialog("重建向量失败", e instanceof Error ? e.message : String(e));
  } finally {
    busyCode.value = "";
  }
};

const removeDoc = async (doc: KnowledgeDocView) => {
  if (busyCode.value) return;
  const ok = await confirmDialog(
    "删除语料文档",
    `确定删除「${doc.title}」吗？该文档的片段与向量会一并清理，挂载了它的考官将不再检索到这份语料。`,
  );
  if (!ok) return;
  busyCode.value = doc.code;
  try {
    await deleteKnowledgeDoc(doc.code);
    notify(`已删除 ${doc.title}`);
    await load();
  } catch (e) {
    void alertDialog("删除文档失败", e instanceof Error ? e.message : String(e));
  } finally {
    busyCode.value = "";
  }
};

// ---------- 上传 Markdown ----------

const form = reactive({ code: "", title: "", category: "" });
const file = ref<File | null>(null);
const fileInput = ref<HTMLInputElement | null>(null);
const uploading = ref(false);

const canUpload = computed(
  () => Boolean(file.value) && form.code.trim() !== "" && !uploading.value,
);

function onFileChange(event: Event) {
  const input = event.target as HTMLInputElement;
  file.value = input.files?.[0] ?? null;
}

const submit = async () => {
  const picked = file.value;
  if (!picked || !form.code.trim() || uploading.value) return;
  uploading.value = true;
  try {
    const markdown = await picked.text();
    const result = await uploadMarkdown(form.code.trim(), {
      title: form.title.trim() || undefined,
      category: form.category.trim() || undefined,
      sourcePath: picked.name,
      markdown,
    });
    notify(`已导入 ${result.count} 片段（新增 ${result.inserted} / 复用 ${result.reused}）`);
    // 清空表单：文件框的值只能直接改 DOM 才能重置
    form.code = "";
    form.title = "";
    form.category = "";
    file.value = null;
    if (fileInput.value) fileInput.value.value = "";
    await load();
  } catch (e) {
    void alertDialog("导入失败", e instanceof Error ? e.message : String(e));
  } finally {
    uploading.value = false;
  }
};

// ---------- 搜索 ----------

const query = ref("");
/** 检索范围：空串 = 全部岗位，否则按语料 category 过滤 */
const scope = ref<"" | "java" | "frontend">("");
const mode = ref<"hybrid" | "bm25" | "vector">("hybrid");
/**
 * 调试开关：勾选后放开阈值，展示所有候选（含未过注入门槛的）。
 *
 * <p>默认 false —— 设置页首先要回答的是「这段语料会不会真的被注入」，
 * 默认显示真实注入结果才对得上对话里的行为；要排查「为什么没命中」时
 * 再手动勾上，此时页面会明确标注「调试模式」。
 */
const loose = ref(false);
const searching = ref(false);
const result = ref<KnowledgeSearchResult | null>(null);

const runSearch = async () => {
  const q = query.value.trim();
  if (!q || searching.value) return;
  searching.value = true;
  try {
    result.value = await searchKnowledge(q, {
      mode: mode.value,
      jobCode: scope.value || undefined,
      minBm25: loose.value ? -1 : undefined,
      minVector: loose.value ? -1 : undefined,
    });
  } catch (e) {
    result.value = null;
    void alertDialog("检索失败", e instanceof Error ? e.message : String(e));
  } finally {
    searching.value = false;
  }
};

onMounted(() => {
  void load();
});
</script>

<style scoped>
.settings-text-container {
  position: relative;
  width: 100%;
  height: 100%;
}
</style>

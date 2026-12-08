/**
 * 对话 API（规格 B3-BE §4.1）。
 *
 * 只用 fetch：SSE 用 POST，EventSource 不支持 POST，所以自己按 `\n\n` 切块解析。
 * 后端走 vite 的 /api 代理，前端不接触 API Key。
 */

/** `ai:reply` 的 data，字段与后端 ReplyEvent 一一对应。 */
export interface ReplyEvent {
  type: string;
  isFinal: boolean;
  duration: number;
  message: string;
  originalMessage: string;
  emotion: string;
  originalTag: string;
  motionText?: string;
  character: string;
  displayName: string;
  displaySubtitle: string;
  userMessageSeq?: number;
  /** 说话角色：0 = 求职者、N = 面试官 id、null = 旁白（后端 ReplyEvent.senderRoleId） */
  senderRoleId?: number | string | null;
  /**
   * 本句台词的落库 seq，前端用它把 `ai:voice` 的语音对上这一句（与 VoiceEvent.seq 同源）。
   * 剧本链路后端填 null，故可空。
   */
  seq?: number;
}

/** `ai:voice` 的 data（后端 VoiceEvent）：某一句台词的语音合成结果。 */
export interface VoiceEvent {
  type: string;
  /** 对应台词的落库 seq，与 `ai:reply.seq` 同源 */
  seq: number;
  /** `GET /api/speech/audio/{name}`，内容指纹命名、可缓存 */
  voiceUrl: string;
}

/** 一条 SSE 事件（event 名 + 已解析的 data）。 */
export interface StreamEvent {
  event: string;
  data: any;
}

export interface CreateSessionPayload {
  interviewerCode: string;
  jobId: string;
  /** 指定剧本编码（后端 CreateSessionRequest.scriptCode）；留空则建纯自由会话，要演剧本再调 startScript */
  scriptCode?: string;
  /** 专项训练：维度 code / 名称 / 当天要点；从练习计划进入剧本面试时带上 */
  focusCode?: string;
  focusLabel?: string;
  focusBrief?: string;
}

export interface CreateSessionResult {
  sessionId: number;
  interviewer: { code: string; name: string; displayRole: string; emotion: string };
  opening: { message: string; emotion: string; seq: number };
  systemPromptLength: number;
}

export interface SessionMessage {
  seq: number;
  role: string;
  content: string;
  emotion: string | null;
  action: string | null;
  originalTag: string | null;
  /** 说话角色：0 = 玩家、N = 角色 id、null = 旁白 / system（对齐 line.sender_role_id） */
  senderRoleId: number | null;
  /** 本轮最终句的思考链；其余行 null（对齐 line.thinking） */
  thinking: string | null;
  /** 玩家说的是哪个身份（对齐 line.identity_id），非玩家行 null */
  identityId: string | null;
  /** 历史里显示成谁说的（对齐 line.display_name）；玩家行必填，旁白 / system 行 null */
  displayName: string | null;
  /** 本场第几条用户消息（1-based，只对 role=user 有值）；批次 8 的回溯按钮用它定位 */
  userMessageSeq: number | null;
}

/**
 * 舞台媒体快照（`interview_session.media_state`，issue #13）。
 *
 * 字段名与后端 `MediaStateStore` 写出的 JSON、以及 SSE payload 的 camelCase 一致，
 * 前端不需要第二套映射。空字段表示「该阶段没下发过这类事件」。
 */
export interface SessionMediaState {
  background?: { imagePath: string; transition: number } | null;
  backgroundEffect?: { effect: string } | null;
  music?: { musicPath: string; playbackSpeed?: number; playing?: boolean } | null;
  /** 一次性音效只记录最后一条，**不恢复**（刷新重放会凭空多一声） */
  sound?: { soundPath: string; at: number } | null;
  ambient?: Array<{
    ambientPath: string;
    volume?: number;
    loop?: boolean;
    fade?: boolean;
  }> | null;
  presentPic?: { imagePath: string; scale?: number } | null;
}

/** `GET /api/sessions/{id}` 的返回体（规格 S4 §改动1-4）。
 *
 *  `messages` 不在此规格的字段清单里，但后端 `SessionDetailView` 确实带它，
 *  且规格「改动 4 · 3」要用 `detail.messages` 判断场次是否全新，故补上。 */
export interface SessionDetail {
  id: number;
  title: string;
  status: string;
  score: number | null;
  jobCode: string;
  currentChapter: string;
  eventSequence: number;
  /** 已绑定的剧本编码；null = 自由对话场次（没调过 /script/start 或已 /script/stop） */
  scriptCode: string | null;
  interviewerCode: string;
  messages: SessionMessage[];
  /** 舞台媒体快照；null = 这场从没下发过媒体事件 */
  mediaState: SessionMediaState | null;
}

/** 自由面试当前题目（后端 `interview_question` 的展示字段，不含参考要点）。 */
export interface FreeQuestion {
  id: number;
  kp: string;
  type: string;
  difficulty: string;
  text: string;
}

/**
 * 自由面试状态（后端 `FreeStateView`，issue #11）。
 *
 * `GET /api/sessions/{id}/free-state` 与 SSE `ai:question` 的 data 是同一个结构，
 * 后者多一个 `changed`（本次是否换了岗位 / 换了题）。
 */
export interface FreeState {
  free: boolean;
  jobCode: string | null;
  jobName: string | null;
  /** 本场已抽中的题目数（含正在聊的这道） */
  askedCount: number;
  /** 该岗位题库总数 */
  questionCount: number;
  question: FreeQuestion | null;
  changed?: boolean;
}

/** 自由面试状态：刷新 / 重进房间时恢复「岗位 + 第几题」抬头。 */
export async function fetchFreeState(sessionId: number): Promise<FreeState> {
  const response = await fetch(`/api/sessions/${sessionId}/free-state`);
  if (!response.ok) {
    throw new Error(`fetchFreeState 失败：HTTP ${response.status}`);
  }
  return (await response.json()) as FreeState;
}

/**
 * 面试印象（后端 `ImpressionView`）：`GET /api/sessions/{id}/impression`
 * 与 SSE `ai:impression` 的 data 是同一个结构。
 *
 * <p>正面 / 负面各六维，`*Deltas` 是本次评估的增量，`reason` 是评估依据。
 */
export interface ImpressionView {
  roleId: number;
  evaluated: boolean;
  evaluatedUserCount: number;
  positive: Record<string, number>;
  negative: Record<string, number>;
  positiveDeltas: Record<string, number>;
  negativeDeltas: Record<string, number>;
  reason: string;
}

/** 面试印象：刷新 / 重进房间时恢复（未评估时六维全 0 且 evaluated=false）。 */
export async function fetchImpression(sessionId: number): Promise<ImpressionView> {
  const response = await fetch(`/api/sessions/${sessionId}/impression`);
  if (!response.ok) {
    throw new Error(`fetchImpression 失败：HTTP ${response.status}`);
  }
  return (await response.json()) as ImpressionView;
}

/** `script:narration` 的 data（字段名照抄后端 SseEventSink，不许改）。 */
export interface ScriptNarrationEvent {
  text: string;
}

/** `script:input` 的 data。 */
export interface ScriptInputEvent {
  hint: string;
}

/** `script:modify-character` 的 data（ModifyCharacterPayload，字段名照后端 record）。 */
export interface ScriptModifyCharacterEvent {
  /** 说话角色标识；MAIN 已被后端解析成本场面试官 code */
  characterId?: string | null;
  emotion?: string | null;
  /** show_character / hide_character，缺省不改舞台 */
  action?: string | null;
  /** 变更之后的在场角色（多槽位渲染的唯一真相源） */
  presentRoles?: string[] | null;
  /** 转场时长（秒）；后端当前不下发，缺省按原版 0.5s */
  duration?: number | null;
}

/** `script:chapter-change` 的 data。 */
export interface ScriptChapterChangeEvent {
  code: string;
  name: string;
}

/** `script:progress` 的 data。 */
export interface ScriptProgressEvent {
  chapter: string;
  eventIndex: number;
  lineCount: number;
  vars: Record<string, unknown>;
}

// ─────────────── 剧本舞台事件（规格 B7 任务二） ───────────────
// 事件名照抄 LingChat responses.rs:14-28 的 event_names；payload 全部 serde
// `rename_all = "camelCase"`，字段名以 responses.rs 各 struct 为唯一真相源。

/** 本批新增的 8 个剧本舞台事件名（顺序与 spec 一致，一个都不许改）。 */
export const SCRIPT_STAGE_EVENTS = [
  "script:player",
  "script:background",
  "script:background-effect",
  "script:music",
  "script:sound",
  "script:ambient",
  "script:present-pic",
  "script:choice",
] as const;

/** 8 个舞台事件名之一。 */
export type ScriptStageEvent = (typeof SCRIPT_STAGE_EVENTS)[number];

/** 已登记的剧本事件全集（含 S4 那批），用于 parseSseStream 的漂移告警。 */
const KNOWN_SCRIPT_EVENTS = new Set<string>([
  ...SCRIPT_STAGE_EVENTS,
  "script:narration",
  "script:input",
  "script:modify-character",
  "script:chapter-change",
  "script:progress",
  "script:end",
]);

/** `script:player` 的 data（PlayerPayload）。 */
export interface ScriptPlayerPayload {
  text: string;
  displayName?: string;
  duration?: number;
}

/** `script:background` 的 data（BackgroundPayload）。 */
export interface ScriptBackgroundPayload {
  imagePath: string;
  /** 转场时长（秒） */
  transition: number;
  duration?: number;
}

/** `script:background-effect` 的 data（BackgroundEffectPayload）。 */
export interface ScriptBackgroundEffectPayload {
  effect: string;
  duration?: number;
}

/** `script:music` 的 data（MusicPayload）。 */
export interface ScriptMusicPayload {
  musicPath: string;
  /** 播放速度倍率（1.0 原速），缺省按 1.0 处理 */
  playbackSpeed?: number;
  duration?: number;
}

/** `script:sound` 的 data（SoundPayload）。 */
export interface ScriptSoundPayload {
  soundPath: string;
  duration?: number;
}

/** `script:ambient` 的 data（AmbientPayload）。 */
export interface ScriptAmbientPayload {
  ambientPath: string;
  /** 单轨音量 0-100，缺省 100 */
  volume?: number;
  /** 是否循环，缺省 true（后端字段名就叫 loop） */
  loop?: boolean;
  /** true = 淡出停止该轨（ambientPath 为空则全部停止） */
  stop?: boolean;
  /** 是否淡入淡出，缺省 true */
  fade?: boolean;
  duration?: number;
}

/** `script:present-pic` 的 data（PresentPicPayload）。 */
export interface ScriptPresentPicPayload {
  imagePath: string;
  /** 缩放倍率，缺省 1 */
  scale?: number;
  duration?: number;
}

/** `script:choice` 的单个选项（ChoiceItem）：条件不满足时 disabled + reason=lock_hint。 */
export interface ScriptChoiceItem {
  text: string;
  disabled: boolean;
  reason?: string;
}

/** `script:choice` 的 data（ChoicePayload）。 */
export interface ScriptChoicePayload {
  choices: ScriptChoiceItem[];
  /** true 时玩家可在输入框自由作答（后端会把文本转投给 choice 匹配） */
  allowFree: boolean;
  duration?: number;
}

/** 后端是否活着（规格 §4.2 的分支条件）；1.5s 内没响应就当没起。 */
export async function isBackendUp(timeoutMs = 1500): Promise<boolean> {
  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), timeoutMs);
  try {
    const response = await fetch("/api/health", { signal: controller.signal });
    return response.ok;
  } catch {
    return false;
  } finally {
    window.clearTimeout(timer);
  }
}

/** 建会话：system 串在这个接口里拼一次并落库。 */
export async function createSession(payload: CreateSessionPayload): Promise<CreateSessionResult> {
  const response = await fetch("/api/sessions", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(payload),
  });
  if (!response.ok) {
    throw new Error(`createSession 失败：HTTP ${response.status}`);
  }
  return (await response.json()) as CreateSessionResult;
}

/** 拉历史消息（刷新恢复用）。 */
export async function fetchMessages(sessionId: number, afterSeq = 0): Promise<SessionMessage[]> {
  const response = await fetch(`/api/sessions/${sessionId}/messages?afterSeq=${afterSeq}`);
  if (!response.ok) {
    throw new Error(`fetchMessages 失败：HTTP ${response.status}`);
  }
  return (await response.json()) as SessionMessage[];
}

/** 拉场次详情（剧本进度 / 已落库台词，刷新续跑用）。 */
export async function fetchSessionDetail(sessionId: number): Promise<SessionDetail> {
  const response = await fetch(`/api/sessions/${sessionId}`);
  if (!response.ok) {
    throw new Error(`fetchSessionDetail 失败：HTTP ${response.status}`);
  }
  return (await response.json()) as SessionDetail;
}

// ───────────────────── 回复长度档位（issue #16 A4） ─────────────────────

/**
 * 回复台词数量档位，对应后端 `ReplyLengthMode`。
 *
 * <p>三档语义（后端逐字对齐原版 `utils/prompt.rs:398-507`）：
 * <ul>
 *   <li>{@code short}：1~2 句</li>
 *   <li>{@code normal}：3~5 句（默认）</li>
 *   <li>{@code free}：不限制</li>
 * </ul>
 *
 * <p>只在自由对话生效：原版 `reply_length_adjustable()` 的第一个条件就是「不在剧本里」
 * （`script_status.is_none()`），剧本节奏是作者写死的，切档位没有意义。
 */
export type ReplyLengthMode = "short" | "normal" | "free";

/** 档位的中文标签与说明，房间页与设置页共用同一份文案。 */
export const REPLY_LENGTH_LABELS: Record<ReplyLengthMode, { label: string; hint: string }> = {
  short: { label: "短", hint: "每次回复 1~2 句" },
  normal: { label: "正常", hint: "每次回复 3~5 句" },
  free: { label: "自由", hint: "不限制台词数量" },
};

/**
 * 读当前档位。
 *
 * @returns 档位；试玩会话返回 `null`（试玩结束时状态会整体还原，读档位没有意义）
 */
export async function fetchReplyLengthMode(sessionId: number): Promise<ReplyLengthMode | null> {
  const response = await fetch(`/api/chat/sessions/${sessionId}/reply-length-mode`);
  if (!response.ok) {
    throw new Error(`fetchReplyLengthMode 失败：HTTP ${response.status}`);
  }
  const body = (await response.json()) as { mode: string | null };
  return (body.mode as ReplyLengthMode | null) ?? null;
}

/**
 * 改档位。
 *
 * <p>后端会在下一轮生成前插入一条一次性 system 提示（不落库、不写历史），
 * 所以改完不会立刻生效在当前正在播放的那一句上，而是影响下一次回复。
 *
 * @throws Error 非法档位（400）或试玩会话（409），消息里带后端中文原因
 */
export async function saveReplyLengthMode(
  sessionId: number,
  mode: ReplyLengthMode,
): Promise<ReplyLengthMode> {
  const response = await fetch(`/api/chat/sessions/${sessionId}/reply-length-mode`, {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ mode }),
  });
  if (!response.ok) {
    const detail = await readErrorDetail(response);
    throw new Error(detail ?? `saveReplyLengthMode 失败：HTTP ${response.status}`);
  }
  const body = (await response.json()) as { mode: string };
  return body.mode as ReplyLengthMode;
}

/** 从 ProblemDetail 里取 `detail`；读不到返回 null，由调用方退回状态码。 */
async function readErrorDetail(response: Response): Promise<string | null> {
  try {
    const text = await response.text();
    if (!text) return null;
    try {
      const body = JSON.parse(text) as { detail?: string; message?: string; error?: string };
      return body.detail ?? body.message ?? body.error ?? null;
    } catch {
      return text.slice(0, 200);
    }
  } catch {
    return null;
  }
}

/** `POST /api/sessions/{id}/finish` 的返回体（规格 S5 改动 4）。 */
export interface FinishResult {
  id: number;
  status: string;
  score: number | null;
}

/** `GET /api/sessions` 的列表项（规格 S5 改动 4）。 */
export interface SessionSummary {
  id: number;
  title: string;
  status: string;
  score: number | null;
  jobCode: string;
  scriptCode: string | null;
  interviewerCode: string;
  startedAt: string | null;
  endedAt: string | null;
  /** 候选人有效回答条数（排除旁白 / 剧情提示）；后端算好直接给 */
  questionCount?: number | null;
  /** 本场时长（分钟，截断取整）；未结束的场次为 null，不足 1 分钟为 0 */
  durationMinutes?: number | null;
}

/** 结束场次并取回后端算出的总分（规格 S5 改动 4）。 */
export async function finishSession(sessionId: number): Promise<FinishResult> {
  const response = await fetch(`/api/sessions/${sessionId}/finish`, { method: "POST" });
  if (!response.ok) {
    throw new Error(`finishSession 失败：HTTP ${response.status}`);
  }
  return (await response.json()) as FinishResult;
}

/** 拉场次列表；`status` 为空则不过滤（规格 S5 改动 4）。 */
export async function fetchSessions(status?: string): Promise<SessionSummary[]> {
  const response = await fetch(`/api/sessions${status ? `?status=${status}` : ""}`);
  if (!response.ok) {
    throw new Error(`fetchSessions 失败：HTTP ${response.status}`);
  }
  return (await response.json()) as SessionSummary[];
}

/** 删除一场后端面试（连带台词与评估），记录页批量删除用。 */
export async function deleteSession(sessionId: number): Promise<void> {
  const response = await fetch(`/api/sessions/${sessionId}`, { method: "DELETE" });
  if (!response.ok && response.status !== 404) {
    throw new Error(`deleteSession 失败：HTTP ${response.status}`);
  }
}

/**
 * 回溯对话：删掉第 `seq` 条用户消息及其之后的全部台词，返回剩余台词。
 *
 * 对齐上游 `rollback_conversation`（`api/chat.rs:502`）：截断含锚点那条用户消息本身，
 * 玩家才能把这句话重说一遍。后端会等生成锁，正在生成时回 409。
 */
export async function rollbackConversation(
  sessionId: number,
  seq: number,
): Promise<SessionMessage[]> {
  const response = await fetch(`/api/sessions/${sessionId}/rollback?seq=${seq}`, {
    method: "POST",
  });
  if (!response.ok) {
    throw new Error(`rollbackConversation 失败：HTTP ${response.status}`);
  }
  return (await response.json()) as SessionMessage[];
}

/** 解析一个 SSE 块：`event: xxx\ndata: {...}`。 */
function parseEvent(raw: string): StreamEvent | null {
  let event = "message";
  const dataLines: string[] = [];
  for (const line of raw.split("\n")) {
    if (line.startsWith("event:")) {
      event = line.slice(6).trim();
    } else if (line.startsWith("data:")) {
      dataLines.push(line.slice(5).trim());
    }
  }
  if (!dataLines.length) return null;
  const text = dataLines.join("\n");
  try {
    return { event, data: JSON.parse(text) };
  } catch {
    return { event, data: text };
  }
}

/**
 * 读 SSE 响应体，按 `\n\n` 切块并逐条 yield。
 *
 * 调用方需先做 `!response.ok || !response.body → throw`，这里只负责解析。
 */
async function* parseSseStream(response: Response): AsyncGenerator<StreamEvent> {
  if (!response.body) return;

  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";

  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      // SSE 允许 \r\n；payload 里的 \r 一定被转义，直接抹掉最省事
      buffer += decoder.decode(value, { stream: true }).replace(/\r/g, "");
      let boundary = buffer.indexOf("\n\n");
      while (boundary >= 0) {
        const raw = buffer.slice(0, boundary);
        buffer = buffer.slice(boundary + 2);
        const parsed = parseEvent(raw);
        if (parsed) {
          // 剧本事件在此登记：SCRIPT_STAGE_EVENTS 是 B7 任务二的 8 个舞台事件，
          // 解析层只认名不改 data（字段见各 Payload 接口），逐条原样透传给 store。
          // 名字对不上说明两端契约漂移，出声而不是静默丢掉。
          if (parsed.event.startsWith("script:") && !KNOWN_SCRIPT_EVENTS.has(parsed.event)) {
            console.warn("[chat] 未登记的剧本事件", parsed.event);
          }
          yield parsed;
        }
        boundary = buffer.indexOf("\n\n");
      }
    }
    const tail = parseEvent(buffer);
    if (tail) yield tail;
  } finally {
    reader.releaseLock();
  }
}

/**
 * 发一条消息，逐条 yield SSE 事件（ai:thinking / ai:reply / status:reset / ai:error）。
 *
 * 这是**自由对话**入口（原版 `api/chat.rs` 的 send_chat_message）：只跟模型聊，
 * 不推进剧本。剧本的推进与输入走下面的 startScript / submitScriptInput。
 *
 * 注意：generator 在返回前一直持有连接，调用方 `for await` 读完即结束。
 */
export async function* sendMessage(sessionId: number, text: string): AsyncGenerator<StreamEvent> {
  const response = await fetch(`/api/sessions/${sessionId}/messages`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ text }),
  });
  if (!response.ok || !response.body) {
    throw new Error(`sendMessage 失败：HTTP ${response.status}`);
  }

  yield* parseSseStream(response);
}

/**
 * 开演剧本，逐条 yield SSE 事件（原版 `api/script.rs` 的 start_script）。
 *
 * 后端先把场次绑到该剧本、进度归零，再从章节首事件跑到第一个阻塞点。
 * 事件序（实测）：script:chapter-change → script:progress → script:narration →
 * script:progress → ai:thinking → ai:reply×N → status:reset → script:progress → script:input。
 *
 * `fromChapter` 有值 = 从该章开演（原版 `editor_start_preview` 的 `from_chapter` 同语义，
 * 后端 ScriptStartRequest.fromChapter）；不传则从剧本的 intro_chapter 开始。
 */
export async function* startScript(
  sessionId: number,
  scriptCode: string,
  fromChapter?: string,
): AsyncGenerator<StreamEvent> {
  const body: { scriptCode: string; fromChapter?: string } = { scriptCode };
  // 空值不下发该键：后端把 null/空串都当「从 intro_chapter 开始」，但别让契约多出一种写法
  if (fromChapter) body.fromChapter = fromChapter;
  const response = await fetch(`/api/sessions/${sessionId}/script/start`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
  if (!response.ok || !response.body) {
    throw new Error(`startScript 失败：HTTP ${response.status}`);
  }

  yield* parseSseStream(response);
}

/** 收演剧本、回到自由对话（解绑 script_id、清空进度与变量）；没有事件流。 */
export async function stopScript(sessionId: number): Promise<void> {
  const response = await fetch(`/api/sessions/${sessionId}/script/stop`, { method: "POST" });
  if (!response.ok) {
    throw new Error(`stopScript 失败：HTTP ${response.status}`);
  }
}

/**
 * 剧本输入框提交（原版 script_submit_input）。
 *
 * 后端只在「确实有事件在等输入」时接受；否则回一个 `ai:error`（不落用户台词、不推进进度）。
 */
export async function* submitScriptInput(
  sessionId: number,
  text: string,
): AsyncGenerator<StreamEvent> {
  const response = await fetch(`/api/sessions/${sessionId}/script/input`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ text }),
  });
  if (!response.ok || !response.body) {
    throw new Error(`submitScriptInput 失败：HTTP ${response.status}`);
  }

  yield* parseSseStream(response);
}

/** 选项点击（原版 script_submit_choice）：强制按选项文本匹配，不受 allowFree 限制。 */
export async function* submitScriptChoice(
  sessionId: number,
  choice: string,
): AsyncGenerator<StreamEvent> {
  const response = await fetch(`/api/sessions/${sessionId}/script/choice`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ choice }),
  });
  if (!response.ok || !response.body) {
    throw new Error(`submitScriptChoice 失败：HTTP ${response.status}`);
  }

  yield* parseSseStream(response);
}

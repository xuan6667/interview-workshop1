package cn.edu.zjut.interview.engine;

import cn.edu.zjut.interview.domain.InterviewSession;
import cn.edu.zjut.interview.domain.WorldbookBook;
import cn.edu.zjut.interview.domain.WorldbookEntry;
import cn.edu.zjut.interview.dto.CreateSessionRequest;
import cn.edu.zjut.interview.dto.ReplyEvent;
import cn.edu.zjut.interview.engine.events.AiDialogueEvent;
import cn.edu.zjut.interview.llm.LlmClient;
import cn.edu.zjut.interview.llm.LlmMessage;
import cn.edu.zjut.interview.repository.InterviewSessionRepository;
import cn.edu.zjut.interview.repository.WorldbookBookRepository;
import cn.edu.zjut.interview.repository.WorldbookEntryRepository;
import cn.edu.zjut.interview.service.ChatService;
import cn.edu.zjut.interview.worldbook.WorldbookInjector;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

/**
 * 剧本链路的 worldbook 注入（issue #1）。
 *
 * <p>为什么单开这个用例：世界书接了两条互相独立的生成链路——
 * 自由对话走 {@code ChatService}（已有 {@code FreeInterviewChatTest} 覆盖），
 * 剧本走 {@code InterviewEngine → AiDialogueEvent → DialogueWriter}。
 * 后者是答辩演示的主路径，但此前<b>没有任何测试</b>证明它真的注入了。
 * 只改 {@code ChatService} 时剧本链路会静默不注入，本用例就是防这个回归。
 *
 * <p>验证手法：给 LLM 打桩，用 {@link ArgumentCaptor} 抓住它实际收到的
 * {@code messages}，断言 system 里有世界书的 always 条目。单测 loader 只能证明
 * 「表 → Worldbook」对，不能证明「Worldbook → 真正发给模型的 prompt」对。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class WorldbookInjectionTest {

    /** 专属岗位码，避免与真实种子（java / frontend）的书撞车。 */
    private static final String JOB = "inject-test-job";
    private static final String ALWAYS_TEXT = "这是本岗位的固定背景：做企业级 SaaS";

    @Autowired
    private ChatService chatService;
    @Autowired
    private InterviewSessionRepository sessionRepository;
    @Autowired
    private WorldbookBookRepository bookRepository;
    @Autowired
    private WorldbookEntryRepository entryRepository;
    @Autowired
    private WorldbookInjector worldbookInjector;
    @Autowired
    private cn.edu.zjut.interview.repository.InterviewMessageRepository messageRepository;
    @Autowired
    private cn.edu.zjut.interview.repository.InterviewChapterRepository chapterRepository;
    @Autowired
    private cn.edu.zjut.interview.repository.InterviewerRepository interviewerRepository;

    @MockBean
    private LlmClient llmClient;

    private final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void 清理本类造的书() {
        for (WorldbookBook book : bookRepository.findByJobCodeOrderBySortOrderAscCodeAsc(JOB)) {
            entryRepository.deleteAll(entryRepository.findByBookIdOrderBySortOrderAscIdAsc(book.getId()));
            bookRepository.deleteById(book.getId());
        }
    }

    /**
     * 剧本 {@code ai_dialogue}：always 条目必须进 LLM 收到的 system。
     *
     * <p>{@code ai_dialogue} 的 {@code userInput} 传 null（prompt 是旁白、不是玩家原话），
     * 所以 keyword 条目不会触发——设计如此，不是缺陷。
     */
    @Test
    void 剧本ai_dialogue链路注入always条目() throws Exception {
        seedBookWithAlwaysEntry();
        stubLlm("好的，请介绍一下你的项目。");

        Long sessionId = chatService.createSession(
                new CreateSessionRequest("strict", JOB, null)).sessionId();
        InterviewSession session = sessionRepository.findById(sessionId).orElseThrow();

        new AiDialogueEvent().execute(contextOf(session, "说说你的项目经历"));

        String system = systemOf(captureMessages());
        assertTrue(system.contains(ALWAYS_TEXT),
                "剧本 ai_dialogue 的 system 应包含世界书 always 条目");
        assertTrue(system.contains("[世界书参考资料]"), "注入块要有抬头");
    }

    /**
     * 反向验证：岗位没有世界书时，不该凭空出现注入块。
     *
     * <p>防的是「注入器无条件追加固定文案」这类实现错误——那种错误会让
     * 所有场次的 system 都变长，但只有正例断言的话仍然会通过。
     */
    @Test
    void 无世界书的岗位不注入() throws Exception {
        stubLlm("好。");

        Long sessionId = chatService.createSession(
                new CreateSessionRequest("strict", "no-worldbook-job", null)).sessionId();
        InterviewSession session = sessionRepository.findById(sessionId).orElseThrow();

        new AiDialogueEvent().execute(contextOf(session, "随便问点什么"));

        String system = systemOf(captureMessages());
        assertFalse(system.contains("[世界书参考资料]"),
                "岗位没有世界书时不该出现注入块");
    }

    /**
     * 注入内容不落库：请求副本里的世界书文本不能出现在台词表里。
     *
     * <p>这是世界书的三条铁律之一（「随本轮上下文进，不写回记忆」）。
     * 违反的表现是历史消息越来越长、每轮都重复注入一遍。
     */
    @Test
    void 注入内容不写回台词表() throws Exception {
        seedBookWithAlwaysEntry();
        stubLlm("好的。");

        Long sessionId = chatService.createSession(
                new CreateSessionRequest("strict", JOB, null)).sessionId();
        InterviewSession session = sessionRepository.findById(sessionId).orElseThrow();

        new AiDialogueEvent().execute(contextOf(session, "随便聊聊"));

        List<cn.edu.zjut.interview.domain.InterviewMessage> messages =
                messageRepository.findBySessionIdOrderBySeqAsc(sessionId);
        for (var message : messages) {
            String content = message.getContent() == null ? "" : message.getContent();
            assertFalse(content.contains(ALWAYS_TEXT),
                    "世界书内容不该落进台词表（message seq=" + message.getSeq() + "）");
        }
    }

    // ───────────────────────── 工具 ─────────────────────────

    private void seedBookWithAlwaysEntry() {
        WorldbookBook book = new WorldbookBook();
        book.setCode(JOB);
        book.setJobCode(JOB);
        book.setName("注入测试书");
        book.setEnabled(true);
        book.setSortOrder(0);
        book = bookRepository.save(book);

        WorldbookEntry entry = new WorldbookEntry();
        entry.setBookId(book.getId());
        entry.setEntryKey("always");
        entry.setName("固定背景");
        entry.setEnabled(true);
        entry.setPriority(0);
        entry.setActivationType("always");
        entry.setActivationKeys("[]");
        entry.setContent(ALWAYS_TEXT);
        entry.setSortOrder(0);
        entryRepository.save(entry);
    }

    private void stubLlm(String reply) {
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Consumer<String> onDelta = invocation.getArgument(1);
            onDelta.accept(reply);
            return null;
        }).when(llmClient).stream(anyList(), any());
    }

    /** 构造最小可用上下文：只填 ai_dialogue 需要的依赖，事件体走 setter。 */
    private EngineContext contextOf(InterviewSession session, String prompt) {
        ObjectNode event = mapper.createObjectNode()
                .put("type", AiDialogueEvent.TYPE)
                .put("prompt", prompt);
        EngineContext ctx = new EngineContext(
                session, event, new SilentSink(),
                messageRepository, chapterRepository, interviewerRepository,
                llmClient, mapper, "候选人", mapper.createObjectNode(), null);
        ctx.worldbookInjector(worldbookInjector);
        return ctx;
    }

    @SuppressWarnings("unchecked")
    private List<LlmMessage> captureMessages() {
        ArgumentCaptor<List<LlmMessage>> captor = ArgumentCaptor.forClass(List.class);
        verify(llmClient, atLeastOnce()).stream(captor.capture(), any());
        // 取最后一次调用（ai_dialogue 只调一次，这里只是稳妥）
        return captor.getAllValues().get(captor.getAllValues().size() - 1);
    }

    private static String systemOf(List<LlmMessage> messages) {
        StringBuilder out = new StringBuilder();
        for (LlmMessage message : messages) {
            if (LlmMessage.ROLE_SYSTEM.equals(message.role())) {
                out.append(message.content()).append('\n');
            }
        }
        return out.toString();
    }

    /** 收事件但什么都不做：ai_dialogue 会推 reply / thinking，这里不关心。 */
    private static final class SilentSink implements EventSink {
        @Override
        public void reply(ReplyEvent event) {
        }

        @Override
        public void narration(String text) {
        }

        @Override
        public void input(String hint) {
        }

        @Override
        public void character(cn.edu.zjut.interview.engine.payload.ModifyCharacterPayload payload) {
        }

        @Override
        public void chapter(String code, String name) {
        }

        @Override
        public void progress(String chapter, int eventIndex, int lineCount, JsonNode vars) {
        }

        @Override
        public void finished() {
        }
    }
}

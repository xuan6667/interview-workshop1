package cn.edu.zjut.interview.api;

import cn.edu.zjut.interview.domain.InterviewMessage;
import cn.edu.zjut.interview.domain.InterviewSession;
import cn.edu.zjut.interview.engine.InterviewEngine;
import cn.edu.zjut.interview.repository.InterviewMessageRepository;
import cn.edu.zjut.interview.repository.InterviewSessionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 记录页卡片的两个统计：{@code questionCount} 与 {@code durationMinutes}。
 *
 * <p>这是记录页「N 题 · N 分钟」此前恒为「0 题 · 0 分钟」的修复验收：
 * 前端不再自己算，改成读后端 `GET /api/sessions` 返回的字段。
 *
 * <p>三个关键口径各自一条用例：
 * <ol>
 *   <li>题数按<b>候选人有效回答</b>算，旁白 / 剧情提示（借用 role=user 落库）必须排除</li>
 *   <li>时长用 startedAt → endedAt 截断到分钟</li>
 *   <li>未结束的场次时长返回 null，不谎报 0</li>
 * </ol>
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class SessionSummaryFieldsTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private InterviewSessionRepository sessionRepository;
    @Autowired
    private InterviewMessageRepository messageRepository;
    @Autowired
    private cn.edu.zjut.interview.repository.UserProfileRepository userProfileRepository;
    @Autowired
    private cn.edu.zjut.interview.repository.InterviewerRepository interviewerRepository;

    /** 真实的 userId / interviewerId：库里种子数据给，不硬编码 1（全量跑时不一定存在）。 */
    private long userId() {
        return userProfileRepository.findFirstByOrderByIdAsc().orElseThrow().getId();
    }

    private long interviewerId() {
        return interviewerRepository.findByCode("strict").orElseThrow().getId();
    }

    /** 三句话 + 两条旁白/剧情提示 → 题数必须是 3，不是 5。 */
    @Test
    void 题数按有效回答算且排除旁白与剧情提示() throws Exception {
        InterviewSession session = finishedSession(LocalDateTime.now().minusMinutes(12));

        // 正常回答 3 条
        saveMessage(session.getId(), 1, InterviewMessage.ROLE_USER, "我叫张三", "text", null);
        saveMessage(session.getId(), 2, InterviewMessage.ROLE_ASSISTANT, "说一下你的项目", "text", null);
        saveMessage(session.getId(), 3, InterviewMessage.ROLE_USER, "做过一个商城", "text", null);
        saveMessage(session.getId(), 4, InterviewMessage.ROLE_ASSISTANT, "继续", "text", null);
        saveMessage(session.getId(), 5, InterviewMessage.ROLE_USER, "用了 Redis", "text", null);

        // 引擎借 role=user 落库的两类「非回答」：旁白 + 剧情提示
        saveMessage(session.getId(), 6, InterviewMessage.ROLE_USER,
                "{旁白: 面试开始，录音与计时已开启。}", "narration", "narration");
        saveMessage(session.getId(), 7, InterviewMessage.ROLE_USER,
                "{旁白: （接下来的剧情演绎提示：提问）}", "plot", "plot");

        mockMvc.perform(get("/api/sessions").param("status", "finished"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + session.getId() + ")].questionCount")
                        .value(3));
    }

    /** 12 分钟的场次 → durationMinutes = 12。 */
    @Test
    void 时长按开始到结束计算() throws Exception {
        InterviewSession session = finishedSession(LocalDateTime.now().minusMinutes(12));

        mockMvc.perform(get("/api/sessions").param("status", "finished"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + session.getId() + ")].durationMinutes")
                        .value(12));
    }

    /** 59 秒的场次 → 0（截断），由前端显示成「<1 分钟」；不四舍五入成 1。 */
    @Test
    void 不足一分钟返回0而不是四舍五入() throws Exception {
        LocalDateTime start = LocalDateTime.now().minusSeconds(59);
        // 结束时间 = 开始 + 59 秒（不能用 finishedSession 的固定 12 分钟）
        InterviewSession session = finishedSession(start, start.plusSeconds(59));

        mockMvc.perform(get("/api/sessions").param("status", "finished"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + session.getId() + ")].durationMinutes")
                        .value(0));
    }

    /** 还在进行的场次：durationMinutes 为 null，不谎报 0 分钟。 */
    @Test
    void 未结束的场次时长为null() throws Exception {
        InterviewSession session = new InterviewSession();
        session.setTitle("进行中的场次");
        session.setUserId(userId());
        session.setInterviewerId(interviewerId());
        session.setJobCode("java");
        session.setStatus(InterviewEngine.STATUS_RUNNING);
        session.setPreview(Boolean.FALSE);
        session.setStartedAt(LocalDateTime.now().minusMinutes(5));
        session.setEndedAt(null);
        session.setCreatedAt(LocalDateTime.now().minusMinutes(5));
        session = sessionRepository.save(session);

        mockMvc.perform(get("/api/sessions").param("status", "running"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + session.getId() + ")].durationMinutes")
                        .value(org.hamcrest.Matchers.contains((Object) null)));
    }

    /**
     * 清理本类造的场次与台词。
     *
     * <p>必须做：测试库是内存库且 `DB_CLOSE_DELAY=-1`，跨测试类共享。
     * 留下的场次会让 {@code SchemaMappingTest} 的「种子里没有场次」断言失败
     * （那条用例依赖 interview_session 为空）。
     */
    @org.junit.jupiter.api.AfterEach
    void 清理本类造的场次() {
        for (InterviewSession session : sessionRepository.findAll()) {
            String title = session.getTitle();
            if ("统计测试场次".equals(title) || "进行中的场次".equals(title)) {
                messageRepository.deleteAll(
                        messageRepository.findBySessionIdOrderBySeqAsc(session.getId()));
                sessionRepository.deleteById(session.getId());
            }
        }
    }

    // ───────────────────────── 工具 ─────────────────────────

    private InterviewSession finishedSession(LocalDateTime startedAt) {
        return finishedSession(startedAt, startedAt.plusMinutes(12));
    }

    private InterviewSession finishedSession(LocalDateTime startedAt, LocalDateTime endedAt) {
        InterviewSession session = new InterviewSession();
        session.setTitle("统计测试场次");
        session.setUserId(userId());
        session.setInterviewerId(interviewerId());
        session.setJobCode("java");
        session.setStatus(InterviewEngine.STATUS_FINISHED);
        session.setPreview(Boolean.FALSE);
        session.setStartedAt(startedAt);
        session.setEndedAt(endedAt);
        session.setCreatedAt(startedAt);
        return sessionRepository.save(session);
    }

    private void saveMessage(Long sessionId, int seq, String role, String content,
                             String msgType, String originalTag) {
        InterviewMessage message = new InterviewMessage();
        message.setSessionId(sessionId);
        message.setSeq(seq);
        message.setRole(role);
        message.setContent(content);
        message.setMsgType(msgType);
        message.setOriginalTag(originalTag);
        messageRepository.save(message);
    }
}

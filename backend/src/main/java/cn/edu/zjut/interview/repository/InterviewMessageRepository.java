package cn.edu.zjut.interview.repository;

import cn.edu.zjut.interview.domain.InterviewMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface InterviewMessageRepository extends JpaRepository<InterviewMessage, Long> {

    /** 按 seq 升序取整场台词，MemoryBuilder 直接消费这个顺序。 */
    List<InterviewMessage> findBySessionIdOrderBySeqAsc(Long sessionId);

    /** 前端刷新用：只取 {@code seq > afterSeq} 的增量。 */
    List<InterviewMessage> findBySessionIdAndSeqGreaterThanOrderBySeqAsc(Long sessionId, Integer afterSeq);

    /** 判断 system 行是否已经落过（ChatService 第 2 步的兜底检查）。 */
    boolean existsBySessionIdAndRole(Long sessionId, String role);

    /** 统计某角色的条数（验收 / 联调用）。 */
    long countBySessionIdAndRole(Long sessionId, String role);

    /** 统计「候选人真正说的话」：旁白 / 剧情提示也借用 role=user，必须按 msgType 排掉。 */
    long countBySessionIdAndRoleAndMsgType(Long sessionId, String role, String msgType);

    /**
     * 候选人的有效回答条数（面试记录卡片的「N 题」用它）。
     *
     * <p>为什么要一条 SQL 而不是「总 user 行 − narration − plot」三次查询：
     * 记录页一次列几十场，每场三次往返会变成 N+1。这里把三个排除条件
     * 收进一条语句，一次查完。
     *
     * <p>排除规则与 {@code SummaryService.isPromptLine} 保持同一口径：
     * <ul>
     *   <li>{@code msg_type} 为 {@code narration} / {@code plot}（引擎借用 user 角色落库的旁白与剧情提示）</li>
     *   <li>正文以 {@code {旁白:} 开头（历史数据可能没写 msg_type，但信封还在）</li>
     * </ul>
     */
    @Query("""
            select count(m) from InterviewMessage m
            where m.sessionId = :sessionId
              and m.role = 'user'
              and (m.msgType is null or (m.msgType <> 'narration' and m.msgType <> 'plot'))
              and (m.content is null or m.content not like '{旁白:%')
            """)
    long countPlayerAnswers(@Param("sessionId") Long sessionId);

    /** 当前最大 seq；空场次返回 0，省掉一次 null 判断。 */
    @Query("select coalesce(max(m.seq), 0) from InterviewMessage m where m.sessionId = :sessionId")
    int findMaxSeqBySessionId(@Param("sessionId") Long sessionId);

    /** 台词条数（剧本引擎的 progress 锚点要报 line_count）。 */
    long countBySessionId(Long sessionId);

    /**
     * 回溯用：删掉 {@code seq >= fromSeq} 的所有台词（含锚点那条用户消息本身）。
     *
     * <p>对齐 {@code rollback_conversation} 的 {@code line_list.truncate(idx)}：
     * 截断到第 N 条用户消息<b>之前</b>，那条用户消息也一并删掉，玩家才能重说一遍。
     */
    @org.springframework.data.jpa.repository.Modifying
    @Query("delete from InterviewMessage m where m.sessionId = :sessionId and m.seq >= :fromSeq")
    int deleteFromSeq(@Param("sessionId") Long sessionId, @Param("fromSeq") Integer fromSeq);

    /** 最近 20 条台词，倒序取回来再翻正：ai_judged 的【对话记录】用。 */
    List<InterviewMessage> findTop20BySessionIdOrderBySeqDesc(Long sessionId);

    /**
     * 某个玩家身份被多少条台词引用（删身份前的引用检查）。
     *
     * <p>对齐原版 {@code find_saves_using_identity}：有引用就不许删。
     * 只查 {@code interview_message} —— {@code interview_session} 没有 identity_id 列。
     */
    long countByIdentityId(String identityId);
}

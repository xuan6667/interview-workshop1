package cn.edu.zjut.interview.dto;

import java.time.LocalDateTime;

/**
 * {@code GET /api/sessions} 列表项（规格 B5 §6.1）。
 *
 * <p>{@code questionCount} 与 {@code durationMinutes} 是记录页卡片的两项统计，
 * 此前前端只能写死成「0 题 · 0 分钟」——那两个数在后端有据可算，只是没暴露：
 * <ul>
 *   <li>{@code questionCount}：候选人的有效回答条数（排除旁白 / 剧情提示）。
 *       不按「题目条数」算，因为两种面试模式的题源不同（剧本是 ai_dialogue 事件、
 *       自由面试是题库抽题），而「候选人回答了几次」是两者唯一共通且可靠的口径。</li>
 *   <li>{@code durationMinutes}：{@code startedAt} → {@code endedAt} 的分钟数。
 *       未结束的场次为 null（不该显示成 0 分钟）；不足 1 分钟返回 0，
 *       由前端显示成「&lt;1 分钟」。</li>
 * </ul>
 */
public record SessionSummaryView(
        Long id,
        String title,
        String status,
        Integer score,
        String jobCode,
        String scriptCode,
        String interviewerCode,
        LocalDateTime startedAt,
        LocalDateTime endedAt,
        Integer questionCount,
        Integer durationMinutes) {
}

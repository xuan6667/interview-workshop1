package cn.edu.zjut.interview.worldbook;

import cn.edu.zjut.interview.domain.WorldbookBook;
import cn.edu.zjut.interview.domain.WorldbookEntry;
import cn.edu.zjut.interview.repository.WorldbookBookRepository;
import cn.edu.zjut.interview.repository.WorldbookEntryRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WorldbookLoader}：两表 → 可注入 {@link Worldbook} 的组装口径。
 *
 * <p>这个类此前<b>没有任何测试</b>（世界书注入是 issue #1 的核心交付，
 * 但 637 条测试里没有一条覆盖「两张表怎么变成 Worldbook」）。
 * 一旦有人改了 `worldbook_book` / `worldbook_entry` 的列名或同步逻辑，
 * 注入会静默失效，而测试不会报警。本用例补上这一层。
 *
 * <p>测试策略：直接用 repository 造表数据（不依赖磁盘 YAML 与启动同步），
 * 因为这里要验的是「表 → Worldbook」这一步，扫描入库由
 * {@code WorldbookSyncServiceTest} 负责。用 {@code @Transactional} 让每个用例
 * 结束自动回滚，不污染测试库。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class WorldbookLoaderTest {

    /** 测试数据的专属岗位码，避免与真实种子（java / frontend）的书撞车。 */
    private static final String JOB = "loader-test-job";
    private static final String OTHER_JOB = "loader-test-job-2";

    @Autowired
    private WorldbookBookRepository bookRepository;
    @Autowired
    private WorldbookEntryRepository entryRepository;
    @Autowired
    private WorldbookLoader loader;

    /** 用例结束后清掉本类造的书（@Transactional 已回滚，这里兜底防脏数据串到别的用例）。 */
    @AfterEach
    void 清理本类造的数据() {
        for (WorldbookBook book : bookRepository.findByJobCodeOrderBySortOrderAscCodeAsc(JOB)) {
            entryRepository.deleteAll(entryRepository.findByBookIdOrderBySortOrderAscIdAsc(book.getId()));
            bookRepository.deleteById(book.getId());
        }
        for (WorldbookBook book : bookRepository.findByJobCodeOrderBySortOrderAscCodeAsc(OTHER_JOB)) {
            entryRepository.deleteAll(entryRepository.findByBookIdOrderBySortOrderAscIdAsc(book.getId()));
            bookRepository.deleteById(book.getId());
        }
    }

    @Test
    void 无岗位或无书时返回null() {
        assertNull(loader.forJob(null), "jobCode 为 null 应返回 null");
        assertNull(loader.forJob("  "), "jobCode 为空白应返回 null");
        assertNull(loader.forJob(JOB), "该岗位没有书时应返回 null");
    }

    @Test
    void 停用的书不会被取到() {
        WorldbookBook book = newBook(JOB, "停用的书", false, 0);
        newEntry(book.getId(), "core", true, 0, "always", "[]", "不该被读到");

        assertNull(loader.forJob(JOB), "enabled=false 的书应被跳过");
    }

    @Test
    void 书的条目全部停用时返回null() {
        WorldbookBook book = newBook(JOB, "全停用的书", true, 0);
        newEntry(book.getId(), "only", false, 0, "always", "[]", "内容");

        assertNull(loader.forJob(JOB), "没有任何启用条目时应返回 null，调用方零开销跳过");
    }

    @Test
    void always与keyword条目都能正确还原() {
        WorldbookBook book = newBook(JOB, "还原测试书", true, 0);
        book.setDescription("一句话简介");
        bookRepository.save(book);

        newEntry(book.getId(), "company", true, 10, "always", "[]", "公司背景内容");
        newEntry(book.getId(), "stack", true, 5, "keyword", "[\"技术栈\",\"Spring\"]", "技术栈内容");
        // 坏 JSON：不应让整本书失效
        newEntry(book.getId(), "broken", true, 1, "keyword", "not-a-json", "坏关键词条目");

        Worldbook wb = loader.forJob(JOB);
        assertNotNull(wb, "有启用条目时应返回书");
        assertEquals("还原测试书", wb.name());
        assertEquals("一句话简介", wb.description());
        assertEquals(JOB, wb.jobCode(), "jobCode 要带出来，注入侧靠它判断岗位");
        assertEquals(3, wb.entries().size(), "三条启用条目都应还原");

        Worldbook.Entry company = entriesOf(wb).stream()
                .filter(e -> "company".equals(e.id())).findFirst().orElseThrow();
        assertTrue(company.always(), "activation_type=always 应还原为常驻");
        assertEquals(10, company.priority(), "priority 要保留（渲染时按它降序）");
        assertEquals("公司背景内容", company.content());
        assertTrue(company.activationKeys().isEmpty(), "always 条目没有关键词");

        Worldbook.Entry stack = entriesOf(wb).stream()
                .filter(e -> "stack".equals(e.id())).findFirst().orElseThrow();
        assertFalse(stack.always(), "activation_type=keyword 应还原为关键词触发");
        assertEquals(List.of("技术栈", "Spring"), stack.activationKeys());

        Worldbook.Entry broken = entriesOf(wb).stream()
                .filter(e -> "broken".equals(e.id())).findFirst().orElseThrow();
        assertTrue(broken.activationKeys().isEmpty(),
                "activation_keys 是坏 JSON 时按空数组处理，不能整本书失效");
    }

    /** 同一岗位多本书时取 sort_order 最小的那本（按约定一本书=一个岗位，多的只是兜底）。 */
    @Test
    void 同岗位多本书时取排序最前的一本() {
        WorldbookBook second = newBook(JOB, "第二本", true, 5);
        newEntry(second.getId(), "s", true, 0, "always", "[]", "第二本的内容");
        WorldbookBook first = newBook(JOB, "第一本", true, 1);
        newEntry(first.getId(), "f", true, 0, "always", "[]", "第一本的内容");

        Worldbook wb = loader.forJob(JOB);
        assertNotNull(wb);
        assertEquals("第一本", wb.name(), "应取 sort_order 最小的书");
    }

    /** 岗位隔离：不同岗位各取各的书，绝不串。 */
    @Test
    void 不同岗位取到各自的书() {
        WorldbookBook a = newBook(JOB, "A 岗位的书", true, 0);
        newEntry(a.getId(), "a", true, 0, "always", "[]", "A 的内容");
        WorldbookBook b = newBook(OTHER_JOB, "B 岗位的书", true, 0);
        newEntry(b.getId(), "b", true, 0, "always", "[]", "B 的内容");

        assertEquals("A 岗位的书", loader.forJob(JOB).name());
        assertEquals("B 岗位的书", loader.forJob(OTHER_JOB).name());
    }

    /** 岗位码两端空白要被 trim 掉（前端/会话里偶有手滑带空格）。 */
    @Test
    void 岗位码两端的空白会被忽略() {
        WorldbookBook book = newBook(JOB, "带空格测试", true, 0);
        newEntry(book.getId(), "e", true, 0, "always", "[]", "内容");

        assertNotNull(loader.forJob("  " + JOB + "  "));
    }

    /**
     * 端到端：loader 组装出的书注入后，always 进 system、keyword 按输入命中。
     *
     * <p>这一步把「表 → Worldbook」与「Worldbook.inject」接起来测，
     * 单测各自通过但两者之间约定漂移（比如 loader 把 keyword 错标成 always）
     * 时，这条用例会红。
     */
    @Test
    void 组装出的书注入行为正确() {
        WorldbookBook book = newBook(JOB, "注入测试书", true, 0);
        newEntry(book.getId(), "always-entry", true, 0, "always", "[]", "常驻的岗位背景");
        newEntry(book.getId(), "kw-entry", true, 0, "keyword", "[\"技术栈\"]", "技术栈说明");

        Worldbook wb = loader.forJob(JOB);
        assertNotNull(wb);

        // 第 1 轮：带玩家输入，always 进 system、keyword 命中
        List<cn.edu.zjut.interview.llm.LlmMessage> messages = new ArrayList<>();
        messages.add(cn.edu.zjut.interview.llm.LlmMessage.system("原始 system"));
        messages.add(cn.edu.zjut.interview.llm.LlmMessage.user("介绍一下你们的技术栈"));
        wb.inject(messages, "介绍一下你们的技术栈");

        String system = messages.get(0).content();
        assertTrue(system.contains("常驻的岗位背景"), "always 条目应进 system");
        assertTrue(system.contains("[世界书参考资料]"), "注入块要有抬头");
        String lastUser = messages.get(messages.size() - 1).content();
        assertTrue(lastUser.contains("技术栈说明"), "keyword 命中应追加到末条 user");

        // 第 2 轮：userInput 传 null，只有 always，keyword 不重复触发
        List<cn.edu.zjut.interview.llm.LlmMessage> round2 = new ArrayList<>();
        round2.add(cn.edu.zjut.interview.llm.LlmMessage.system("原始 system"));
        round2.add(cn.edu.zjut.interview.llm.LlmMessage.user("随便聊聊"));
        wb.inject(round2, null);
        assertTrue(round2.get(0).content().contains("常驻的岗位背景"));
        assertFalse(round2.get(round2.size() - 1).content().contains("技术栈说明"),
                "userInput 为 null 时 keyword 不应触发");
    }

    // ───────────────────────── 造数据工具 ─────────────────────────

    private WorldbookBook newBook(String jobCode, String name, boolean enabled, int sortOrder) {
        WorldbookBook book = new WorldbookBook();
        book.setCode(jobCode + "-" + name.hashCode());
        book.setJobCode(jobCode);
        book.setName(name);
        book.setEnabled(enabled);
        book.setSortOrder(sortOrder);
        return bookRepository.save(book);
    }

    private void newEntry(Long bookId, String key, boolean enabled, int priority,
                          String activationType, String activationKeys, String content) {
        WorldbookEntry entry = new WorldbookEntry();
        entry.setBookId(bookId);
        entry.setEntryKey(key);
        entry.setName(key);
        entry.setEnabled(enabled);
        entry.setPriority(priority);
        entry.setActivationType(activationType);
        entry.setActivationKeys(activationKeys);
        entry.setContent(content);
        entry.setSortOrder(0);
        entryRepository.save(entry);
    }

    private static List<Worldbook.Entry> entriesOf(Worldbook book) {
        return book.entries();
    }
}

package nep.timeline.cirno.client;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * 纯 JVM 单元测试: 公告的紧急等级判定与去重键.
 *
 * <p>去重键必须「内容变了就算新公告」, 否则服务端只改标题 / 正文 / level 时客户端会一直认为
 * 已经展示过, 表现为「普通公告显示不了」.
 */
public class AnnouncementLogicTest {
    private static Announcement announcement(String id, String title, String body, String level) {
        return new Announcement(id, title, body, level, null);
    }

    @Test
    public void urgentLevelsAreDetected() {
        assertTrue(AnnouncementChecker.INSTANCE.isUrgent("critical"));
        assertTrue(AnnouncementChecker.INSTANCE.isUrgent("URGENT"));
        assertTrue(AnnouncementChecker.INSTANCE.isUrgent(" emergency "));
        assertTrue(AnnouncementChecker.INSTANCE.isUrgent("alert"));
        assertTrue(AnnouncementChecker.INSTANCE.isUrgent("high"));
        assertFalse("普通公告走小横条", AnnouncementChecker.INSTANCE.isUrgent("info"));
        assertFalse(AnnouncementChecker.INSTANCE.isUrgent("warn"));
        assertFalse(AnnouncementChecker.INSTANCE.isUrgent(null));
    }

    @Test
    public void seenKeyChangesWhenContentChanges() {
        Announcement info = announcement("2026-12-05", "标题", "正文", "info");
        Announcement same = announcement("2026-12-05", "标题", "正文", "info");
        Announcement urgent = announcement("2026-12-05", "标题", "正文", "critical");
        Announcement edited = announcement("2026-12-05", "标题", "正文改过了", "info");

        assertEquals("内容相同就是同一条, 不会重复弹",
                AnnouncementChecker.INSTANCE.seenKey(info), AnnouncementChecker.INSTANCE.seenKey(same));
        assertNotEquals("只改 level 也要算新公告",
                AnnouncementChecker.INSTANCE.seenKey(info), AnnouncementChecker.INSTANCE.seenKey(urgent));
        assertNotEquals("只改正文也要算新公告",
                AnnouncementChecker.INSTANCE.seenKey(info), AnnouncementChecker.INSTANCE.seenKey(edited));
    }
}

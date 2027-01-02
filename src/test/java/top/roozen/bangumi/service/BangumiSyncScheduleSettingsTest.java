package top.roozen.bangumi.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import org.junit.jupiter.api.Test;

class BangumiSyncScheduleSettingsTest {

    @Test
    void resolvesMinuteHourDayValues() {
        assertEquals(45, BangumiSyncService.BaseSettings.resolveIntervalMinutes(Map.of("sync_interval_value", 45, "sync_interval_unit", "minute"), true));
        assertEquals(120, BangumiSyncService.BaseSettings.resolveIntervalMinutes(Map.of("sync_interval_value", 2, "sync_interval_unit", "hour"), true));
        assertEquals(10080, BangumiSyncService.BaseSettings.resolveIntervalMinutes(Map.of("sync_interval_value", 7, "sync_interval_unit", "day"), true));
        assertEquals(30, BangumiSyncService.BaseSettings.resolveIntervalMinutes(Map.of("sync_interval_value", 30), true), "缺省单位按分钟处理");
    }

    @Test
    void clampsToBoundsAndRespectsDisableSwitch() {
        assertEquals(0, BangumiSyncService.BaseSettings.resolveIntervalMinutes(Map.of("sync_interval_value", 5, "sync_interval_unit", "hour"), false));
        assertEquals(5, BangumiSyncService.BaseSettings.resolveIntervalMinutes(Map.of("sync_interval_value", 1, "sync_interval_unit", "minute"), true));
        assertEquals(43200, BangumiSyncService.BaseSettings.resolveIntervalMinutes(Map.of("sync_interval_value", 45, "sync_interval_unit", "day"), true));
    }

    @Test
    void prefersNewFieldsAndFallsBackToLegacyMinutes() {
        Map<String, Object> both = Map.of("sync_interval_minutes", 90, "sync_interval_value", 2, "sync_interval_unit", "hour");
        assertEquals(120, BangumiSyncService.BaseSettings.from(both).syncIntervalMinutes());

        assertEquals(60, BangumiSyncService.BaseSettings.from(Map.of("sync_interval_minutes", 60)).syncIntervalMinutes());
        assertEquals(0, BangumiSyncService.BaseSettings.from(Map.of("sync_interval_minutes", 0)).syncIntervalMinutes());
        assertEquals(30, BangumiSyncService.BaseSettings.from(Map.of()).syncIntervalMinutes());
    }

    @Test
    void doesNotFallbackToHardcodedAuthorVmid() {
        assertEquals("", BangumiSyncService.BaseSettings.from(Map.of()).vmid());
        assertEquals("", BangumiSyncService.BaseSettings.from(Map.of("vmid", "   ")).vmid());
        assertEquals("123456", BangumiSyncService.BaseSettings.from(Map.of("vmid", " 123456 ")).vmid());
    }

    @Test
    void vmidRuleUsesOneToTwentyDigitsAcrossSettingsYamlAndValidator() throws Exception {
        String yaml = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/resources/extensions/settings.yaml"));
        assertTrue(yaml.contains("validation: 'required|matches:/^[1-9]\\d{0,19}$/'"), "settings.yaml 正则应统一为 1-20 位");
        assertTrue(top.roozen.bangumi.client.BilibiliBangumiClient.isValidVmid("1"));
        assertTrue(top.roozen.bangumi.client.BilibiliBangumiClient.isValidVmid("12345678901234567890"), "20 位 UID 应合法");
        assertFalse(top.roozen.bangumi.client.BilibiliBangumiClient.isValidVmid("012345"), "0 开头不合法");
        assertFalse(top.roozen.bangumi.client.BilibiliBangumiClient.isValidVmid("123456789012345678901"), "21 位 UID 不合法");
        assertFalse(top.roozen.bangumi.client.BilibiliBangumiClient.isValidVmid("123abc"));
    }
}

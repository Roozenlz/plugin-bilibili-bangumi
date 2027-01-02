package top.roozen.bangumi.sqlite;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import top.roozen.bangumi.model.Bangumi;
import top.roozen.bangumi.model.BangumiConverter;
import top.roozen.bangumi.vo.BangumiAdminItemVo;

@Component
@RequiredArgsConstructor
public class BangumiStore {

    private static final String JOIN_CLAUSE =
        " FROM bangumi_items b LEFT JOIN bangumi_user_marks um ON um.type_num = b.type_num AND um.media_id = b.media_id ";
    private static final String SELECT_COLS =
        "SELECT b.type_num, b.media_id, b.title, b.type_name, b.area, b.cover, b.total_count_text, b.follow_text, b.view_text, " +
        "b.danmaku_text, b.coin_text, b.score, b.des, b.url, b.follow_status, b.updated_at, um.my_score, um.my_remark, COALESCE(um.hidden, 0) AS is_hidden"
        + JOIN_CLAUSE;
    private static final String VISIBLE_FILTER = " AND COALESCE(um.hidden, 0) = 0 ";
    private static final String NORMALIZED_STATUS_EXPR =
        "CASE WHEN b.follow_status IN (1, 2, 3) THEN b.follow_status ELSE " + BangumiConverter.DEFAULT_FOLLOW_STATUS + " END";

    private final BangumiDatabase database;

    /** 全量替换某一类型远端快照（仅拉取全部成功后调用），单事务执行；绝不触碰用户标记表。 */
    public void replaceSnapshot(int typeNum, String vmid, List<Bangumi> items) {
        database.inTransaction(conn -> {
            try (PreparedStatement delete = conn.prepareStatement("DELETE FROM bangumi_items WHERE type_num = ?")) {
                delete.setInt(1, typeNum);
                delete.executeUpdate();
            }
            String insertSql = "INSERT INTO bangumi_items(type_num, media_id, title, type_name, area, cover, " +
                "total_count_text, follow_text, view_text, danmaku_text, coin_text, score, des, url, follow_status, sort_order, updated_at) " +
                "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
            long now = System.currentTimeMillis();
            try (PreparedStatement insert = conn.prepareStatement(insertSql)) {
                int order = 0;
                for (Bangumi b : items) {
                    Bangumi.BangumiSpec s = b.getSpec();
                    if (s == null) continue;
                    int i = 1;
                    insert.setInt(i++, typeNum);
                    insert.setString(i++, nullToEmpty(s.getId()));
                    insert.setString(i++, s.getTitle());
                    insert.setString(i++, s.getType());
                    insert.setString(i++, s.getArea());
                    insert.setString(i++, s.getCover());
                    insert.setString(i++, s.getTotalCount());
                    insert.setString(i++, s.getFollow());
                    insert.setString(i++, s.getView());
                    insert.setString(i++, s.getDanmaku());
                    insert.setString(i++, s.getCoin());
                    insert.setString(i++, s.getScore());
                    insert.setString(i++, s.getDes());
                    insert.setString(i++, s.getUrl());
                    insert.setInt(i++, BangumiConverter.normalizeFollowStatus(s.getStatus()));
                    insert.setInt(i++, order++);
                    insert.setLong(i++, now);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            try (PreparedStatement meta = conn.prepareStatement(
                "INSERT INTO sync_meta(type_num, vmid, last_sync_at, total) VALUES(?,?,?,?) " +
                "ON CONFLICT(type_num) DO UPDATE SET vmid=excluded.vmid, last_sync_at=excluded.last_sync_at, total=excluded.total")) {
                meta.setInt(1, typeNum);
                meta.setString(2, vmid);
                meta.setLong(3, now);
                meta.setInt(4, items.size());
                meta.executeUpdate();
            }
            return null;
        });
    }

    // ---- 前台查询（全部排除已隐藏条目） ----

    public List<Bangumi> list(int typeNum, int status, int offset, int limit) {
        return database.execute(conn -> queryList(conn, typeNum, status, offset, limit, true, true));
    }

    public List<Bangumi> listAll(int typeNum, int status) {
        return database.execute(conn -> queryList(conn, typeNum, status, 0, 0, false, true));
    }

    public Bangumi findById(int typeNum, String mediaId) {
        String sql = SELECT_COLS + "WHERE b.type_num = ? AND b.media_id = ? AND COALESCE(um.hidden, 0) = 0 LIMIT 1";
        return database.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, typeNum);
                ps.setString(2, mediaId);
                try (ResultSet rs = ps.executeQuery()) { return rs.next() ? mapRow(rs) : null; }
            }
        });
    }

    public PageSlice pageSlice(int typeNum, int status, int offset, int limit) {
        return database.execute(conn -> inReadSnapshot(conn, () -> new PageSlice(
            queryList(conn, typeNum, status, offset, limit, true, true),
            countQuery(conn, typeNum, status, true)
        )));
    }

    public OverviewSlice overview(int limit) {
        return database.execute(conn -> inReadSnapshot(conn, () -> new OverviewSlice(
            queryList(conn, 1, 0, 0, limit, true, true),
            queryList(conn, 2, 0, 0, limit, true, true),
            countQuery(conn, 1, 0, true),
            countQuery(conn, 2, 0, true),
            maxLastSyncAt(conn)
        )));
    }

    @FunctionalInterface
    private interface ReadAction<T> {
        T run() throws SQLException;
    }

    private static <T> T inReadSnapshot(Connection conn, ReadAction<T> action) throws SQLException {
        boolean autoCommit = conn.getAutoCommit();
        if (!autoCommit) {
            return action.run();
        }
        conn.setAutoCommit(false);
        try {
            return action.run();
        } finally {
            try {
                conn.rollback();
            } catch (SQLException ignored) {
            }
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ignored) {
            }
        }
    }

    public StatusCounts statusCounts() {
        String sql = "SELECT b.type_num, b.follow_status, COUNT(*)" + JOIN_CLAUSE
            + " WHERE COALESCE(um.hidden, 0) = 0 GROUP BY b.type_num, b.follow_status";
        return database.execute(conn -> {
            return inReadSnapshot(conn, () -> {
                long[] anime = new long[4];
                long[] tv = new long[4];
                try (var st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                    while (rs.next()) {
                        int typeNum = rs.getInt(1);
                        int status = rs.getInt(2);
                        long c = rs.getLong(3);
                        long[] bucket = typeNum == 2 ? tv : anime;
                        int normalized = BangumiConverter.normalizeFollowStatus(status);
                        bucket[normalized] += c;
                    }
                }
                long animeTotal = anime[1] + anime[2] + anime[3];
                long tvTotal = tv[1] + tv[2] + tv[3];
                return new StatusCounts(animeTotal, tvTotal, anime, tv, maxLastSyncAt(conn));
            });
        });
    }

    public long count(int typeNum, int status) {
        return database.execute(conn -> countQuery(conn, typeNum, status, true));
    }

    public long countTotalAll() {
        return database.execute(conn -> {
            try (var st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM bangumi_items")) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        });
    }

    public Long lastSyncAt(int typeNum) {
        return database.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT last_sync_at FROM sync_meta WHERE type_num = ?")) {
                ps.setInt(1, typeNum);
                try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : null; }
            }
        });
    }

    public boolean isAvailable() {
        return database.isAvailable();
    }

    // ---- 后台管理查询（包含隐藏项与用户标记） ----

    public AdminPage listAdmin(int typeNum, int status, String visibility, String sort, String keyword, int offset, int limit) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> params = new ArrayList<>();
        if (typeNum == 1 || typeNum == 2) { where.append(" AND b.type_num = ? "); params.add(typeNum); }
        if (status >= 1 && status <= 3) { where.append(" AND (" + NORMALIZED_STATUS_EXPR + ") = ? "); params.add(status); }
        if ("hidden".equals(visibility)) where.append(" AND COALESCE(um.hidden, 0) = 1 ");
        else if ("visible".equals(visibility)) where.append(" AND COALESCE(um.hidden, 0) = 0 ");
        if (keyword != null && !keyword.isBlank()) {
            String pattern = "%" + escapeLike(keyword.trim()) + "%";
            where.append(" AND (b.title LIKE ? ESCAPE '\\' OR b.des LIKE ? ESCAPE '\\' OR COALESCE(um.my_remark, '') LIKE ? ESCAPE '\\') ");
            params.add(pattern); params.add(pattern); params.add(pattern);
        }
        String orderBy = switch (sort) {
            case "score" -> " ORDER BY CAST(COALESCE(b.score, '0') AS REAL) DESC, b.sort_order ASC ";
            case "title" -> " ORDER BY b.title COLLATE NOCASE ASC, b.sort_order ASC ";
            case "updated" -> " ORDER BY b.updated_at DESC, b.sort_order ASC ";
            default -> " ORDER BY b.type_num ASC, b.sort_order ASC, b.media_id ASC ";
        };

        final int safeOffset = Math.max(0, offset);
        final int safeLimit = Math.max(0, limit);
        final String whereSql = where.toString();
        return database.execute(conn -> inReadSnapshot(conn, () -> {
            long total = countAdmin(conn, whereSql, params);
            List<BangumiAdminItemVo> items = new ArrayList<>();
            if (safeLimit == 0) {
                return new AdminPage(items, total);
            }
            String sql = SELECT_COLS + whereSql + orderBy + " LIMIT ? OFFSET ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                int i = 1;
                for (Object p : params) ps.setObject(i++, p);
                ps.setInt(i++, safeLimit);
                ps.setInt(i, safeOffset);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) items.add(mapAdminRow(rs));
                }
            }
            return new AdminPage(items, total);
        }));
    }

    public BangumiAdminItemVo saveMark(int typeNum, String mediaId, String myScore, String myRemark, boolean hidden) {
        String score = normalizeBlankToNull(myScore);
        String remark = normalizeBlankToNull(myRemark);
        if (score != null && score.length() > 20) throw new IllegalArgumentException("个人评分长度不能超过 20 个字符");
        if (remark != null && remark.length() > 500) throw new IllegalArgumentException("我的短评长度不能超过 500 个字符");
        return database.inTransaction(conn -> {
            boolean exists;
            try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM bangumi_items WHERE type_num = ? AND media_id = ?")) {
                ps.setInt(1, typeNum);
                ps.setString(2, mediaId);
                try (ResultSet rs = ps.executeQuery()) { exists = rs.next(); }
            }
            if (!exists) throw new NoSuchElementException("条目不存在或已被远端移除: " + mediaId);
            if (score == null && remark == null && !hidden) {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM bangumi_user_marks WHERE type_num = ? AND media_id = ?")) {
                    ps.setInt(1, typeNum);
                    ps.setString(2, mediaId);
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO bangumi_user_marks(type_num, media_id, my_score, my_remark, hidden, updated_at) VALUES(?,?,?,?,?,?) " +
                    "ON CONFLICT(type_num, media_id) DO UPDATE SET my_score=excluded.my_score, my_remark=excluded.my_remark, hidden=excluded.hidden, updated_at=excluded.updated_at")) {
                    ps.setInt(1, typeNum);
                    ps.setString(2, mediaId);
                    if (score == null) ps.setNull(3, Types.VARCHAR); else ps.setString(3, score);
                    if (remark == null) ps.setNull(4, Types.VARCHAR); else ps.setString(4, remark);
                    ps.setInt(5, hidden ? 1 : 0);
                    ps.setLong(6, System.currentTimeMillis());
                    ps.executeUpdate();
                }
            }
            BangumiAdminItemVo updated = findAdminItem(conn, typeNum, mediaId);
            if (updated == null) throw new NoSuchElementException("未找到更新后的条目: " + mediaId);
            return updated;
        });
    }

    public AdminStats adminStats() {
        String sql = "SELECT COUNT(*), "
            + "COALESCE(SUM(CASE WHEN COALESCE(um.hidden, 0) = 0 THEN 1 ELSE 0 END), 0), "
            + "COALESCE(SUM(CASE WHEN COALESCE(um.hidden, 0) = 1 THEN 1 ELSE 0 END), 0), "
            + "COALESCE(SUM(CASE WHEN (" + NORMALIZED_STATUS_EXPR + ") = 2 AND COALESCE(um.hidden, 0) = 0 THEN 1 ELSE 0 END), 0), "
            + "COALESCE(SUM(CASE WHEN b.type_num = 1 AND COALESCE(um.hidden, 0) = 0 THEN 1 ELSE 0 END), 0), "
            + "COALESCE(SUM(CASE WHEN b.type_num = 2 AND COALESCE(um.hidden, 0) = 0 THEN 1 ELSE 0 END), 0)"
        + JOIN_CLAUSE;
        return database.execute(conn -> {
            return inReadSnapshot(conn, () -> {
                try (var st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                    if (!rs.next()) return new AdminStats(0, 0, 0, 0, 0, 0, maxLastSyncAt(conn));
                    return new AdminStats(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6), maxLastSyncAt(conn));
                }
            });
        });
    }

    private static BangumiAdminItemVo findAdminItem(Connection conn, int typeNum, String mediaId) throws SQLException {
        String sql = SELECT_COLS + " WHERE b.type_num = ? AND b.media_id = ? LIMIT 1";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, typeNum);
            ps.setString(2, mediaId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? mapAdminRow(rs) : null; }
        }
    }

    private static long countAdmin(Connection conn, String where, List<Object> params) throws SQLException {
        String sql = "SELECT COUNT(*)" + JOIN_CLAUSE + where;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int i = 1;
            for (Object p : params) ps.setObject(i++, p);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0L; }
        }
    }

    private static List<Bangumi> queryList(Connection conn, int typeNum, int status, int offset, int limit, boolean withLimit, boolean excludeHidden) throws SQLException {
        String sql = SELECT_COLS + "WHERE b.type_num = ? AND (? = 0 OR (" + NORMALIZED_STATUS_EXPR + ") = ?)"
            + (excludeHidden ? VISIBLE_FILTER : "")
            + " ORDER BY b.sort_order ASC, b.media_id ASC" + (withLimit ? " LIMIT ? OFFSET ?" : "");
        List<Bangumi> out = new ArrayList<>(withLimit ? Math.min(Math.max(limit, 0), 256) : 128);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, typeNum);
            ps.setInt(2, status);
            ps.setInt(3, status);
            if (withLimit) { ps.setInt(4, limit); ps.setInt(5, Math.max(0, offset)); }
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(mapRow(rs)); }
        }
        return out;
    }

    private static long countQuery(Connection conn, int typeNum, int status, boolean excludeHidden) throws SQLException {
        String sql = "SELECT COUNT(*)" + JOIN_CLAUSE + "WHERE b.type_num = ? AND (? = 0 OR (" + NORMALIZED_STATUS_EXPR + ") = ?)" + (excludeHidden ? VISIBLE_FILTER : "");
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, typeNum);
            ps.setInt(2, status);
            ps.setInt(3, status);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0L; }
        }
    }

    private static Long maxLastSyncAt(Connection conn) throws SQLException {
        try (var st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT MAX(last_sync_at) FROM sync_meta")) {
            return rs.next() ? (rs.getObject(1) != null ? rs.getLong(1) : null) : null;
        }
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static Bangumi mapRow(ResultSet rs) throws SQLException {
        Bangumi b = new Bangumi();
        String mediaId = rs.getString("media_id");
        run.halo.app.extension.Metadata metadata = new run.halo.app.extension.Metadata();
        metadata.setName("bangumi-" + rs.getInt("type_num") + "-" + mediaId);
        metadata.setGenerateName("ban-");
        b.setMetadata(metadata);
        Bangumi.BangumiSpec s = new Bangumi.BangumiSpec();
        s.setId(mediaId);
        s.setTitle(rs.getString("title"));
        s.setType(rs.getString("type_name"));
        s.setArea(rs.getString("area"));
        s.setCover(rs.getString("cover"));
        s.setTotalCount(rs.getString("total_count_text"));
        s.setFollow(rs.getString("follow_text"));
        s.setView(rs.getString("view_text"));
        s.setDanmaku(rs.getString("danmaku_text"));
        s.setCoin(rs.getString("coin_text"));
        s.setScore(rs.getString("score"));
        s.setDes(rs.getString("des"));
        s.setUrl(rs.getString("url"));
        s.setStatus(BangumiConverter.normalizeFollowStatus(rs.getInt("follow_status")));
        s.setTypeNum(rs.getInt("type_num"));
        s.setMyScore(normalizeBlankToNull(rs.getString("my_score")));
        s.setMyRemark(normalizeBlankToNull(rs.getString("my_remark")));
        b.setSpec(s);
        return b;
    }

    private static BangumiAdminItemVo mapAdminRow(ResultSet rs) throws SQLException {
        return BangumiAdminItemVo.builder()
            .id(rs.getString("media_id")).typeNum(rs.getInt("type_num")).title(rs.getString("title"))
            .type(rs.getString("type_name")).area(rs.getString("area")).cover(rs.getString("cover"))
            .totalCount(rs.getString("total_count_text")).score(rs.getString("score"))
            .follow(rs.getString("follow_text")).view(rs.getString("view_text"))
            .status(BangumiConverter.normalizeFollowStatus(rs.getInt("follow_status"))).url(rs.getString("url")).des(rs.getString("des"))
            .myScore(normalizeBlankToNull(rs.getString("my_score"))).myRemark(normalizeBlankToNull(rs.getString("my_remark")))
            .hidden(rs.getInt("is_hidden") == 1).updatedAt(rs.getObject("updated_at") != null ? rs.getLong("updated_at") : null)
            .build();
    }

    private static String normalizeBlankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String nullToEmpty(String s) { return s == null ? "" : s; }

    public record PageSlice(List<Bangumi> items, long total) {}
    public record OverviewSlice(List<Bangumi> anime, List<Bangumi> tv, long animeTotal, long tvTotal, Long lastSyncAt) {}
    public record StatusCounts(long animeTotal, long tvTotal, long[] animeByStatus, long[] tvByStatus, Long lastSyncAt) {
        public long get(int typeNum, int status) {
            long[] arr = typeNum == 2 ? tvByStatus : animeByStatus;
            return status >= 0 && status < arr.length ? arr[status] : 0L;
        }
    }
    public record AdminPage(List<BangumiAdminItemVo> items, long total) {}
    public record AdminStats(long total, long visibleTotal, long hiddenTotal, long watchingTotal, long animeVisible, long tvVisible, Long lastSyncAt) {}
}

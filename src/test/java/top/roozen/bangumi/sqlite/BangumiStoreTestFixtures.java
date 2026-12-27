package top.roozen.bangumi.sqlite;

import top.roozen.bangumi.model.Bangumi;

public final class BangumiStoreTestFixtures {
    private BangumiStoreTestFixtures() {}

    public static Bangumi oldItem(String id) {
        Bangumi b = new Bangumi();
        Bangumi.BangumiSpec s = new Bangumi.BangumiSpec();
        s.setId(id);
        s.setTitle(id);
        s.setTypeNum(1);
        s.setStatus(0);
        b.setSpec(s);
        return b;
    }
}

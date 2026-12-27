package top.roozen.bangumi;

import org.springframework.stereotype.Component;
import run.halo.app.extension.Scheme;
import run.halo.app.extension.SchemeManager;
import run.halo.app.plugin.BasePlugin;
import run.halo.app.plugin.PluginContext;
import top.roozen.bangumi.model.Bangumi;

@Component
public class BangumiPlugin extends BasePlugin {

    private final SchemeManager schemeManager;

    public BangumiPlugin(PluginContext pluginContext, SchemeManager schemeManager) {
        super(pluginContext);
        this.schemeManager = schemeManager;
    }

    @Override
    public void start() {
        // 保留 Scheme 注册，兼容旧 CRD 资源与模型定义；业务缓存读写走本地 SQLite。
        this.schemeManager.register(Bangumi.class);
    }

    @Override
    public void stop() {
        Scheme scheme = this.schemeManager.get(Bangumi.class);
        if (scheme != null) {
            this.schemeManager.unregister(scheme);
        }
    }
}

package nep.timeline.cirno.configs.settings;

import com.google.gson.annotations.JsonAdapter;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public class ApplicationSettings {
    /**
     * 白名单应用 (packageName#userId).
     *
     * <p>注意: 必须用可变集合. 旧代码用 Set.of(...) 创建的是不可变集合, 首次运行
     * (配置文件还没生成) 时在界面上加白名单会直接抛 UnsupportedOperationException.
     */
    public Set<String> whiteApps = new LinkedHashSet<>(Set.of("com.tencent.mm#0", "com.tencent.mm#999"));

    /**
     * 每个应用单独的冻结选项, key 是 {@code packageName#userId}.
     *
     * <p>注意: 必须用可变 Map 且默认非 null. Gson 反序列化时如果 JSON 里是 null,
     * 会把这里的默认值覆盖成 null, 所以读取方 (AppConfigs / AppOptionsStore) 都要做兜底.
     */
    public Map<String, AppOptions> appOptions = new LinkedHashMap<>();

    /**
     * 用户自定义的「强制保护」应用, key 是 {@code packageName#userId} (也兼容只写包名, 表示所有用户).
     *
     * <p>语义: 绝对保护 —— 不自动冻结、不允许手动冻结、不参与内存回收、不清理子进程.
     * 用于反过来保护内置规则**没有**覆盖到的应用 (例如某个第三方要保活).
     */
    public Set<String> extraProtectedApps = new LinkedHashSet<>();

    /**
     * 「强制忽略保护规则，允许冻结」列表, 格式是 map 布尔:
     * {@code "包名#userId": true} (也兼容只写包名, 表示所有用户).
     *
     * <p>写 {@code true} 之后, 这个应用**内部所有「不许冻结」的判断都会被跳过**
     * (内置白名单 / 系统应用默认保护 / Google 保护 / 代理防护 / 文件选择器 / 自动填充 /
     * 输入法 / 硬保护名单), 只剩 {@code android} (system_server 自身) 不允许放开 —— 冻住它
     * 等于模块自己把宿主杀掉, 没有任何意义.
     *
     * <p>写 {@code false} 或删掉这条 = 恢复默认保护.
     *
     * <p><b>只影响冻结</b>: 内存回收 / 清理子进程仍然按原规则跳过系统应用、内置白名单和
     * 硬保护名单 (见 {@code AppRecord.isProtectedForReclaim()}), 避免「放开冻结」顺手把
     * 系统界面 / 桌面的内存也回收掉.
     *
     * <p>为了兼容更早的预览版 (数组形式), 这里挂了 {@link ForceFreezeMapAdapter}:
     * 数组会按「每项都是 true」读入.
     */
    @JsonAdapter(ForceFreezeMapAdapter.class)
    public Map<String, Boolean> extraFreezeAllowedApps = new LinkedHashMap<>();
}

package spring.ai.example.spring_ai_demo.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import spring.ai.example.spring_ai_demo.entity.User;
import spring.ai.example.spring_ai_demo.service.SysConfigService;
import spring.ai.example.spring_ai_demo.service.UserService;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Controller
public class HomeController {

    /** 博主名片兜底文案（管理员资料缺失时使用） */
    private static final String DEFAULT_AUTHOR_NAME = "博主";
    private static final String DEFAULT_AUTHOR_AVATAR = "/images/default-avatar.svg";
    private static final String DEFAULT_AUTHOR_BIO = "记录技术成长 · 分享编程心得";

    private final UserService userService;
    private final SysConfigService sysConfigService;

    /** 首页顶部封面背景图（/images/xxx.jpg）；留空则用默认渐变占位 */
    @Value("${home.banner-image:}")
    private String bannerImage;

    public HomeController(UserService userService, SysConfigService sysConfigService) {
        this.userService = userService;
        this.sysConfigService = sysConfigService;
    }

    @GetMapping("/")
    public String index(Model model) {
        model.addAttribute("title", "修仙心得 - 首页");
        model.addAttribute("author", loadAuthorCard());

        // 两种形态互斥：轮播开启就只下发图层，不要再给 --home-banner，
        // 否则单图和轮播图层会各自请求一张、白下载一份体积
        List<String> cycle = resolveBannerCycle();
        if (!cycle.isEmpty()) {
            model.addAttribute("bannerImages", cycle);
            // 间隔以毫秒下发到 data-hb-ms：前端只读这一个值安排切换定时器
            model.addAttribute("bannerHbMs", sysConfigService.getHomeBannerSeconds() * 1000L);
            // 只预加载第一张（与图层内联的背景同址，命中同一份缓存）；其余交给页面脚本在 load 后再取
            model.addAttribute("bannerUrl", cycle.get(0));
            return "index";
        }
        // 未配置背景图时不输出 style 属性，页面直接走渐变占位，避免一次 404 请求
        String bannerUrl = hasText(bannerImage) ? bannerImage.trim() : null;
        if (bannerUrl != null) {
            // bannerUrl 用于 head 里的 preload，与 CSS 变量里的地址保持一致才能命中同一份缓存
            model.addAttribute("bannerUrl", bannerUrl);
            model.addAttribute("bannerStyle", "--home-banner: url('" + bannerUrl + "');");
        }
        return "index";
    }

    /**
     * 首页封面轮播图列表：配置中心的 home.banner-cycle.enabled 打开才启用。
     * 图列表存在配置中心（home.banner-images）而不是 properties：
     * 上一版改在配置文件里，每次换图都要重新打包发布，还会被旧 jar 里的残留值顶回去。
     * 开关关闭、或图片列表没配 / 全是空白时，返回空集合，首页退回单图旧行为。
     */
    private List<String> resolveBannerCycle() {
        if (!sysConfigService.getBoolean(SysConfigService.HOME_BANNER_CYCLE)) {
            return List.of();
        }
        return sysConfigService.getHomeBannerImages();
    }

    @GetMapping("/article/{id}")
    public String article(@PathVariable Long id, Model model) {
        model.addAttribute("articleId", id);
        model.addAttribute("title", "文章详情 - 修仙心得");
        return "article";
    }

    @GetMapping("/login")
    public String login() {
        return "login";
    }

    @GetMapping("/register")
    public String register() {
        return "register";
    }

    @GetMapping("/profile")
    public String profile() {
        return "profile";
    }

    /** 他人主页：/user/{id} */
    @GetMapping("/user/{id}")
    public String userHome(@PathVariable Long id, Model model) {
        model.addAttribute("userId", id);
        model.addAttribute("title", "用户主页 - 修仙心得");
        return "user";
    }

    /** 通知中心 */
    @GetMapping("/notifications")
    public String notifications(Model model) {
        model.addAttribute("title", "通知中心 - 修仙心得");
        return "notifications";
    }

    @GetMapping("/write")
    public String write() {
        return "write";
    }

    /**
     * 配置中心（仅管理员，页面内会二次校验角色；非管理员接口会返回 403）。
     * 看板与操控台已合并到 /monitor 同页，这里只做旧链接 / 书签 / 下拉菜单的跳转。
     */
    @GetMapping("/config")
    public String config() {
        return "redirect:/monitor";
    }

    /** 渡劫看板：全站公开入口（数据走 @NoAuth 的 /api/monitor/**），内存曲线 + 右侧渡劫操控台 */
    @GetMapping("/monitor")
    public String monitor(Model model) {
        model.addAttribute("title", "JVM 渡劫看板 - 修仙心得");
        return "monitor";
    }

    /** 访问看板：全站公开入口（数据走 @NoAuth 的 /api/visit/**），展示本站访问热度 */
    @GetMapping("/visits")
    public String visits(Model model) {
        model.addAttribute("title", "访问看板 - 修仙心得");
        return "visits";
    }

    /** 修仙排行榜（人界篇）：只放榜单 —— 境界塔、人物墙、战力榜，数据走 @NoAuth 的 /api/rank/** */
    @GetMapping("/rank")
    public String rank(Model model) {
        model.addAttribute("title", "修仙排行榜 · 人界篇 - 修仙心得");
        return "rank";
    }

    /** 斗法台（人界篇）：选两人自动过招、施法报招，与榜单分成两页 —— 看名次和看打斗是两件事 */
    @GetMapping("/duel")
    public String duel(Model model) {
        model.addAttribute("title", "斗法台 · 人界篇 - 修仙心得");
        return "duel";
    }

    /** 混沌万灵榜：法宝分页榜，数据走 @NoAuth 的 /api/treasures */
    @GetMapping("/treasures")
    public String treasures(Model model) {
        model.addAttribute("title", "混沌万灵榜 · 法宝排行 - 修仙心得");
        return "treasures";
    }

    /** 配置中心（k-v 全表，仅管理员）：从看板里拆出来，避免监控台和改配置混在同一屏 */
    @GetMapping("/settings")
    public String settings(Model model) {
        model.addAttribute("title", "配置中心 - 修仙心得");
        return "settings";
    }

    /** 发布审批中心（仅管理员）：审批列表、草稿预览与人工确认操作。 */
    @GetMapping("/approvals")
    public String approvals(Model model) {
        model.addAttribute("title", "发布审批 - 修仙心得");
        return "approvals";
    }

    /**
     * 容灾切换中心（仅管理员）：集群主备切换 + 切换任务流。
     * 页面路由本身不拦截（项目统一由前端 JWT + 接口二次校验），
     * 数据接口 /api/admin/switch/** 对非 ADMIN 一律返回 403。
     */
    @GetMapping("/failover")
    public String failover(Model model) {
        model.addAttribute("title", "容灾切换中心 - 修仙心得");
        return "failover";
    }

    /**
     * 首页博主名片数据：取站点管理员账号，缺失字段回退到默认文案。
     * 只读单行查询，走主键/角色索引，避免前端再发一次请求。
     */
    private Map<String, String> loadAuthorCard() {
        Map<String, String> card = new HashMap<>();
        card.put("name", DEFAULT_AUTHOR_NAME);
        card.put("avatar", DEFAULT_AUTHOR_AVATAR);
        card.put("bio", DEFAULT_AUTHOR_BIO);

        User admin = userService.lambdaQuery()
                .eq(User::getRole, "ADMIN")
                .eq(User::getStatus, 1)
                .orderByAsc(User::getId)
                .last("LIMIT 1")
                .one();
        if (admin == null) {
            return card;
        }
        if (hasText(admin.getNickname())) {
            card.put("name", admin.getNickname());
        } else if (hasText(admin.getUsername())) {
            card.put("name", admin.getUsername());
        }
        if (hasText(admin.getAvatar())) {
            card.put("avatar", admin.getAvatar());
        }
        if (hasText(admin.getBio())) {
            card.put("bio", admin.getBio());
        }
        return card;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}

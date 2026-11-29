package com.yitu.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 从显式编号提取可核对的顶层条目。
 * 编辑器传普通文本，也允许 Markdown 编号与单层加粗。
 * 仅在主层级从一开始连续编号时确认条目结构。
 * 多个列表重新从一编号、断号或没有数字的材料，仍由模型理解语义。
 */
final class NumberedKnowledge {
    /**
     * 只在行首识别序号，句内的年份和数字不作为条目。
     * 阿拉伯数字可用常见全半角分隔符，标题型编号也能识别。
     * 显式的缩进用于区分总条目和子列表。
     * 捕获正文首行用于图中路标，后续解释留在完整答案里。
     */
    private static final Pattern ROW = Pattern.compile(
            "(?m)^([ \t]*)(?:\\*{1,2})?(?:(\\d{1,4})[.、．)）]|第[ \t]*(\\d{1,4})[ \t]*[条节章])[ \t]*(\\S[^\\r\\n]*)");
    /**
     * AI 用方头括号注明短标题，避免在布局时猜测正文的分隔边界。
     * 手写卡可以没有这种标题，生成联想图时使用首行。
     */
    private static final Pattern HEADING = Pattern.compile("^【([^】]+)】");
    // 同时使用编号与颜色区别分组，颜色循环时依然能识别原顺序。
    private static final String[] COLORS = {"#285c54", "#8a3b41", "#53427c", "#345682"};

    private NumberedKnowledge() {}

    /**
     * 最浅的缩进代表正文的主列表，略过其中缩进的子项。
     * 先找最浅缩进，再读编号，避免正文前的嵌套列表影响判断。
     * 对不满足连续性约定的原文返回空列表，避免误报缺项。
     */
    static List<String> items(String source) {
        // 第一遍只计算缩进，第二遍才读取同层级的条目和顺序。
        var matches = ROW.matcher(source);
        int indent = Integer.MAX_VALUE;
        while (matches.find()) indent = Math.min(indent, matches.group(1).length());
        matches.reset();
        var items = new ArrayList<String>();
        while (matches.find()) {
            if (matches.group(1).length() != indent) continue;
            /**
             * 两种编号格式分别使用不同的捕获组。
             * 断号、重复或不从一开始都放弃结构识别。
             * 返回空只表示缺少确定的编号，原文仍完整进入加工。
             */
            String number = matches.group(2) != null ? matches.group(2) : matches.group(3);
            if (Integer.parseInt(number) != items.size() + 1) return List.of();
            items.add(matches.group(4).strip());
        }
        // 单项普通问答仍走原有联想图流程，避免把编序的短卡强制画成路线。
        return items.size() < 2 ? List.of() : items;
    }

    /**
     * 要求显式编号与原文对齐，并检查每项真的有短标题和正文。
     * 标题和编号只能验证结构，事实覆盖仍需要用户审核。
     * 兼容模型偶尔用 Markdown 加粗包住整个标题。
     */
    static boolean complete(int expected, List<String> answer) {
        /**
         * 先核对总数；顺序、断号、重号已经在提取时检查。
         * 不要求模型沿用原文标题，用户仍可对照原文修订标题。
         * 只有一个路标但没有解释的答案也不能写回。
         */
        return answer.size() == expected && answer.stream().allMatch(item -> {
            String plain = item.replace("**", "").strip();
            var title = HEADING.matcher(plain);
            return title.find() && !title.group(1).isBlank() && !plain.substring(title.end()).isBlank();
        });
    }

    /**
     * 优先采纳约定的短标题，同时接受手工维护的普通编号答案。
     * 图只提取每项第一行的短线索，完整解释继续由参考答案呈现。
     * 列表按阅读顺序分组，组内最多四个路标；多组自然向下排。
     * XML 属性由程序生成，内容文本编码后再插入。
     * 任何来自答案的文本都不会作为 SVG 标签、属性或路径解释。
     * 生成结果仍经原有素材校验、落盘和事务写回。
     */
    static String draw(String title, List<String> items) {
        /**
         * 每组固定四项，产生的画布随组数延伸。
         * 两列宽度保持固定，避免把长列表挤到单个屏幕高度。
         * 最后一组不足四项时只绘制现有路标。
         * 标题栏单独占高，任何条目都不会覆盖总标题。
         */
        int groups = (items.size() + 3) / 4;
        int height = 116 + (groups + 1) / 2 * 216;
        /**
         * 画布尺寸由同一批组计算，最后一行仍留出边距。
         * 背景与标题作为几何元素，允许资源清理器按统一规则处理。
         * 文字不依赖外部字体文件，浏览器使用设备上可用的字形。
         */
        var svg = new StringBuilder("""
                <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 820 %d">
                <rect width="820" height="%d" fill="#f4eee4"/>
                <rect width="820" height="94" fill="#211e22"/>
                """.formatted(height, height));
        label(svg, 25, 31, 15, "#ebbf99", "记忆路线  ·  " + items.size() + " 条");
        label(svg, 25, 68, 25, "#fff8ed", limit(title, 28));
        /**
         * 左右交错的组别按行递增，颜色同时搭配序号标识。
         * 展示行的编号对齐参考答案的次序。
         * 文本限制按 Unicode 码点，避免切断代理对。
         * 只有超出卡片空间的标题缩略，正文和历史保留。
         */
        for (int group = 0; group < groups; group++) {
            /**
             * 宽度包含组间隔，偶数组放右侧。
             * 每两组换一行，计数仍按原顺序从左到右。
             * 组编号的上界取条目数，尾组不会显示虚构编号。
             */
            int x = 16 + group % 2 * 402;
            int y = 110 + group / 2 * 216;
            int end = Math.min(group * 4 + 4, items.size());
            String color = COLORS[group % COLORS.length];
            svg.append("""
                    <rect x="%d" y="%d" width="386" height="202" rx="14" fill="#fffcf6" stroke="#e3d9cb"/>
                    """.formatted(x, y));
            label(svg, x + 17, y + 28, 16, color, "第 " + (group * 4 + 1) + "–" + end + " 条");
            /**
             * 固定行基准限制标题在色块内的位置。
             * 组内序号只作为回忆线索，答案仍在编辑和复习页可读。
             * 避免把同一条完整解释复制到图片，降低小屏文字密度。
             */
            for (int index = group * 4; index < end; index++) {
                int baseline = y + 62 + index % 4 * 35;
                // 对旧稿的 Markdown 加粗仅移除标记，正文快照不会被改写。
                String item = items.get(index).replace("**", "");
                var heading = HEADING.matcher(item);
                String cue = limit(heading.find() ? heading.group(1) : item, 18);
                label(svg, x + 17, baseline, 16, "#28232d", (index + 1) + "  ·  " + cue);
            }
        }
        return svg.append("</svg>").toString();
    }

    /** 保留完整的 Unicode 字符，末尾省略号表示只展示回忆线索。 */
    private static String limit(String value, int limit) {
        // 计数与截断都使用码点，截断后含省略号仍不超过目标长度。
        if (value.codePointCount(0, value.length()) <= limit) return value;
        return value.substring(0, value.offsetByCodePoints(0, limit - 1)) + "…";
    }

    /**
     * 文字由原文或草稿提供，按 XML 文本节点转义。
     * 位置和样式属性只使用固定值或布局计算得到的整数。
     */
    private static void label(StringBuilder svg, int x, int y, int size, String color, String text) {
        // 先转义与号，之后插入的实体因此不会被重复编码。
        svg.append("""
                <text x="%d" y="%d" font-size="%d" font-family="sans-serif" fill="%s">%s</text>
                """.formatted(x, y, size, color, text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")));
    }
}

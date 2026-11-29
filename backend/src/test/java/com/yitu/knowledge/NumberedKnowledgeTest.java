package com.yitu.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class NumberedKnowledgeTest {
    @Test
    void acceptsMarkdownAndNumberedHeadingsWithoutTreatingNestedItemsAsTopLevel() {
        String original = """
                1. **宗法秩序**
                   1. 子项
                   2. 子项二
                注：材料备注
                第2节 领导方式
                3、比较
                """;
        assertThat(NumberedKnowledge.items(original)).containsExactly("**宗法秩序**", "领导方式", "比较");
        assertThat(NumberedKnowledge.items("第1节 甲\r\n第2节 乙")).containsExactly("甲", "乙");
        assertThat(NumberedKnowledge.items("1. 甲\n3. 丙")).isEmpty();
        assertThat(NumberedKnowledge.items("1. 甲\n2. 乙\n1. 新列表")).isEmpty();
        assertThat(NumberedKnowledge.items("一个普通段落")).isEmpty();
    }

    @Test
    void rejectsTruncatedAndEmptyItemsAndUsesAllFourteenLabelsInSvg() {
        String full = IntStream.rangeClosed(1, 14).mapToObj(n -> n + ". 【线索" + n + "】保留规则。")
                .collect(java.util.stream.Collectors.joining("\n"));
        var items = NumberedKnowledge.items(full);
        assertThat(NumberedKnowledge.complete(14, items)).isTrue();
        assertThat(NumberedKnowledge.complete(14, items.subList(0, 13))).isFalse();
        assertThat(NumberedKnowledge.complete(14, NumberedKnowledge.items(full.replace("【线索14】保留规则。", "【线索14】")))).isFalse();
        String svg = NumberedKnowledge.draw("标题 <A&B>", items);
        assertThat(svg).contains("记忆路线", "标题 &lt;A&amp;B&gt;", "13–14 条")
                .doesNotContain("保留规则", "<script");
        assertThat(Pattern.compile("·  线索[0-9]+").matcher(svg).results()).hasSize(14);
    }
}

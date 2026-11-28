package com.yitu.asset;

import com.yitu.common.web.Api;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * 在服务端清理 SVG 的主动内容，
 * 同时保留正常图形和局部引用。
 * 文档拒绝 DTD 和外部实体；
 * 只有图形命名空间能进入结果。
 * 普通渐变、滤镜、遮罩、裁剪以及文字不必转为位图。
 *
 * 同一种图形可从生成或编辑进入。
 * 两种写入都先经过文档验证。
 * 文档只能使用 SVG 根及图形节点。
 * XML 处理不读取磁盘上的外部实体。
 * 根之外的处理说明不发布。
 * 常见本地图案可以引用已有节点。
 * 向站外加载资源不是联想图必需能力。
 * 字体仍可以使用标准文字属性表达。
 * 予以清理的属性会从最终源码移除。
 * 下载与预览不会使用原未清理字符串。
 * 体积和复杂度适合移动设备浏览。
 * 浏览页面本身也通过独立策略隔离风险。
 */
final class SvgMarkup {
    private static final String SVG = "http://www.w3.org/2000/svg";
    private static final String LINK = "http://www.w3.org/1999/xlink";
    private static final Set<String> ACTIVE = Set.of("script", "foreignobject", "style", "image", "a",
            "animate", "animatemotion", "animatetransform", "set", "discard", "handler", "feimage");
    private static final Pattern FRAGMENT = Pattern.compile("#[\\p{L}\\p{N}_:.-]+");
    private static final Pattern LOCAL_PAINT = Pattern.compile("url\\(\\s*['\"]?#[\\p{L}\\p{N}_:.-]+['\"]?\\s*\\)", Pattern.CASE_INSENSITIVE);
    private SvgMarkup() {}

    /**
     * 解析并重新序列化单个根节点。
     * 不保留文档级处理指令，
     * 避免原始 XML 指向样式表。
     * 限制字节、元素数量以及嵌套深度，
     * 避免图形过大影响编辑器。
     */
    static byte[] clean(String markup) {
        byte[] input = markup.getBytes(StandardCharsets.UTF_8);
        if (input.length == 0 || input.length > 1024 * 1024) throw Api.invalid("SVG 为空或超过 1 MiB");
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            /**
             * 每次清理创建独立解析器。
             * 不共享可变的 DOM 或 Transformer。
             * 校验失败统一产生对用户可读的错误。
             * 不会暴露解析异常中的磁盘位置。
             * 字符编码按 UTF-8 传入。
             * 文档根需要正确命名空间。
             */
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            Element root = builder.parse(new ByteArrayInputStream(input)).getDocumentElement();
            if (!SVG.equals(root.getNamespaceURI()) || !"svg".equals(root.getLocalName())) {
                throw Api.invalid("图片必须包含有效的 SVG 根元素");
            }
            clean(root, 0, new int[1]);
            var transformers = TransformerFactory.newInstance();
            transformers.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            var output = new ByteArrayOutputStream();
            transformers.newTransformer().transform(new DOMSource(root), new StreamResult(output));
            return output.toByteArray();
        } catch (ParserConfigurationException | SAXException | TransformerException | IOException error) {
            throw Api.invalid("SVG 内容无法解析");
        }
    }

    /**
     * 递归保留图形和文本；
     * active 元素整体丢弃。
     */
    /**
     * 过滤时先保存下一个兄弟节点。
     * 删除当前元素不会跳过后续元素。
     * 指定深度和计数可限制递归成本。
     * 外部资源节点连同子树一起删除。
     * 对于文字保留正常可读内容。
     * 删除指令之后再序列化安全节点。
     */
    private static void clean(Element element, int depth, int[] count) {
        if (depth > 64 || ++count[0] > 3000) throw Api.invalid("SVG 元素太多或嵌套过深");
        var attributes = element.getAttributes();
        for (int index = attributes.getLength() - 1; index >= 0; index--) {
            Node attr = attributes.item(index);
            if (!safe(attr)) attributes.removeNamedItem(attr.getNodeName());
        }
        for (Node node = element.getFirstChild(); node != null;) {
            Node next = node.getNextSibling();
            if (node instanceof Element child && SVG.equals(child.getNamespaceURI())
                    && !ACTIVE.contains(child.getLocalName().toLowerCase(Locale.ROOT))) {
                clean(child, depth + 1, count);
            } else if (node.getNodeType() != Node.TEXT_NODE && node.getNodeType() != Node.CDATA_SECTION_NODE) {
                element.removeChild(node);
            }
            node = next;
        }
    }

    /**
     * 仅允许 href 指向文档内片段。
     * 样式声明可保留常见属性和局部 paint 引用；
     * 拒绝 CSS 转义、注释和导入，
     * 防止通过混淆构造外部 URL。
     *
     * 名称空间声明不承载源文执行权。
     * 链接属性只能定位到同一个 SVG 内。
     * 事件属性不能跟着文档进入浏览器。
     * 引号内的片段允许常见绘制方式。
     * 能指向外部的语法不会保留。
     * 已有图形元素无需靠脚本动态生成。
     * CSS 只保留不会引用外部资源的部分。
     * 文本内容由 XML 序列化进行转义。
     */
    private static boolean safe(Node attribute) {
        String name = attribute.getLocalName().toLowerCase(Locale.ROOT);
        String value = attribute.getNodeValue().strip();
        String namespace = attribute.getNamespaceURI();
        if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(namespace)) return true;
        if (name.startsWith("on") || "base".equals(name) || "src".equals(name)) return false;
        if (namespace != null && !LINK.equals(namespace)
                && !(XMLConstants.XML_NS_URI.equals(namespace) && ("space".equals(name) || "lang".equals(name)))) {
            return false;
        }
        if ("href".equals(name)) return FRAGMENT.matcher(value).matches();
        if (LINK.equals(namespace)) return false;
        String remaining = LOCAL_PAINT.matcher(value).replaceAll("").toLowerCase(Locale.ROOT);
        return !remaining.contains("url") && !remaining.contains("\\") && !remaining.contains("/*")
                && !remaining.contains("@") && !remaining.contains("javascript:") && !remaining.contains("image(")
                && !remaining.contains("image-set(") && !remaining.contains("var(");
    }
}

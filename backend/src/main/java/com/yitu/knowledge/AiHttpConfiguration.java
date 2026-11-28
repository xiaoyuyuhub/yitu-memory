package com.yitu.knowledge;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.ResponseErrorHandler;
import org.springframework.web.client.RestClientResponseException;

/**
 * 保留模型 HTTP 错误的状态和 Retry-After。
 * Starter 默认把错误转为只有文字消息的异常，
 * 许可和退避无法可靠地从该异常取结构化信息。
 * 只改变错误响应保留方式，
 * 模型调用仍走官方适配器。
 * 响应正文可能回显用户内容，不能放入异常。
 */
@Configuration
@ConditionalOnProperty(name = "spring.ai.model.chat", havingValue = "deepseek")
class AiHttpConfiguration {
    /**
     * 其余工作由持久任务处理。
     * 提供商返回限流头时可按值退避，
     * HTTP 401 等永久错误会直接结束任务。
     * 不读取或附带远程错误正文。
     */
    @Bean
    /**
     * 自定义处理器由模型 Starter 注入。
     * 正常响应的格式选择不受影响。
     * 结构化状态可直接判断是否继续尝试。
     * 异常不需要保存远端的错误正文。
     * 标准响应头仅用于本作业的退避控制。
     */
    ResponseErrorHandler aiHttpErrors() {
        return new ResponseErrorHandler() {
            /**
             * 只有出错的状态才进入错误转换，
             * 成功照常由 Starter 解码。
             */
            @Override
            public boolean hasError(ClientHttpResponse response) throws java.io.IOException {
                return response.getStatusCode().isError();
            }

            /**
             * 转交状态码与响应头用于分类，
             * 不保存提供商返回的私人正文。
             * 错误信息也不包含 URI 或调用密钥。
             */
            @Override
            public void handleError(URI uri, HttpMethod method, ClientHttpResponse response)
                    throws java.io.IOException {
                throw new RestClientResponseException("模型返回 HTTP 错误", response.getStatusCode(),
                        response.getStatusText(), response.getHeaders(), new byte[0], StandardCharsets.UTF_8);
            }
        };
    }
}

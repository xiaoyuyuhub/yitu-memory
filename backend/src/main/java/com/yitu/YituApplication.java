package com.yitu;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 忆途后端的启动入口。
 * 使用根包 com.yitu 扫描各业务模块，
 * 登录、复习和后续领域共享同一个应用进程。
 * 数据源迁移由 Spring 启动流程执行；
 * 应用未就绪时网关仍可独立提供静态文件。
 *
 * 应用边界
 * 包扫描只覆盖本项目代码，
 * 数据库、认证和模型端口由依赖注入完成装配。
 * 默认启动不装配 DeepSeek，
 * 允许只运行数据库与本地知识功能。
 * 生产 prefix 在 Servlet 上下文生效；
 * Controller 保留应用内相对路径。
 * 运行时部署参数由 Spring 读取，
 * 业务代码不拼接宿主机地址。
 * 进程启动成功只代表技术底座就绪，
 * 完整浏览器连通性通过独立入口验证。
 * 运行日志由容器收集，入口不会输出账号初始口令或其他环境参数。
 */
@SpringBootApplication
public class YituApplication {
    /**
     * 交由 Spring Boot 解析部署参数。
     * 主机和容器使用同一个入口与配置契约。
     * 初始化异常沿启动链传播，避免以半初始化状态接受用户写入。
     */
    public static void main(String[] args) {
        SpringApplication.run(YituApplication.class, args);
    }
}

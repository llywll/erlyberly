package com.erlyberly.web;

import erlyberly.PrefBind;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.logging.Logger;

/**
 * erlyberly Web 版入口。
 * <p>
 * 通过 Maven 依赖 erlyberly-core 复用 NodeAPI 及核心类。
 * 本服务不创建任何窗口，不做任何渲染，也不需要 UI 平台线程。
 */
@SpringBootApplication
@EnableScheduling
public class WebApplication {

    private static final Logger LOG = Logger.getLogger(WebApplication.class.getName());

    public static void main(String[] args) {
        // 加载配置文件（~/.config/.erlyberly2）
        try {
            PrefBind.setup();
        } catch (Exception e) {
            LOG.warning("failed to load preferences: " + e);
        }
        // 设置术语格式化器（NodeAPI/TraceLog 的 toString 依赖它）
        TermFormatterSetup.configure();
        SpringApplication.run(WebApplication.class, args);
    }
}

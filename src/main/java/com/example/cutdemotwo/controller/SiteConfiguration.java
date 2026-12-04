package com.example.cutdemotwo.controller;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Duration;

/** 默认进入新版应用，并对静态产物实施分层缓存策略；历史页面保留显式兼容入口。 */
@Configuration
public class SiteConfiguration implements WebMvcConfigurer {
    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController("/", "/app/");
        registry.addRedirectViewController("/app", "/app/");
        registry.addViewController("/app/").setViewName("forward:/app/index.html");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // Vite 带内容哈希产物（JS/CSS/字体等）支持 1 年不可变强缓存
        registry.addResourceHandler("/app/assets/**")
                .addResourceLocations("classpath:/static/app/assets/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
        // 应用入口 HTML 与其余非哈希文件始终协商验证，避免发布后浏览器停留旧入口
        registry.addResourceHandler("/app/**")
                .addResourceLocations("classpath:/static/app/")
                .setCacheControl(CacheControl.noCache().mustRevalidate());
        // OpenAPI 契约与文档页始终协商验证
        registry.addResourceHandler("/api-v2/**")
                .addResourceLocations("classpath:/static/api-v2/")
                .setCacheControl(CacheControl.noCache().mustRevalidate());
    }
}

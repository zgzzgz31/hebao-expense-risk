package com.hebao.config;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 有界虚拟线程后置执行器：承接 TransactionSynchronization.afterCommit() 内的 REQUIRES_NEW 数据库操作与外部 I/O，
 * 确保外层业务事务先完整释放 HikariCP 连接，彻底杜绝高并发连接池自死锁。
 */
@Component
public class PostCommitExecutor {

    private static final Logger log = LoggerFactory.getLogger(PostCommitExecutor.class);

    private final ThreadPoolExecutor executor;

    public PostCommitExecutor() {
        this.executor = new ThreadPoolExecutor(
                4,
                16,
                30L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(1024),
                Thread.ofVirtual().name("hebao-post-commit-", 0).factory(),
                (runnable, pool) -> log.warn("后置虚拟线程队列已满，跳过快速路径任务（将由定时补偿/懒加载兜底）")
        );
        this.executor.allowCoreThreadTimeOut(true);
    }

    public void submit(String taskName, Runnable task) {
        if (task == null) {
            return;
        }
        Map<String, String> capturedMdc = MDC.getCopyOfContextMap();
        try {
            executor.execute(() -> {
                if (capturedMdc != null) {
                    MDC.setContextMap(capturedMdc);
                }
                try {
                    task.run();
                } catch (Throwable throwable) {
                    log.warn("后置异步任务执行异常 task={}: {}", taskName, throwable.getMessage());
                } finally {
                    MDC.clear();
                }
            });
        } catch (RuntimeException exception) {
            log.warn("提交后置异步任务失败 task={}: {}", taskName, exception.getMessage());
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}

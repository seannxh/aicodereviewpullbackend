package com.sean.code_review.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

@Configuration
public class AsyncConfig {

    /**
     * Two reviews at a time. Waiting reviews are rows in the database, not tasks in here: a task only says "go and
     * look", so one spare is enough and any more can be dropped.
     */
    @Bean("reviewExecutor")
    public TaskExecutor reviewExecutor(AppProperties app) {
        if (app.synchronousReviews()) {
            return new SyncTaskExecutor();
        }
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(1);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.DiscardPolicy());
        // a review that is nearly done gets to finish before the server stops (Render allows 30 seconds)
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(25);
        executor.setThreadNamePrefix("review-");
        return executor;
    }
}

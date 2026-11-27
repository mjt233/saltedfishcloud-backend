package com.sfc.task.constants;

import com.sfc.task.model.AsyncTaskRecord;
import com.xiaotao.saltedfishcloud.service.message.mq.Topic;

/**
 * 异步任务相关的消息队列主题。
 */
public interface TaskMQTopic {

    /**
     * 新任务发布广播主题。消息体为任务id。<br>
     * 用于唤醒正在长轮询等待任务的执行者（core 本地 worker 与微服务 worker）。
     */
    Topic<Long> TASK_PUBLISH = new Topic<>(() -> "async_task_publish") {};

    /**
     * 前缀类型的消息主题
     */
    interface Prefix {

        /**
         * 异步任务执行退出消息
         */
        String ASYNC_TASK_EXIT = "async_task_exit/";

        /**
         * 异步任务日志更新
         */
        String ASYNC_TASK_LOG = "async_task_log/";
    }

    interface Get {
        /**
         * 异步任务日志更新
         * @param taskId 任务id
         */
        static Topic<String> ASYNC_TASK_LOG(Long taskId) {
            return new Topic<>(() -> Prefix.ASYNC_TASK_LOG + taskId) {};
        }

        /**
         * 异步任务执行退出消息
         * @param taskId 任务id
         */
        static Topic<AsyncTaskRecord> ASYNC_TASK_EXIT(Long taskId) {
            return new Topic<>(() -> Prefix.ASYNC_TASK_EXIT + taskId) {};
        }
    }
}

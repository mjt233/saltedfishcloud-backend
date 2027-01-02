package com.xiaotao.saltedfishcloud.service.log;

import com.sfc.cloud.data.utils.SfcDBUtils;
import com.xiaotao.saltedfishcloud.model.po.LogRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.transaction.TransactionDefinition;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 带队列缓冲的日志记录存储接口实现。添加的日志记录不会立即写入存储，而是先放入队列中，由后台线程异步分批写入存储。
 * <p>
 * 子类只需实现 {@link #doSaveRecords(List)} 完成批量持久化。存储器激活时启动后台消费线程，
 * 停止时先排空队列中已入队的记录再结束线程；Spring 容器关闭时同样会停止并排空队列。
 * </p>
 */
@Slf4j
public abstract class AbstractQueueLogRecordStorage extends AbstractLogRecordStorage implements DisposableBean {
    /**
     * 日志队列容量
     */
    private static final int QUEUE_CAPACITY = 2048;

    /**
     * 单次批量写入的最大日志记录数
     */
    private static final int BATCH_SIZE = 100;

    /**
     * 日志记录入队的最长等待时间（毫秒）
     */
    private static final long OFFER_TIMEOUT_MILLIS = 250;

    /**
     * 后台消费线程空闲时等待新日志记录的时间（毫秒）
     */
    private static final long POLL_TIMEOUT_MILLIS = 200;

    /**
     * 停止存储器时等待后台消费线程结束的最长时间（毫秒）
     */
    private static final long STOP_WAIT_MILLIS = 5000;

    /**
     * 待写入存储的日志记录队列
     */
    private final BlockingQueue<LogRecord> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);

    /**
     * 未能保存的日志记录数量
     */
    private final AtomicLong failCount = new AtomicLong(0);

    /**
     * 生命周期变更锁，避免并发激活或停止时创建多个后台消费线程
     */
    private final Object lifecycleLock = new Object();

    /**
     * 当前后台消费线程的运行标记，停止时置为 false，使线程在排空队列后退出
     */
    private volatile AtomicBoolean workerRunning;

    /**
     * 当前后台消费线程
     */
    private volatile Thread workerThread;

    @Override
    public void saveRecord(LogRecord logRecord) {
        // 后台消费线程自身产生的日志（如批量写入失败的错误日志）不再回收到本存储器，避免持续写入失败时形成自循环
        if (!isActive() || Thread.currentThread() == workerThread) {
            return;
        }
        pushQueue(logRecord);
    }

    /**
     * 将日志记录放入队列，等待后台线程批量写入存储；队列已满或等待入队时被中断则丢弃并计入失败数。
     * @param logRecord 待写入的日志记录
     */
    protected void pushQueue(LogRecord logRecord) {
        try {
            if (!queue.offer(logRecord, OFFER_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                recordDrop("日志队列已满，等待" + OFFER_TIMEOUT_MILLIS + "ms后仍无法入队，丢弃该日志记录");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            recordDrop("等待日志记录入队时被中断，丢弃该日志记录");
        }
    }

    /**
     * 记录一条被丢弃的日志记录并输出告警日志。
     * @param reason 丢弃原因
     */
    private void recordDrop(String reason) {
        long failed = failCount.incrementAndGet();
        log.warn("[日志存储]{}，累计失败{}条", reason, failed);
    }

    @Override
    public void active() {
        synchronized (lifecycleLock) {
            super.active();
            if (workerThread != null && workerThread.isAlive()) {
                return;
            }
            AtomicBoolean running = new AtomicBoolean(true);
            Thread thread = new Thread(() -> consumeLoop(running), "log-record-storage-" + getName());
            thread.setDaemon(true);
            workerRunning = running;
            workerThread = thread;
            thread.start();
        }
    }

    @Override
    public void stop() {
        synchronized (lifecycleLock) {
            super.stop();
            AtomicBoolean running = workerRunning;
            workerRunning = null;
            Thread thread = workerThread;
            workerThread = null;
            if (running != null) {
                running.set(false);
            }
            joinWorker(thread);
            // 后台线程已结束但队列仍可能有残留（例如写入抛出 Error 或停止期间刚好有记录入队），在当前线程补写
            if (thread == null || !thread.isAlive()) {
                flushRemaining();
            }
        }
    }

    @Override
    public void destroy() {
        stop();
    }

    /**
     * 等待后台消费线程结束。
     * @param thread 后台消费线程，可能为 null
     */
    private void joinWorker(Thread thread) {
        if (thread == null || thread == Thread.currentThread()) {
            return;
        }
        try {
            thread.join(STOP_WAIT_MILLIS);
            if (thread.isAlive()) {
                log.warn("[日志存储]{}等待后台日志写入线程结束超时（{}ms），剩余日志将由后台线程继续写入", getName(), STOP_WAIT_MILLIS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 后台消费线程主循环，从队列取出日志记录并分批写入存储。运行标记置为 false 后会先排空队列再退出。
     * @param running 当前后台消费线程的运行标记
     */
    private void consumeLoop(AtomicBoolean running) {
        try {
            while (running.get() || !queue.isEmpty()) {
                LogRecord first = queue.poll(POLL_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                List<LogRecord> batch = new ArrayList<>(BATCH_SIZE);
                batch.add(first);
                queue.drainTo(batch, BATCH_SIZE - batch.size());
                flushBatch(batch);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            flushRemaining();
        }
    }

    /**
     * 将队列中剩余日志记录按批次全部写入存储。
     */
    private void flushRemaining() {
        List<LogRecord> batch = new ArrayList<>(BATCH_SIZE);
        while (queue.drainTo(batch, BATCH_SIZE) > 0) {
            flushBatch(batch);
            batch.clear();
        }
    }

    /**
     * 批量写入一批日志记录。写入异常时丢弃该批次并计入失败数，不中断后台消费线程。
     * @param batch 待写入的日志记录
     */
    private void flushBatch(List<LogRecord> batch) {
        try {
            SfcDBUtils.executeWithTransactional(TransactionDefinition.PROPAGATION_REQUIRES_NEW, () -> doSaveRecords(batch));
        } catch (Exception e) {
            failCount.addAndGet(batch.size());
            log.error("[日志存储]{}批量写入{}条日志记录失败，已丢弃该批次", getName(), batch.size(), e);
        }
    }

    /**
     * 批量保存日志记录，由子类实现具体的持久化逻辑。
     * <p>传入的列表仅对本次调用有效，实现方不应保留其引用或修改其内容。</p>
     * @param logRecords 待保存的日志记录列表，保证非空
     */
    protected abstract void doSaveRecords(List<LogRecord> logRecords);

    @Override
    protected void doSaveRecord(LogRecord logRecord) {
        doSaveRecords(List.of(logRecord));
    }
}

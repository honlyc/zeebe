/*
 * Copyright Camunda Services GmbH and/or licensed to Camunda Services GmbH under
 * one or more contributor license agreements. See the NOTICE file distributed
 * with this work for additional information regarding copyright ownership.
 * Licensed under the Zeebe Community License 1.1. You may not use this file
 * except in compliance with the Zeebe Community License 1.1.
 */
package io.camunda.zeebe.engine.processing.job;

import static io.camunda.zeebe.util.sched.clock.ActorClock.currentTimeMillis;

import io.camunda.zeebe.engine.processing.streamprocessor.ReadonlyProcessingContext;
import io.camunda.zeebe.engine.processing.streamprocessor.StreamProcessorLifecycleAware;
import io.camunda.zeebe.engine.processing.streamprocessor.writers.TypedCommandWriter;
import io.camunda.zeebe.engine.state.immutable.JobState;
import io.camunda.zeebe.protocol.record.intent.JobIntent;
import io.camunda.zeebe.util.sched.ScheduledTimer;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

public final class JobTimeoutTrigger implements StreamProcessorLifecycleAware {
  public static final Duration TIME_OUT_POLLING_INTERVAL = Duration.ofSeconds(30);
  private final JobState state;

  private ScheduledTimer timer;
  private TypedCommandWriter writer;
  private ReadonlyProcessingContext processingContext;

  public JobTimeoutTrigger(final JobState state) {
    this.state = state;
  }

  @Override
  public void onRecovered(final ReadonlyProcessingContext processingContext) {
    this.processingContext = processingContext;
    timer =
        this.processingContext
            .getActor()
            .runAtFixedRate(TIME_OUT_POLLING_INTERVAL, this::deactivateTimedOutJobs);
    writer = processingContext.getLogStreamWriter();
  }

  @Override
  public void onClose() {
    cancelTimer();
  }

  @Override
  public void onFailed() {
    cancelTimer();
  }

  @Override
  public void onPaused() {
    cancelTimer();
  }

  @Override
  public void onResumed() {
    if (timer == null) {
      timer =
          processingContext
              .getActor()
              .runAtFixedRate(TIME_OUT_POLLING_INTERVAL, this::deactivateTimedOutJobs);
    }
  }

  private void cancelTimer() {
    if (timer != null) {
      timer.cancel();
      timer = null;
    }
  }

  /**
   * 去重：原逻辑每 30s 会对“已过期但 TIME_OUT 尚未被处理”的 job 重复写入 TIME_OUT，积压越大重复越多。
   * 这里记录已写过 TIME_OUT 的 jobKey 及其 deadline，同一 deadline 只写一次。
   * 仅保存在内存、不写入状态，不影响重放的确定性；leader 切换后清空，最多重复写一次。
   * TIME_OUT 被处理后 deadline 会从状态中删除，对应条目在下一轮扫描时自然移除；
   * job 被重新激活后 deadline 改变，会正常再写入新的 TIME_OUT。
   */
  private Map<Long, Long> pendingTimeOuts = new HashMap<>();

  void deactivateTimedOutJobs() {
    final long now = currentTimeMillis();
    final Map<Long, Long> stillPending = new HashMap<>();
    state.forEachTimedOutEntry(
        now,
        (key, record) -> {
          final long deadline = record.getDeadline();
          final Long writtenDeadline = pendingTimeOuts.get(key);
          if (writtenDeadline != null && writtenDeadline == deadline) {
            stillPending.put(key, deadline);
            return true;
          }

          writer.reset();
          writer.appendFollowUpCommand(key, JobIntent.TIME_OUT, record);

          final boolean written = writer.flush() >= 0;
          if (written) {
            stillPending.put(key, deadline);
          }
          return written;
        });
    pendingTimeOuts = stillPending;
  }
}

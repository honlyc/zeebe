/*
 * Copyright Camunda Services GmbH and/or licensed to Camunda Services GmbH under
 * one or more contributor license agreements. See the NOTICE file distributed
 * with this work for additional information regarding copyright ownership.
 * Licensed under the Zeebe Community License 1.1. You may not use this file
 * except in compliance with the Zeebe Community License 1.1.
 */
package io.camunda.zeebe.engine.processing.streamprocessor;

import io.camunda.zeebe.engine.processing.streamprocessor.CommandProcessor.CommandControl;
import io.camunda.zeebe.engine.processing.streamprocessor.sideeffect.SideEffectProducer;
import io.camunda.zeebe.engine.processing.streamprocessor.writers.StateWriter;
import io.camunda.zeebe.engine.processing.streamprocessor.writers.TypedCommandWriter;
import io.camunda.zeebe.engine.processing.streamprocessor.writers.TypedRejectionWriter;
import io.camunda.zeebe.engine.processing.streamprocessor.writers.TypedResponseWriter;
import io.camunda.zeebe.engine.processing.streamprocessor.writers.TypedStreamWriter;
import io.camunda.zeebe.engine.processing.streamprocessor.writers.Writers;
import io.camunda.zeebe.engine.state.KeyGenerator;
import io.camunda.zeebe.protocol.impl.record.UnifiedRecordValue;
import io.camunda.zeebe.protocol.impl.record.value.job.JobRecord;
import io.camunda.zeebe.protocol.record.RejectionType;
import io.camunda.zeebe.protocol.record.intent.Intent;
import io.camunda.zeebe.protocol.record.intent.JobIntent;
import java.util.Arrays;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Decorates a command processor with simple accept and reject logic.
 *
 * <p>On accept it writes the state corresponding to successfully processing the command (e.g.
 * process instance creation: CREATE => CREATED); and responds if it was a client command that
 * should be responded to.
 *
 * <p>On reject it writes a command rejection
 *
 * @param <T> the record value type
 */
public final class CommandProcessorImpl<T extends UnifiedRecordValue>
    implements TypedRecordProcessor<T>, CommandControl<T> {

  private static final Logger LOG = LoggerFactory.getLogger("io.camunda.zeebe.engine.CommandProcessorImpl");

  /**
   * 应急开关：集群积压卡死时，把指定流程的 job 超时（TIMED_OUT）强制改为 COMPLETED，直接删除 job，
   * 打断“超时 -> 重新激活 -> 再超时”的循环。代价：对应服务任务不会继续推进，流程实例会停在该节点，需要业务补偿。
   *
   * <p>环境变量 YUNTI_FORCE_COMPLETE_TIMED_OUT_JOBS=true 开启，默认关闭；修改后需重启 broker 生效。
   */
  private static final boolean FORCE_COMPLETE_TIMED_OUT_JOBS =
      Boolean.parseBoolean(System.getenv("YUNTI_FORCE_COMPLETE_TIMED_OUT_JOBS"));

  /**
   * 应急开关生效的流程（bpmnProcessId，逗号分隔）。环境变量 YUNTI_FORCE_COMPLETE_PROCESSES 覆盖，配置为 * 表示所有流程。
   */
  private static final String DEFAULT_FORCE_COMPLETE_PROCESSES =
      "yunti-cvm-upgrade-process,yunti-return-cbs-process,yunti_temporary_policy_apply,"
          + "packer-task-process,yunti-tke-cvm-process,modify-and-reserve-process,"
          + "yunti-return-cvm-process,yunti-apply-cvm-process";

  private static final Set<String> FORCE_COMPLETE_PROCESSES = parseProcesses();

  private static final boolean FORCE_COMPLETE_ALL_PROCESSES =
      FORCE_COMPLETE_PROCESSES.contains("*");

  private final CommandProcessor<T> wrappedProcessor;

  private final KeyGenerator keyGenerator;
  private final StateWriter stateWriter;
  private final TypedRejectionWriter rejectionWriter;
  private final TypedCommandWriter commandWriter;

  private boolean isAccepted;
  private long entityKey;

  private Intent newState;
  private T updatedValue;

  private RejectionType rejectionType;
  private String rejectionReason;

  public CommandProcessorImpl(
      final CommandProcessor<T> commandProcessor,
      final KeyGenerator keyGenerator,
      final Writers writers) {
    wrappedProcessor = commandProcessor;
    this.keyGenerator = keyGenerator;
    stateWriter = writers.state();
    commandWriter = writers.command();
    rejectionWriter = writers.rejection();
  }

  @Override
  public void processRecord(
      final TypedRecord<T> command,
      final TypedResponseWriter responseWriter,
      final TypedStreamWriter streamWriter,
      final Consumer<SideEffectProducer> sideEffect) {

    entityKey = command.getKey();
    final boolean shouldRespond = wrappedProcessor.onCommand(command, this, sideEffect);

    final boolean respond = shouldRespond && command.hasRequestMetadata();
    // 应急：只对“已被接受的 job 超时”生效，使用本条命令自己的 updatedValue，不会沿用上一条命令的状态
    if (FORCE_COMPLETE_TIMED_OUT_JOBS
        && isAccepted
        && newState == JobIntent.TIMED_OUT
        && shouldForceComplete(updatedValue)) {
      newState = JobIntent.COMPLETED;
    }
    if (LOG.isTraceEnabled()) {
      LOG.trace(
          "CommandProcessorImpl. {} processRecord: {}, respond: {}, newState: {}",
          isAccepted,
          command.toJson(),
          respond,
          newState);
    }
    if (isAccepted) {
      stateWriter.appendFollowUpEvent(entityKey, newState, updatedValue);
      wrappedProcessor.afterAccept(commandWriter, stateWriter, entityKey, newState, updatedValue);
      if (respond) {
        responseWriter.writeEventOnCommand(entityKey, newState, updatedValue, command);
      }
    } else {
      rejectionWriter.appendRejection(command, rejectionType, rejectionReason);
      if (respond) {
        responseWriter.writeRejectionOnCommand(command, rejectionType, rejectionReason);
      }
    }
  }

  @Override
  public long accept(final Intent newState, final T updatedValue) {
    if (entityKey < 0) {
      entityKey = keyGenerator.nextKey();
    }

    isAccepted = true;
    this.newState = newState;
    this.updatedValue = updatedValue;
    return entityKey;
  }

  @Override
  public void reject(final RejectionType type, final String reason) {
    isAccepted = false;
    rejectionType = type;
    rejectionReason = reason;
  }

  private static boolean shouldForceComplete(final UnifiedRecordValue value) {
    if (!(value instanceof JobRecord)) {
      return false;
    }
    return FORCE_COMPLETE_ALL_PROCESSES
        || FORCE_COMPLETE_PROCESSES.contains(((JobRecord) value).getBpmnProcessId());
  }

  private static Set<String> parseProcesses() {
    final String configured = System.getenv("YUNTI_FORCE_COMPLETE_PROCESSES");
    final String raw =
        configured == null || configured.isBlank() ? DEFAULT_FORCE_COMPLETE_PROCESSES : configured;
    return Arrays.stream(raw.split(","))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .collect(Collectors.toUnmodifiableSet());
  }
}

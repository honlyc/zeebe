/*
 * Copyright Camunda Services GmbH and/or licensed to Camunda Services GmbH under
 * one or more contributor license agreements. See the NOTICE file distributed
 * with this work for additional information regarding copyright ownership.
 * Licensed under the Zeebe Community License 1.0. You may not use this file
 * except in compliance with the Zeebe Community License 1.0.
 */
package io.camunda.zeebe.gateway;

import static io.camunda.zeebe.gateway.RequestMapper.ensureJsonSet;

import io.camunda.zeebe.gateway.impl.broker.request.BrokerCancelProcessInstanceRequest;
import io.camunda.zeebe.gateway.impl.broker.request.BrokerCreateProcessInstanceRequest;
import io.camunda.zeebe.gateway.impl.broker.request.BrokerCreateProcessInstanceWithResultRequest;
import io.camunda.zeebe.gateway.impl.broker.request.BrokerDeployProcessRequest;
import io.camunda.zeebe.gateway.protocol.GatewayOuterClass.CancelWorkflowInstanceRequest;
import io.camunda.zeebe.gateway.protocol.GatewayOuterClass.CreateWorkflowInstanceRequest;
import io.camunda.zeebe.gateway.protocol.GatewayOuterClass.CreateWorkflowInstanceWithResultRequest;
import io.camunda.zeebe.gateway.protocol.GatewayOuterClass.DeployWorkflowRequest;
import io.camunda.zeebe.gateway.protocol.GatewayOuterClass.WorkflowRequestObject;

public final class Request026Mapper {


  public static BrokerCreateProcessInstanceRequest toCreateWorkflowInstanceRequest(
      final CreateWorkflowInstanceRequest grpcRequest) {
    final BrokerCreateProcessInstanceRequest brokerRequest =
        new BrokerCreateProcessInstanceRequest();

    brokerRequest
        .setBpmnProcessId(grpcRequest.getBpmnProcessId())
        .setKey(grpcRequest.getWorkflowKey())
        .setVersion(grpcRequest.getVersion())
        .setVariables(ensureJsonSet(grpcRequest.getVariables()));

    return brokerRequest;
  }

  public static BrokerDeployProcessRequest toDeployWorkflowRequest(
      final DeployWorkflowRequest grpcRequest) {
    final BrokerDeployProcessRequest brokerRequest = new BrokerDeployProcessRequest();

    for (final WorkflowRequestObject process : grpcRequest.getWorkflowsList()) {
      brokerRequest.addResource(process.getDefinition().toByteArray(), process.getName());
    }

    return brokerRequest;
  }

  public static BrokerCancelProcessInstanceRequest toCancelWorkflowInstanceRequest(
      final CancelWorkflowInstanceRequest grpcRequest) {
    final BrokerCancelProcessInstanceRequest brokerRequest =
        new BrokerCancelProcessInstanceRequest();

    brokerRequest.setProcessInstanceKey(grpcRequest.getWorkflowInstanceKey());

    return brokerRequest;
  }

  public static BrokerCreateProcessInstanceWithResultRequest
  toCreateWorkflowInstanceWithResultRequest(
      final CreateWorkflowInstanceWithResultRequest grpcRequest) {
    final BrokerCreateProcessInstanceWithResultRequest brokerRequest =
        new BrokerCreateProcessInstanceWithResultRequest();

    final CreateWorkflowInstanceRequest request = grpcRequest.getRequest();
    brokerRequest
        .setBpmnProcessId(request.getBpmnProcessId())
        .setKey(request.getWorkflowKey())
        .setVersion(request.getVersion())
        .setVariables(ensureJsonSet(request.getVariables()))
        .setFetchVariables(grpcRequest.getFetchVariablesList());

    return brokerRequest;
  }
}

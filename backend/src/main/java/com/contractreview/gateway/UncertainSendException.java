package com.contractreview.gateway;

/**
 * 外部调用「发送结果不明」异常（T2.6）。
 *
 * <p>真实模型/网络在收到读超时等信号时，请求可能已送达但响应丢失；此时不可自动重发
 * （否则重复计费），须由 {@code ModelGatewayService} 捕获后走 UNCERTAIN 分支：
 * {@code SENDING → UNCERTAIN}（保持预算预留），运行转 {@code PENDING} 待人工核对。</p>
 *
 * <p>离线替身不抛此异常；真实模型接入（阶段⑥）在 ChatModelAdapter 的网络超时分支抛出。</p>
 */
public class UncertainSendException extends RuntimeException {

    public UncertainSendException(String message) {
        super(message);
    }

    public UncertainSendException(String message, Throwable cause) {
        super(message, cause);
    }
}

package com.credit.agent;

import io.agentscope.core.model.ModelHttpException;
import io.agentscope.core.model.transport.HttpTransportException;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

/** 模型请求重试判定：只重试可恢复的 5xx/429/超时/连接异常，4xx 业务错误立即失败。 */
public final class RetryPolicy {
    private RetryPolicy() {}

    public static boolean retryable(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause() == current ? null : current.getCause()) {
            if (current instanceof InterruptedException || current instanceof CancellationException) return false;
            if (current instanceof ModelHttpException http) {
                Integer status = http.getStatusCode();
                if (status != null) return retryableStatus(status);
            }
            if (current instanceof HttpTransportException transport) {
                Integer status = transport.getStatusCode();
                return status != null ? retryableStatus(status) : transport.isRetryable();
            }
            if (current instanceof TimeoutException || current instanceof SocketTimeoutException) return true;
            if (current instanceof IOException) return true;
        }
        return false;
    }

    public static boolean retryableStatus(int status) {
        if (status == 408 || status == 425 || status == 429) return true;
        // 500/502/503/504 等网关或服务端故障可重试；501/505 属于未实现或协议错误，重试无意义。
        return status >= 500 && status != 501 && status != 505;
    }

    public static String category(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause() == current ? null : current.getCause()) {
            if (current instanceof InterruptedException || current instanceof CancellationException) return "cancelled";
            if (current instanceof ModelHttpException http && http.getStatusCode() != null)
                return "http_" + http.getStatusCode();
            if (current instanceof HttpTransportException transport && transport.getStatusCode() != null)
                return "http_" + transport.getStatusCode();
            if (current instanceof TimeoutException || current instanceof SocketTimeoutException) return "timeout";
            if (current instanceof IOException) return "io";
        }
        return "unknown";
    }
}

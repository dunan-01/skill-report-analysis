package com.credit.web;
import com.credit.job.JobService;
import com.sun.net.httpserver.HttpExchange;
import java.util.concurrent.Semaphore;

/** Handler 共享的运行上下文：任务服务与有限的 API 并发闸门。 */
public final class WebContext {
    public final JobService service;
    public final Semaphore pdfSlots = new Semaphore(2);
    public final Semaphore qaSlots = new Semaphore(2);

    public WebContext(JobService service) {
        this.service = service;
    }

    public String baseUrl(HttpExchange exchange) {
        return service.baseUrl(exchange);
    }
}

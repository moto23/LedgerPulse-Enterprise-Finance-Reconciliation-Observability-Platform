package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.service.OperatorContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class OperatorContextInterceptor implements HandlerInterceptor {
    public static final String OPERATOR_HEADER = "X-Operator-Id";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        OperatorContext.setActor(request.getHeader(OPERATOR_HEADER));
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        OperatorContext.clear();
    }
}

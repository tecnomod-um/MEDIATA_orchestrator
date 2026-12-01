package org.taniwha.tools;

import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ToolProxyConfiguration {
    @Bean
    static BeanPostProcessor toolInvocationPolicy(ObjectProvider<ToolInvocationGuard> policy) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (!(bean instanceof ToolProvider)) return bean;
                ProxyFactory factory = new ProxyFactory(bean);
                factory.setProxyTargetClass(true);
                factory.addAdvice((MethodInterceptor) invocation -> {
                    var method = AopUtils.getMostSpecificMethod(invocation.getMethod(), AopUtils.getTargetClass(bean));
                    if (!method.isAnnotationPresent(ToolOperation.class)) return invocation.proceed();
                    return policy.getObject().invoke(method, invocation.getArguments(), args -> {
                        System.arraycopy(args, 0, invocation.getArguments(), 0, args.length);
                        return invocation.proceed();
                    });
                });
                return factory.getProxy();
            }
        };
    }
}
